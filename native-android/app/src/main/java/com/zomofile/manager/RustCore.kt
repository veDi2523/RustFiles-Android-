package com.zomofile.manager

import org.json.JSONArray
import org.json.JSONObject

data class StorageInfo(
    val root: String,
    val totalBytes: Long,
    val usedBytes: Long,
    val freeBytes: Long,
    val usedPercent: Double,
    val hasPermission: Boolean
)

data class CategoryBreakdown(
    val pictureBytes: Long,
    val videoBytes: Long,
    val audioBytes: Long,
    val docsBytes: Long,
    val appsBytes: Long,
    val otherBytes: Long
)

data class FileEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val ext: String,
    val itemCount: Int,
    val modified: Long
)

data class TrashEntry(
    val id: String,
    val name: String,
    val originalPath: String,
    val isDir: Boolean,
    val size: Long,
    val ext: String,
    val deletedAt: Long
)

data class EntryInfo(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val ext: String,
    val modified: Long,
    val itemCount: Int,
    val readonly: Boolean
)

data class CleanupReport(
    val largeFiles: List<FileEntry>,
    val emptyDirs: List<FileEntry>,
    val duplicateGroups: List<List<FileEntry>>,
    val reclaimableBytes: Long
)

object RustCore {
    init {
        System.loadLibrary("rustfiles_core")
    }

    external fun getStorageInfo(): String
    external fun getCategoryBreakdown(): String
    external fun listDir(path: String, showHidden: Boolean): String
    external fun scanCategory(category: String): String
    external fun searchFiles(query: String): String
    external fun createFolder(parent: String, name: String): String
    external fun createFile(parent: String, name: String): String
    external fun renameEntry(oldPath: String, newName: String): String
    external fun copyEntry(src: String, destDir: String): String
    external fun moveEntry(src: String, destDir: String): String
    external fun getEntryInfo(path: String): String
    external fun readTextPreview(path: String): String
    external fun moveToTrash(path: String): String
    external fun listTrash(): String
    external fun getTrashCount(): Int
    external fun restoreFromTrash(id: String): String
    external fun deleteFromTrash(id: String): String
    external fun emptyTrash(): String
    external fun analyzeCleanup(minLargeMb: Long): String

    fun storageInfo(): StorageInfo = try {
        val j = JSONObject(getStorageInfo())
        StorageInfo(
            root = j.optString("root", "/storage/emulated/0"),
            totalBytes = j.optLong("total_bytes", 0),
            usedBytes = j.optLong("used_bytes", 0),
            freeBytes = j.optLong("free_bytes", 0),
            usedPercent = j.optDouble("used_percent", 0.0),
            hasPermission = j.optBoolean("has_permission", false)
        )
    } catch (_: Exception) {
        StorageInfo("/storage/emulated/0", 0, 0, 0, 0.0, false)
    }

    fun breakdown(): CategoryBreakdown = try {
        val j = JSONObject(getCategoryBreakdown())
        CategoryBreakdown(
            pictureBytes = j.optLong("picture_bytes", 0),
            videoBytes = j.optLong("video_bytes", 0),
            audioBytes = j.optLong("audio_bytes", 0),
            docsBytes = j.optLong("docs_bytes", 0),
            appsBytes = j.optLong("apps_bytes", 0),
            otherBytes = j.optLong("other_bytes", 0)
        )
    } catch (_: Exception) {
        CategoryBreakdown(0, 0, 0, 0, 0, 0)
    }

    fun parseEntries(json: String): List<FileEntry> = try {
        val arr = JSONArray(json)
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            FileEntry(
                name = o.optString("name"),
                path = o.optString("path"),
                isDir = o.optBoolean("is_dir"),
                size = o.optLong("size"),
                ext = o.optString("ext"),
                itemCount = o.optInt("item_count"),
                modified = o.optLong("modified")
            )
        }
    } catch (_: Exception) { emptyList() }

    fun parseTrash(json: String): List<TrashEntry> = try {
        val arr = JSONArray(json)
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            TrashEntry(
                id = o.optString("id"),
                name = o.optString("name"),
                originalPath = o.optString("original_path"),
                isDir = o.optBoolean("is_dir"),
                size = o.optLong("size"),
                ext = o.optString("ext"),
                deletedAt = o.optLong("deleted_at")
            )
        }
    } catch (_: Exception) { emptyList() }

    fun entryInfo(path: String): EntryInfo? = try {
        val o = JSONObject(getEntryInfo(path))
        if (!o.has("name")) null else EntryInfo(
            name = o.optString("name"),
            path = o.optString("path"),
            isDir = o.optBoolean("is_dir"),
            size = o.optLong("size"),
            ext = o.optString("ext"),
            modified = o.optLong("modified"),
            itemCount = o.optInt("item_count"),
            readonly = o.optBoolean("readonly")
        )
    } catch (_: Exception) { null }

    fun cleanupReport(minLargeMb: Long = 50L): CleanupReport = try {
        val j = JSONObject(analyzeCleanup(minLargeMb))
        val large = parseEntries(j.optJSONArray("large_files")?.toString() ?: "[]")
        val empty = parseEntries(j.optJSONArray("empty_dirs")?.toString() ?: "[]")
        val dupsArr = j.optJSONArray("duplicate_groups") ?: JSONArray()
        val dups = List(dupsArr.length()) { i -> parseEntries(dupsArr.optJSONArray(i)?.toString() ?: "[]") }
        CleanupReport(large, empty, dups, j.optLong("reclaimable_bytes", 0L))
    } catch (_: Exception) {
        CleanupReport(emptyList(), emptyList(), emptyList(), 0L)
    }
}
