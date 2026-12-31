use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use serde::{Deserialize, Serialize};
use std::ffi::CString;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

const TRASH_DIR_NAME: &str = ".zomo_trash";
const TRASH_INDEX_NAME: &str = "index.json";
const MAX_SCAN_DEPTH: usize = 6;
const MAX_SCAN_DIRS: usize = 1200;
const MAX_BREAKDOWN_DEPTH: usize = 12;
const MAX_BREAKDOWN_DIRS: usize = 20_000;
const MAX_CATEGORY_RESULTS: usize = 250;
const MAX_SEARCH_RESULTS: usize = 200;
const MAX_PREVIEW_BYTES: usize = 128 * 1024;
const ANDROID_ROOT: &str = "/storage/emulated/0";

#[derive(Serialize)]
struct StorageInfo {
    root: String,
    total_bytes: u64,
    used_bytes: u64,
    free_bytes: u64,
    used_percent: f64,
    has_permission: bool,
}

#[derive(Serialize)]
struct CategoryBreakdown {
    picture_bytes: u64,
    video_bytes: u64,
    audio_bytes: u64,
    docs_bytes: u64,
    apps_bytes: u64,
    other_bytes: u64,
}

#[derive(Serialize, Clone)]
struct FileEntry {
    name: String,
    path: String,
    is_dir: bool,
    size: u64,
    ext: String,
    item_count: i32,
    modified: u64,
}

#[derive(Serialize, Deserialize, Clone)]
struct TrashEntry {
    id: String,
    name: String,
    original_path: String,
    trashed_name: String,
    is_dir: bool,
    size: u64,
    ext: String,
    deleted_at: u64,
}

#[derive(Serialize)]
struct EntryInfo {
    name: String,
    path: String,
    is_dir: bool,
    size: u64,
    ext: String,
    modified: u64,
    item_count: usize,
    readonly: bool,
}

fn jstr(env: &mut JNIEnv, s: &JString) -> String {
    env.get_string(s)
        .map(|j| j.into())
        .unwrap_or_default()
}

fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    env.new_string(s)
        .map(|j| j.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

fn storage_root() -> String {
    if cfg!(target_os = "android") || Path::new(ANDROID_ROOT).exists() {
        ANDROID_ROOT.to_string()
    } else {
        ".".to_string()
    }
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn now_millis() -> u128 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0)
}

fn modified_secs(meta: &fs::Metadata) -> u64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

fn ext_lower(path: &Path) -> String {
    path.extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default()
}

fn count_visible_children(path: &Path) -> i32 {
    match fs::read_dir(path) {
        Ok(rd) => rd
            .filter_map(|e| e.ok())
            .filter(|e| {
                e.file_name()
                    .to_str()
                    .map(|n| !n.starts_with('.') && n != TRASH_DIR_NAME)
                    .unwrap_or(false)
            })
            .take(9999)
            .count() as i32,
        Err(_) => 0,
    }
}

fn should_skip_dir(path: &Path) -> bool {
    let s = path.to_string_lossy();
    s.contains("/Android/data") || s.contains("/Android/obb")
}

fn matches_category(ext: &str, category: &str) -> bool {
    match category {
        "picture" => matches!(
            ext,
            "jpg" | "jpeg" | "png" | "webp" | "gif" | "bmp" | "heic" | "heif" | "svg"
        ),
        "video" => matches!(ext, "mp4" | "mkv" | "mov" | "avi" | "webm" | "3gp" | "m4v"),
        "audio" => matches!(
            ext,
            "mp3" | "wav" | "ogg" | "m4a" | "flac" | "aac" | "opus" | "wma" | "amr"
        ),
        "apps" => matches!(ext, "apk" | "apks" | "xapk"),
        "docs" => matches!(
            ext,
            "pdf" | "doc" | "docx" | "txt" | "md" | "log" | "xls" | "xlsx" | "ppt" | "pptx" | "csv" | "json" | "xml" | "rtf"
        ),
        "recents" => !ext.is_empty(),
        _ => false,
    }
}

