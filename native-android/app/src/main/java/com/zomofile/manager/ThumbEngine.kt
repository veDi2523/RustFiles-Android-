package com.zomofile.manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.util.Size
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object ThumbEngine {
    private val memCache = object : LruCache<String, List<Bitmap>>(160) {}

    private fun cacheFile(context: Context, key: String): File {
        val dir = File(context.cacheDir, "rf_thumbs").apply { if (!exists()) mkdirs() }
        val hex = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$hex.jpg")
    }

    private fun scale(src: Bitmap, maxDim: Int): Bitmap {
        if (src.width <= maxDim && src.height <= maxDim) return src
        val r = src.width.toFloat() / src.height.coerceAtLeast(1).toFloat()
        val w = if (r >= 1f) maxDim else (maxDim * r).toInt().coerceAtLeast(1)
        val h = if (r >= 1f) (maxDim / r).toInt().coerceAtLeast(1) else maxDim
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    fun loadFrames(context: Context, entry: FileEntry): List<Bitmap> {
        val key = "${entry.path}|${entry.modified}"
        memCache.get(key)?.let { return it }
        if (entry.isDir) {
            val preview = loadFolderPreviews(context, entry.path)
            if (preview.isNotEmpty()) memCache.put(key, preview)
            return preview
        }
        val ext = entry.ext.lowercase()
        val frames = when {
            ext in IMG_EXTS -> loadImageThumb(context, entry, key)?.let { listOf(it) }
            ext in VID_EXTS -> loadVideoFrames(context, entry, key)
            ext == "pdf" -> loadPdfThumb(context, entry, key)?.let { listOf(it) }
            ext == "apk" -> loadApkThumb(context, entry, key)?.let { listOf(it) }
            else -> null
        } ?: emptyList()
        if (frames.isNotEmpty()) memCache.put(key, frames)
        return frames
    }

    /**
     * Loads up to 4 dynamic child previews for a non-empty folder (2x2 mosaic tile).
     */
    private fun loadFolderPreviews(context: Context, folderPath: String): List<Bitmap> {
        val dir = File(folderPath)
        val children = try {
            dir.listFiles()?.filter { !it.name.startsWith('.') && it.isFile }?.sortedByDescending { it.lastModified() } ?: return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        val result = mutableListOf<Bitmap>()
        for (child in children) {
            if (result.size >= 4) break
            val ext = child.extension.lowercase()
            val fe = FileEntry(child.name, child.absolutePath, false, child.length(), ext, 0, child.lastModified() / 1000L)
            val key = "${fe.path}|${fe.modified}"
            val bmp = when {
                ext in IMG_EXTS -> loadImageThumb(context, fe, key)
                ext in VID_EXTS -> loadVideoFrames(context, fe, key).firstOrNull()
                ext == "pdf" -> loadPdfThumb(context, fe, key)
                ext == "apk" -> loadApkThumb(context, fe, key)
                else -> null
            }
            if (bmp != null) result.add(bmp)
        }
        return result
    }

    private fun loadImageThumb(context: Context, entry: FileEntry, key: String): Bitmap? = try {
        val cf = cacheFile(context, key)
        if (cf.exists() && cf.length() > 0L) BitmapFactory.decodeFile(cf.absolutePath)
        else {
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(entry.path, b)
            val opts = BitmapFactory.Options().apply { inSampleSize = (maxOf(b.outWidth, b.outHeight) / 260).coerceAtLeast(1) }
            val raw = BitmapFactory.decodeFile(entry.path, opts) ?: return null
            val scaled = scale(raw, 260)
            FileOutputStream(cf).use { scaled.compress(Bitmap.CompressFormat.JPEG, 76, it) }
            scaled
        }
    } catch (_: Exception) { null }

    private fun loadVideoFrames(context: Context, entry: FileEntry, key: String): List<Bitmap> {
        val out = mutableListOf<Bitmap>()
        val files = listOf(cacheFile(context, "$key|v0"), cacheFile(context, "$key|v1"), cacheFile(context, "$key|v2"))
        val cached = files.mapNotNull { if (it.exists() && it.length() > 0L) BitmapFactory.decodeFile(it.absolutePath) else null }
        if (cached.isNotEmpty()) return cached

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(entry.path)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val times = if (dur > 1500L) listOf(dur * 150L, dur * 450L, dur * 750L) else listOf(0L)
            times.forEachIndexed { idx, us ->
                val raw = mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: mmr.frameAtTime
                if (raw != null) {
                    val scaled = scale(raw, 260)
                    runCatching { FileOutputStream(files[idx]).use { scaled.compress(Bitmap.CompressFormat.JPEG, 72, it) } }
                    out.add(scaled)
                    if (scaled !== raw) raw.recycle()
                }
            }
        } catch (_: Exception) { } finally { runCatching { mmr.release() } }

        // Reliable Android system fallback for stubborn codecs/formats
        if (out.isEmpty()) {
            val fallback = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ThumbnailUtils.createVideoThumbnail(File(entry.path), Size(260, 260), CancellationSignal())
                } else {
                    @Suppress("DEPRECATION")
                    ThumbnailUtils.createVideoThumbnail(entry.path, android.provider.MediaStore.Video.Thumbnails.MINI_KIND)
                }
            } catch (_: Exception) { null }
            if (fallback != null) {
                val scaled = scale(fallback, 260)
                runCatching { FileOutputStream(files[0]).use { scaled.compress(Bitmap.CompressFormat.JPEG, 72, it) } }
                out.add(scaled)
            }
        }
        return out
    }

    private fun loadPdfThumb(context: Context, entry: FileEntry, key: String): Bitmap? = try {
        val cf = cacheFile(context, key)
        if (cf.exists() && cf.length() > 0L) BitmapFactory.decodeFile(cf.absolutePath)
        else ParcelFileDescriptor.open(File(entry.path), ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                if (r.pageCount <= 0) null else r.openPage(0).use { page ->
                    val w = 240
                    val h = (page.height * (w.toFloat() / page.width.coerceAtLeast(1))).toInt().coerceIn(110, 340)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    FileOutputStream(cf).use { bmp.compress(Bitmap.CompressFormat.JPEG, 78, it) }
                    bmp
                }
            }
        }
    } catch (_: Exception) { null }

    private fun loadApkThumb(context: Context, entry: FileEntry, key: String): Bitmap? = try {
        val cf = cacheFile(context, key)
        if (cf.exists() && cf.length() > 0L) BitmapFactory.decodeFile(cf.absolutePath)
        else {
            val pm = context.packageManager
            val ai = pm.getPackageArchiveInfo(entry.path, 0)?.applicationInfo ?: return null
            ai.sourceDir = entry.path
            ai.publicSourceDir = entry.path
            val d = ai.loadIcon(pm)
            val bmp = if (d is BitmapDrawable && d.bitmap != null) scale(d.bitmap, 160)
            else Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888).also {
                val c = Canvas(it); c.drawColor(Color.WHITE); d.setBounds(0, 0, 160, 160); d.draw(c)
            }
            FileOutputStream(cf).use { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            bmp
        }
    } catch (_: Exception) { null }
}
