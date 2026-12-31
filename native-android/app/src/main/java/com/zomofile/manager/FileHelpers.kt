package com.zomofile.manager

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.ln
import kotlin.math.pow

val IMG_EXTS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "svg")
val VID_EXTS = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v")
val AUD_EXTS = setOf("mp3", "wav", "ogg", "m4a", "flac", "aac", "opus", "wma", "amr")
val TXT_EXTS = setOf("txt", "md", "log", "json", "xml", "csv", "ini", "yaml", "yml", "toml", "js", "ts", "rs", "kt", "java", "py", "html", "css", "sh", "sql")

data class UpdateInfo(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestTag: String,
    val latestVersion: String,
    val apkUrl: String,
    val apkSize: Long,
    val notes: String
)

fun fmtSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val i = (ln(bytes.toDouble()) / ln(1024.0)).toInt().coerceIn(0, units.lastIndex)
    val v = bytes / 1024.0.pow(i)
    return if (i > 1) String.format(Locale.US, "%.1f %s", v, units[i]) else "${v.toInt()} ${units[i]}"
}

fun fmtDate(epochSec: Long): String {
    if (epochSec <= 0L) return "Unknown"
    return SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(epochSec * 1000L))
}

fun resolveMime(file: File): String {
    val ext = file.extension.lowercase()
    return when (ext) {
        "apk" -> "application/vnd.android.package-archive"
        "pdf" -> "application/pdf"
        "md", "log" -> "text/plain"
        "json" -> "application/json"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }
}

object FileActions {
    fun openExternal(context: Context, path: String, forceChooser: Boolean = false) {
        val file = File(path)
        if (!file.exists()) { Toast.makeText(context, "File not found", Toast.LENGTH_SHORT).show(); return }
        if (file.extension.equals("apk", true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(context, "Allow installing unknown apps for Rustfiles", Toast.LENGTH_LONG).show()
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, resolveMime(file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(if (forceChooser) Intent.createChooser(intent, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent)
        }.onFailure {
            runCatching { context.startActivity(Intent.createChooser(intent, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Toast.makeText(context, "No app found to open this file", Toast.LENGTH_SHORT).show() }
        }
    }

    fun share(context: Context, paths: List<String>) {
        val uris = ArrayList(paths.mapNotNull {
            val f = File(it)
            if (f.exists() && f.isFile) FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f) else null
        })
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).apply {
            type = "*/*"; putExtra(Intent.EXTRA_STREAM, uris[0]); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"; putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share ${uris.size} file(s)").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun compressToZip(paths: List<String>, outZip: File): Result<File> = runCatching {
        var target = outZip
        var i = 1
        while (target.exists() && i < 1000) {
            target = File(outZip.parentFile, "${outZip.nameWithoutExtension} ($i).zip"); i++
        }
        ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zos ->
            fun add(f: File, entryName: String) {
                if (f.isDirectory) {
                    val kids = f.listFiles() ?: return
                    if (kids.isEmpty()) { zos.putNextEntry(ZipEntry("$entryName/")); zos.closeEntry() }
                    else kids.forEach { add(it, "$entryName/${it.name}") }
                } else {
                    val buf = ByteArray(16384)
                    BufferedInputStream(FileInputStream(f), buf.size).use { bis ->
                        zos.putNextEntry(ZipEntry(entryName))
                        var n: Int
                        while (bis.read(buf).also { n = it } != -1) zos.write(buf, 0, n)
                        zos.closeEntry()
                    }
                }
            }
            paths.forEach { val f = File(it); if (f.exists() && f.absolutePath != target.absolutePath) add(f, f.name) }
        }
        target
    }

    /**
     * Safe ZIP extraction with Zip-Slip path traversal protection.
     */
    fun extractZip(zipPath: String, destDir: File): Result<File> = runCatching {
        val zipFile = File(zipPath)
        require(zipFile.exists()) { "ZIP file not found" }
        var targetDir = destDir
        var i = 1
        while (targetDir.exists() && i < 1000) {
            targetDir = File(destDir.parentFile, "${destDir.name} ($i)")
            i++
        }
        targetDir.mkdirs()
        val canonicalBase = targetDir.canonicalPath + File.separator
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 16384)).use { zis ->
            var entry = zis.nextEntry
            val buf = ByteArray(16384)
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                if (!outFile.canonicalPath.startsWith(canonicalBase)) {
                    zis.closeEntry()
                    entry = zis.nextEntry
                    continue
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    BufferedOutputStream(FileOutputStream(outFile), buf.size).use { bos ->
                        var n: Int
                        while (zis.read(buf).also { n = it } != -1) bos.write(buf, 0, n)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        targetDir
    }

    fun openAllFilesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
        }
    }

    fun checkUpdate(context: Context): Result<UpdateInfo> = runCatching {
        val current = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "2.0.0"
        val conn = (URL("https://api.github.com/repos/veDi2523/RustFiles-Android-/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000; readTimeout = 10000
            setRequestProperty("User-Agent", "Rustfiles/$current")
            setRequestProperty("Accept", "application/vnd.github+json")
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val j = JSONObject(body)
        val tag = j.optString("tag_name")
        val latest = tag.removePrefix("v").removePrefix("V")
        var apkUrl = ""; var apkSize = 0L
        val assets = j.optJSONArray("assets") ?: JSONArray()
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk", true)) {
                apkUrl = a.optString("browser_download_url"); apkSize = a.optLong("size"); break
            }
        }
        UpdateInfo(compareSemver(latest, current) > 0, current, tag, latest, apkUrl, apkSize, j.optString("body").take(320))
    }

    fun downloadAndInstall(context: Context, apkUrl: String): Result<Unit> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            error("Allow unknown app installs, then tap Download again")
        }
        val out = File(context.cacheDir, "rustfiles-update.apk").apply { if (exists()) delete() }
        var url = apkUrl; var conn: HttpURLConnection; var hops = 0
        while (true) {
            conn = (URL(url).openConnection() as HttpURLConnection).apply { instanceFollowRedirects = true; connectTimeout = 15000; readTimeout = 30000 }
            if (conn.responseCode in 300..399 && hops < 5) {
                url = conn.getHeaderField("Location") ?: break; conn.disconnect(); hops++; continue
            }
            break
        }
        conn.inputStream.use { ins -> FileOutputStream(out).use { ins.copyTo(it) } }
        conn.disconnect()
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = a.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val c = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}