fn category_start_dirs(root: &str, category: &str) -> Vec<PathBuf> {
    let base = PathBuf::from(root);
    let candidates: &[&str] = match category {
        "picture" => &["DCIM", "Pictures", "Download", "Downloads"],
        "video" => &["DCIM", "Movies", "Download", "Downloads"],
        "audio" => &["Music", "Recordings", "Download", "Downloads", "Podcasts"],
        "apps" => &["Download", "Downloads", "Documents"],
        "docs" => &["Documents", "Download", "Downloads"],
        _ => &[],
    };
    let mut dirs: Vec<PathBuf> = candidates
        .iter()
        .map(|sub| base.join(sub))
        .filter(|p| p.is_dir())
        .collect();
    if dirs.is_empty() {
        dirs.push(base);
    }
    dirs
}

#[cfg(unix)]
fn stat_fs_bytes(path: &str) -> (u64, u64) {
    let c_path = match CString::new(path) {
        Ok(p) => p,
        Err(_) => return (0, 0),
    };
    unsafe {
        let mut stat: libc::statvfs = std::mem::zeroed();
        if libc::statvfs(c_path.as_ptr(), &mut stat) == 0 {
            let block = stat.f_frsize as u64;
            let total = (stat.f_blocks as u64).saturating_mul(block);
            let free = (stat.f_bavail as u64).saturating_mul(block);
            (total, free)
        } else {
            (0, 0)
        }
    }
}

#[cfg(not(unix))]
fn stat_fs_bytes(_path: &str) -> (u64, u64) {
    (0, 0)
}

fn trash_dir() -> PathBuf {
    PathBuf::from(storage_root()).join(TRASH_DIR_NAME)
}

fn trash_index_path() -> PathBuf {
    trash_dir().join(TRASH_INDEX_NAME)
}

fn load_trash_index() -> Vec<TrashEntry> {
    fs::read_to_string(trash_index_path())
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .unwrap_or_default()
}

fn save_trash_index(items: &[TrashEntry]) -> Result<(), String> {
    fs::create_dir_all(trash_dir()).map_err(|e| format!("{e}"))?;
    let json = serde_json::to_string(items).map_err(|e| format!("{e}"))?;
    fs::write(trash_index_path(), json).map_err(|e| format!("{e}"))
}

fn sanitize_name(name: &str) -> String {
    name.chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect()
}

fn validate_entry_name(name: &str) -> Result<String, String> {
    let trimmed = name.trim();
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." || trimmed.contains('/') || trimmed.contains('\\') {
        return Err("Invalid name".to_string());
    }
    Ok(trimmed.to_string())
}

fn copy_dir_recursive(src: &Path, dst: &Path) -> std::io::Result<()> {
    fs::create_dir_all(dst)?;
    for entry in fs::read_dir(src)? {
        let entry = entry?;
        let ty = entry.file_type()?;
        let to = dst.join(entry.file_name());
        if ty.is_dir() {
            copy_dir_recursive(&entry.path(), &to)?;
        } else {
            fs::copy(entry.path(), to)?;
        }
    }
    Ok(())
}

fn move_path(src: &Path, dst: &Path) -> Result<(), String> {
    match fs::rename(src, dst) {
        Ok(()) => Ok(()),
        Err(_) => {
            if src.is_dir() {
                copy_dir_recursive(src, dst).map_err(|e| format!("{e}"))?;
                fs::remove_dir_all(src).map_err(|e| format!("{e}"))
            } else {
                fs::copy(src, dst).map_err(|e| format!("{e}"))?;
                fs::remove_file(src).map_err(|e| format!("{e}"))
            }
        }
    }
}

fn unique_dest_path(dest_dir: &Path, name: &str) -> PathBuf {
    let candidate = dest_dir.join(name);
    if !candidate.exists() {
        return candidate;
    }
    let p = Path::new(name);
    let stem = p.file_stem().and_then(|s| s.to_str()).unwrap_or(name);
    let ext = p.extension().and_then(|s| s.to_str()).unwrap_or("");
    for i in 1..1000 {
        let next = if ext.is_empty() {
            format!("{stem} ({i})")
        } else {
            format!("{stem} ({i}).{ext}")
        };
        let path = dest_dir.join(next);
        if !path.exists() {
            return path;
        }
    }
    dest_dir.join(format!("{name}_{}", now_secs()))
}

fn remove_any(target: &Path) -> Result<(), String> {
    if !target.exists() {
        return Ok(());
    }
    if target.is_dir() {
        fs::remove_dir_all(target).map_err(|e| format!("{e}"))
    } else {
        fs::remove_file(target).map_err(|e| format!("{e}"))
    }
}

