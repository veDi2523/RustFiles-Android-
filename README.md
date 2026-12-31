# Rustfiles

An ultra-fast, lightweight Android File Manager built with **Rust + Tauri v2** and a single-file vanilla HTML/CSS/JS frontend (~5.3 MB APK, zero Node.js/npm bloat).

## Downloads (Versioned APKs)

Grab the latest installable `arm64-v8a` APK from the **[Releases](https://github.com/veDi2523/RustFiles-Android-/releases)** page.

## Features

- **Native Rust Engine:** Fast directory listing, deep category storage breakdown (`statvfs`), recursive search, create folder/file, rename, copy, move, and collision-safe paste.
- **Universal File Opening:**
  - In-app **Photo Gallery** (lazy thumbnails, swipe left/right, pinch-to-zoom `1×–4×`, double-tap zoom)
  - In-app **Video Player** & **Audio Player**
  - In-app **Text / Code Preview**
  - Native Android **Open With** (`FileProvider` + `ACTION_VIEW`), **Share Sheet**, and **APK Installer**
- **Multi-Select Mode:** Long-press any item or tap **Select** to batch copy, move, or move to Recycle Bin.
- **Recycle Bin:** Safe trash in `.zomo_trash` with Restore, Delete Forever, and Empty Bin.
- **Sorting & Views:** Sort by Name, Date, Size, or Type (ascending/descending) + top-right **Grid / List** toggle.
- **Themes:** Instant Light / Dark Mode + independent **Frosted Glass** blur mode.
- **Settings:** Show Hidden Files, Show/Hide Recent Files on Home, and All Files Access shortcut.