fn dir_size_bounded(root: &Path, max_files: usize) -> (u64, usize) {
    let mut total = 0u64;
    let mut count = 0usize;
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            if count >= max_files {
                return (total, count);
            }
            let p = item.path();
            if let Ok(m) = item.metadata() {
                count += 1;
                if m.is_dir() {
                    stack.push(p);
                } else {
                    total = total.saturating_add(m.len());
                }
            }
        }
    }
    (total, count)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_getStorageInfo(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let root = storage_root();
    let has_permission = fs::read_dir(&root).is_ok();
    let (total_bytes, free_bytes) = stat_fs_bytes(&root);
    let used_bytes = total_bytes.saturating_sub(free_bytes);
    let used_percent = if total_bytes > 0 {
        (used_bytes as f64 / total_bytes as f64) * 100.0
    } else {
        0.0
    };
    let info = StorageInfo {
        root,
        total_bytes,
        used_bytes,
        free_bytes,
        used_percent,
        has_permission,
    };
    let json = serde_json::to_string(&info).unwrap_or_else(|_| "{}".to_string());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_getCategoryBreakdown(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let root = PathBuf::from(storage_root());
    let mut stack = vec![(root, 0usize)];
    let mut visited = 0usize;
    let mut b = CategoryBreakdown {
        picture_bytes: 0,
        video_bytes: 0,
        audio_bytes: 0,
        docs_bytes: 0,
        apps_bytes: 0,
        other_bytes: 0,
    };

    while let Some((dir, depth)) = stack.pop() {
        if visited >= MAX_BREAKDOWN_DIRS {
            break;
        }
        visited += 1;
        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            let name = item.file_name().to_string_lossy().to_string();
            if name == TRASH_DIR_NAME {
                continue;
            }
            let ft = match item.file_type() {
                Ok(t) => t,
                Err(_) => continue,
            };
            if ft.is_symlink() {
                continue;
            }
            let p = item.path();
            if ft.is_dir() {
                if depth < MAX_BREAKDOWN_DEPTH && !should_skip_dir(&p) {
                    stack.push((p, depth + 1));
                }
                continue;
            }
            if !ft.is_file() {
                continue;
            }
            let len = item.metadata().map(|m| m.len()).unwrap_or(0);
            let ext = ext_lower(&p);
            if matches_category(&ext, "picture") {
                b.picture_bytes = b.picture_bytes.saturating_add(len);
            } else if matches_category(&ext, "video") {
                b.video_bytes = b.video_bytes.saturating_add(len);
            } else if matches_category(&ext, "audio") {
                b.audio_bytes = b.audio_bytes.saturating_add(len);
            } else if matches_category(&ext, "docs") {
                b.docs_bytes = b.docs_bytes.saturating_add(len);
            } else if matches_category(&ext, "apps") {
                b.apps_bytes = b.apps_bytes.saturating_add(len);
            } else {
                b.other_bytes = b.other_bytes.saturating_add(len);
            }
        }
    }
    let json = serde_json::to_string(&b).unwrap_or_else(|_| "{}".to_string());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_listDir(
    mut env: JNIEnv,
    _class: JClass,
    path_j: JString,
    show_hidden: u8,
) -> jstring {
    let path = jstr(&mut env, &path_j);
    let show_h = show_hidden != 0;
    let rd = match fs::read_dir(&path) {
        Ok(r) => r,
        Err(_) => return to_jstring(&mut env, "[]"),
    };
    let mut entries = Vec::new();
    for item in rd.flatten() {
        let name = item.file_name().to_string_lossy().to_string();
        if (!show_h && name.starts_with('.')) || name == TRASH_DIR_NAME {
            continue;
        }
        let p = item.path();
        let meta = match item.metadata() {
            Ok(m) => m,
            Err(_) => continue,
        };
        let is_dir = meta.is_dir();
        entries.push(FileEntry {
            name,
            path: p.to_string_lossy().to_string(),
            is_dir,
            size: if is_dir { 0 } else { meta.len() },
            ext: if is_dir { String::new() } else { ext_lower(&p) },
            item_count: if is_dir { count_visible_children(&p) } else { 0 },
            modified: modified_secs(&meta),
        });
    }
    entries.sort_by(|a, b| match (a.is_dir, b.is_dir) {
        (true, false) => std::cmp::Ordering::Less,
        (false, true) => std::cmp::Ordering::Greater,
        _ => a.name.to_lowercase().cmp(&b.name.to_lowercase()),
    });
    let json = serde_json::to_string(&entries).unwrap_or_else(|_| "[]".to_string());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_scanCategory(
    mut env: JNIEnv,
    _class: JClass,
    cat_j: JString,
) -> jstring {
    let cat = jstr(&mut env, &cat_j).to_ascii_lowercase();
    let root = storage_root();
    let mut stack: Vec<(PathBuf, usize)> = category_start_dirs(&root, &cat)
        .into_iter()
        .map(|p| (p, 0))
        .collect();
    let mut visited = 0usize;
    let mut results = Vec::new();
    while let Some((dir, depth)) = stack.pop() {
        if visited >= MAX_SCAN_DIRS || (cat != "recents" && results.len() >= MAX_CATEGORY_RESULTS) {
            break;
        }
        visited += 1;
        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            let name = item.file_name().to_string_lossy().to_string();
            if name.starts_with('.') || name == TRASH_DIR_NAME {
                continue;
            }
            let p = item.path();
            let meta = match item.metadata() {
                Ok(m) => m,
                Err(_) => continue,
            };
            if meta.is_dir() {
                if depth < MAX_SCAN_DEPTH && !should_skip_dir(&p) {
                    stack.push((p, depth + 1));
                }
                continue;
            }
            let ext = ext_lower(&p);
            if matches_category(&ext, &cat) {
                results.push(FileEntry {
                    name,
                    path: p.to_string_lossy().to_string(),
                    is_dir: false,
                    size: meta.len(),
                    ext,
                    item_count: 0,
                    modified: modified_secs(&meta),
                });
            }
        }
    }
    results.sort_by(|a, b| b.modified.cmp(&a.modified));
    results.truncate(MAX_CATEGORY_RESULTS);
    let json = serde_json::to_string(&results).unwrap_or_else(|_| "[]".to_string());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_searchFiles(
    mut env: JNIEnv,
    _class: JClass,
    query_j: JString,
) -> jstring {
    let needle = jstr(&mut env, &query_j).trim().to_lowercase();
    if needle.is_empty() {
        return to_jstring(&mut env, "[]");
    }
    let mut stack = vec![(PathBuf::from(storage_root()), 0usize)];
    let mut visited = 0usize;
    let mut results = Vec::new();
    while let Some((dir, depth)) = stack.pop() {
        if visited >= MAX_SCAN_DIRS || results.len() >= MAX_SEARCH_RESULTS {
            break;
        }
        visited += 1;
        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in rd.flatten() {
            if results.len() >= MAX_SEARCH_RESULTS {
                break;
            }
            let name = item.file_name().to_string_lossy().to_string();
            if name.starts_with('.') || name == TRASH_DIR_NAME {
                continue;
            }
            let p = item.path();
            let meta = match item.metadata() {
                Ok(m) => m,
                Err(_) => continue,
            };
            let is_dir = meta.is_dir();
            if name.to_lowercase().contains(&needle) {
                results.push(FileEntry {
                    name,
                    path: p.to_string_lossy().to_string(),
                    is_dir,
                    size: if is_dir { 0 } else { meta.len() },
                    ext: if is_dir { String::new() } else { ext_lower(&p) },
                    item_count: if is_dir { count_visible_children(&p) } else { 0 },
                    modified: modified_secs(&meta),
                });
            }
            if is_dir && depth < MAX_SCAN_DEPTH && !should_skip_dir(&p) {
                stack.push((p, depth + 1));
            }
        }
    }
    let json = serde_json::to_string(&results).unwrap_or_else(|_| "[]".to_string());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_createFolder(
    mut env: JNIEnv,
    _class: JClass,
    parent_j: JString,
    name_j: JString,
) -> jstring {
    let parent = jstr(&mut env, &parent_j);
    let name = jstr(&mut env, &name_j);
    let res = validate_entry_name(&name).and_then(|clean| {
        let t = Path::new(&parent).join(clean);
        fs::create_dir(&t).map_err(|e| format!("{e}"))?;
        Ok(format!("OK:{}", t.to_string_lossy()))
    });
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_createFile(
    mut env: JNIEnv,
    _class: JClass,
    parent_j: JString,
    name_j: JString,
) -> jstring {
    let parent = jstr(&mut env, &parent_j);
    let name = jstr(&mut env, &name_j);
    let res = validate_entry_name(&name).and_then(|clean| {
        let t = Path::new(&parent).join(clean);
        if t.exists() {
            return Err("File already exists".to_string());
        }
        fs::File::create(&t).map_err(|e| format!("{e}"))?;
        Ok(format!("OK:{}", t.to_string_lossy()))
    });
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_renameEntry(
    mut env: JNIEnv,
    _class: JClass,
    old_j: JString,
    new_j: JString,
) -> jstring {
    let old_path = jstr(&mut env, &old_j);
    let new_name = jstr(&mut env, &new_j);
    let res = validate_entry_name(&new_name).and_then(|clean| {
        let old = Path::new(&old_path);
        let parent = old.parent().ok_or_else(|| "Invalid path".to_string())?;
        let target = parent.join(clean);
        fs::rename(old, &target).map_err(|e| format!("{e}"))?;
        Ok(format!("OK:{}", target.to_string_lossy()))
    });
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_copyEntry(
    mut env: JNIEnv,
    _class: JClass,
    src_j: JString,
    dest_j: JString,
) -> jstring {
    let src = jstr(&mut env, &src_j);
    let dest = jstr(&mut env, &dest_j);
    let res = (|| -> Result<String, String> {
        let sp = Path::new(&src);
        let dp = Path::new(&dest);
        if !sp.exists() || !dp.is_dir() {
            return Err("Invalid source or destination".to_string());
        }
        if sp.is_dir() && dp.starts_with(sp) {
            return Err("Cannot copy folder into itself".to_string());
        }
        let name = sp.file_name().and_then(|n| n.to_str()).ok_or("Invalid name")?;
        let target = unique_dest_path(dp, name);
        if sp.is_dir() {
            copy_dir_recursive(sp, &target).map_err(|e| format!("{e}"))?;
        } else {
            fs::copy(sp, &target).map_err(|e| format!("{e}"))?;
        }
        Ok(format!("OK:{}", target.to_string_lossy()))
    })();
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_moveEntry(
    mut env: JNIEnv,
    _class: JClass,
    src_j: JString,
    dest_j: JString,
) -> jstring {
    let src = jstr(&mut env, &src_j);
    let dest = jstr(&mut env, &dest_j);
    let res = (|| -> Result<String, String> {
        let sp = Path::new(&src);
        let dp = Path::new(&dest);
        if !sp.exists() || !dp.is_dir() {
            return Err("Invalid source or destination".to_string());
        }
        if sp.is_dir() && dp.starts_with(sp) {
            return Err("Cannot move folder into itself".to_string());
        }
        let name = sp.file_name().and_then(|n| n.to_str()).ok_or("Invalid name")?;
        let target = unique_dest_path(dp, name);
        move_path(sp, &target)?;
        Ok(format!("OK:{}", target.to_string_lossy()))
    })();
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_getEntryInfo(
    mut env: JNIEnv,
    _class: JClass,
    path_j: JString,
) -> jstring {
    let path = jstr(&mut env, &path_j);
    let p = Path::new(&path);
    let meta = match fs::metadata(p) {
        Ok(m) => m,
        Err(_) => return to_jstring(&mut env, "{}"),
    };
    let is_dir = meta.is_dir();
    let name = p.file_name().and_then(|n| n.to_str()).unwrap_or(&path).to_string();
    let ext = if is_dir { String::new() } else { ext_lower(p) };
    let (size, item_count) = if is_dir { dir_size_bounded(p, 5000) } else { (meta.len(), 0) };
    let info = EntryInfo {
        name,
        path,
        is_dir,
        size,
        ext,
        modified: modified_secs(&meta),
        item_count,
        readonly: meta.permissions().readonly(),
    };
    let json = serde_json::to_string(&info).unwrap_or_else(|_| "{}".to_string());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_readTextPreview(
    mut env: JNIEnv,
    _class: JClass,
    path_j: JString,
) -> jstring {
    let path = jstr(&mut env, &path_j);
    let text = fs::File::open(&path)
        .map(|f| {
            let mut buf = Vec::with_capacity(8192);
            let _ = f.take(MAX_PREVIEW_BYTES as u64).read_to_end(&mut buf);
            String::from_utf8_lossy(&buf).into_owned()
        })
        .unwrap_or_default();
    to_jstring(&mut env, &text)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_moveToTrash(
    mut env: JNIEnv,
    _class: JClass,
    path_j: JString,
) -> jstring {
    let path = jstr(&mut env, &path_j);
    let res = (|| -> Result<String, String> {
        let src = Path::new(&path);
        if !src.exists() {
            return Err("Item does not exist".to_string());
        }
        let dir = trash_dir();
        if src == dir || src.starts_with(&dir) {
            return Err("Already in Recycle Bin".to_string());
        }
        fs::create_dir_all(&dir).map_err(|e| format!("{e}"))?;
        let meta = fs::metadata(src).map_err(|e| format!("{e}"))?;
        let name = src.file_name().and_then(|n| n.to_str()).ok_or("Invalid name")?.to_string();
        let is_dir = meta.is_dir();
        let size = if is_dir { 0 } else { meta.len() };
        let ext = if is_dir { String::new() } else { ext_lower(src) };
        let id = format!("{}", now_millis());
        let trashed_name = format!("{}_{}", id, sanitize_name(&name));
        move_path(src, &dir.join(&trashed_name))?;
        let mut items = load_trash_index();
        items.insert(0, TrashEntry { id, name, original_path: path, trashed_name, is_dir, size, ext, deleted_at: now_secs() });
        save_trash_index(&items)?;
        Ok("OK".to_string())
    })();
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_listTrash(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let dir = trash_dir();
    let mut items: Vec<TrashEntry> = load_trash_index()
        .into_iter()
        .filter(|e| dir.join(&e.trashed_name).exists())
        .collect();
    items.sort_by(|a, b| b.deleted_at.cmp(&a.deleted_at));
    let json = serde_json::to_string(&items).unwrap_or_else(|_| "[]".to_string());
    to_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_getTrashCount(
    _env: JNIEnv,
    _class: JClass,
) -> i32 {
    let dir = trash_dir();
    load_trash_index()
        .into_iter()
        .filter(|e| dir.join(&e.trashed_name).exists())
        .count() as i32
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_restoreFromTrash(
    mut env: JNIEnv,
    _class: JClass,
    id_j: JString,
) -> jstring {
    let id = jstr(&mut env, &id_j);
    let res = (|| -> Result<String, String> {
        let mut items = load_trash_index();
        let pos = items.iter().position(|e| e.id == id).ok_or("Not found")?;
        let entry = items.remove(pos);
        let src = trash_dir().join(&entry.trashed_name);
        if !src.exists() {
            let _ = save_trash_index(&items);
            return Err("File missing".to_string());
        }
        let mut dst = PathBuf::from(&entry.original_path);
        if let Some(parent) = dst.parent() {
            fs::create_dir_all(parent).map_err(|e| format!("{e}"))?;
        }
        if dst.exists() {
            dst = unique_dest_path(dst.parent().unwrap_or(Path::new(".")), &entry.name);
        }
        move_path(&src, &dst)?;
        save_trash_index(&items)?;
        Ok(format!("OK:{}", dst.to_string_lossy()))
    })();
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_deleteFromTrash(
    mut env: JNIEnv,
    _class: JClass,
    id_j: JString,
) -> jstring {
    let id = jstr(&mut env, &id_j);
    let res = (|| -> Result<String, String> {
        let mut items = load_trash_index();
        let pos = items.iter().position(|e| e.id == id).ok_or("Not found")?;
        let entry = items.remove(pos);
        remove_any(&trash_dir().join(&entry.trashed_name))?;
        save_trash_index(&items)?;
        Ok("OK".to_string())
    })();
    let out = res.unwrap_or_else(|e| format!("ERR:{e}"));
    to_jstring(&mut env, &out)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_emptyTrash(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let items = load_trash_index();
    let count = items.len();
    let dir = trash_dir();
    if dir.exists() {
        if let Ok(rd) = fs::read_dir(&dir) {
            for e in rd.flatten() {
                let _ = remove_any(&e.path());
            }
        }
    }
    let _ = save_trash_index(&[]);
    to_jstring(&mut env, &format!("OK:{count}"))
}

#[derive(Serialize)]
struct CleanupReport {
    large_files: Vec<FileEntry>,
    empty_dirs: Vec<FileEntry>,
    duplicate_groups: Vec<Vec<FileEntry>>,
    reclaimable_bytes: u64,
}

fn quick_fingerprint(path: &Path, size: u64) -> Option<u64> {
    use std::io::Seek;
    use std::io::SeekFrom;
    let mut f = fs::File::open(path).ok()?;
    let mut h: u64 = 0xcbf29ce484222325;
    let mut buf = [0u8; 4096];
    let n = f.read(&mut buf).ok()?;
    for &b in &buf[..n] {
        h ^= b as u64;
        h = h.wrapping_mul(0x100000001b3);
    }
    if size > 8192 {
        let _ = f.seek(SeekFrom::End(-4096));
        let n2 = f.read(&mut buf).ok()?;
        for &b in &buf[..n2] {
            h ^= b as u64;
            h = h.wrapping_mul(0x100000001b3);
        }
    }
    Some(h ^ size)
}

#[no_mangle]
pub extern "system" fn Java_com_zomofile_manager_RustCore_analyzeCleanup(
    mut env: JNIEnv,
    _class: JClass,
    min_large_mb: i64,
) -> jstring {
    use std::collections::HashMap;
    let min_bytes = (min_large_mb.max(1) as u64) * 1024 * 1024;
    let mut stack = vec![(PathBuf::from(storage_root()), 0usize)];
    let mut visited = 0usize;
    let mut large_files: Vec<FileEntry> = Vec::new();
    let mut empty_dirs: Vec<FileEntry> = Vec::new();
    let mut by_size: HashMap<u64, Vec<FileEntry>> = HashMap::new();

    while let Some((dir, depth)) = stack.pop() {
        if visited >= MAX_BREAKDOWN_DIRS {
            break;
        }
        visited += 1;
        let rd = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        let mut child_count = 0usize;
        for item in rd.flatten() {
            let name = item.file_name().to_string_lossy().to_string();
            if name == TRASH_DIR_NAME {
                child_count += 1;
                continue;
            }
            let ft = match item.file_type() {
                Ok(t) => t,
                Err(_) => continue,
            };
            if ft.is_symlink() {
                continue;
            }
            child_count += 1;
            let p = item.path();
            if ft.is_dir() {
                if depth < MAX_BREAKDOWN_DEPTH && !should_skip_dir(&p) && !name.starts_with('.') {
                    stack.push((p, depth + 1));
                }
                continue;
            }
            if !ft.is_file() || name.starts_with('.') {
                continue;
            }
            let meta = match item.metadata() {
                Ok(m) => m,
                Err(_) => continue,
            };
            let len = meta.len();
            let entry = FileEntry {
                name,
                path: p.to_string_lossy().to_string(),
                is_dir: false,
                size: len,
                ext: ext_lower(&p),
                item_count: 0,
                modified: modified_secs(&meta),
            };
            if len >= min_bytes {
                large_files.push(entry.clone());
            }
            if len >= 256 * 1024 {
                by_size.entry(len).or_default().push(entry);
            }
        }
        if child_count == 0 && depth > 0 {
            let name = dir
                .file_name()
                .and_then(|n| n.to_str())
                .unwrap_or("")
                .to_string();
            if !name.is_empty() && !name.starts_with('.') {
                empty_dirs.push(FileEntry {
                    name,
                    path: dir.to_string_lossy().to_string(),
                    is_dir: true,
                    size: 0,
                    ext: String::new(),
                    item_count: 0,
                    modified: 0,
                });
            }
        }
    }

    large_files.sort_by(|a, b| b.size.cmp(&a.size));
    large_files.truncate(80);
    empty_dirs.truncate(80);

    let mut duplicate_groups: Vec<Vec<FileEntry>> = Vec::new();
    let mut reclaimable_bytes = 0u64;
    for (size, group) in by_size {
        if group.len() < 2 {
            continue;
        }
        let mut by_hash: HashMap<u64, Vec<FileEntry>> = HashMap::new();
        for e in group {
            if let Some(fp) = quick_fingerprint(Path::new(&e.path), size) {
                by_hash.entry(fp).or_default().push(e);
            }
        }
        for (_, dupes) in by_hash {
            if dupes.len() >= 2 {
                reclaimable_bytes =
                    reclaimable_bytes.saturating_add(size.saturating_mul((dupes.len() - 1) as u64));
                duplicate_groups.push(dupes);
            }
        }
    }
    duplicate_groups.sort_by(|a, b| {
        let sa = a.first().map(|e| e.size).unwrap_or(0);
        let sb = b.first().map(|e| e.size).unwrap_or(0);
        sb.cmp(&sa)
    });
    duplicate_groups.truncate(40);

    let report = CleanupReport {
        large_files,
        empty_dirs,
        duplicate_groups,
        reclaimable_bytes,
    };
    let json = serde_json::to_string(&report).unwrap_or_else(|_| "{}".to_string());
    to_jstring(&mut env, &json)
}
