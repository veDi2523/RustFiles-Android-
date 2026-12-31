package com.zomofile.manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object ThumbEngine {
    private val memCache = object : LruCache<String, List<Bitmap>>(120) {}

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

    private fun loadImageThumb(context: Context, entry: FileEntry, key: String): Bitmap? = try {
        val cf = cacheFile(context, key)
        if (cf.exists()) BitmapFactory.decodeFile(cf.absolutePath)
        else {
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(entry.path, b)
            val opts = BitmapFactory.Options().apply { inSampleSize = (maxOf(b.outWidth, b.outHeight) / 240).coerceAtLeast(1) }
            val raw = BitmapFactory.decodeFile(entry.path, opts) ?: return null
            val scaled = scale(raw, 240)
            FileOutputStream(cf).use { scaled.compress(Bitmap.CompressFormat.JPEG, 74, it) }
            scaled
        }
    } catch (_: Exception) { null }

    private fun loadVideoFrames(context: Context, entry: FileEntry, key: String): List<Bitmap> {
        val out = mutableListOf<Bitmap>()
        val files = listOf(cacheFile(context, "$key|0"), cacheFile(context, "$key|1"), cacheFile(context, "$key|2"))
        if (files.all { it.exists() }) {
            files.forEach { BitmapFactory.decodeFile(it.absolutePath)?.let(out::add) }
            return out
        }
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(entry.path)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val times = if (dur > 1500L) listOf(dur * 150L, dur * 450L, dur * 750L) else listOf(0L)
            times.forEachIndexed { idx, us ->
                val raw = mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@forEachIndexed
                val scaled = scale(raw, 240)
                FileOutputStream(files[idx]).use { scaled.compress(Bitmap.CompressFormat.JPEG, 70, it) }
                out.add(scaled)
                if (scaled !== raw) raw.recycle()
            }
        } catch (_: Exception) { } finally { runCatching { mmr.release() } }
        return out
    }

    private fun loadPdfThumb(context: Context, entry: FileEntry, key: String): Bitmap? = try {
        val cf = cacheFile(context, key)
        if (cf.exists()) BitmapFactory.decodeFile(cf.absolutePath)
        else ParcelFileDescriptor.open(File(entry.path), ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                if (r.pageCount <= 0) null else r.openPage(0).use { page ->
                    val w = 220
                    val h = (page.height * (w.toFloat() / page.width.coerceAtLeast(1))).toInt().coerceIn(100, 320)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    FileOutputStream(cf).use { bmp.compress(Bitmap.CompressFormat.JPEG, 76, it) }
                    bmp
                }
            }
        }
    } catch (_: Exception) { null }

    private fun loadApkThumb(context: Context, entry: FileEntry, key: String): Bitmap? = try {
        val cf = cacheFile(context, key)
        if (cf.exists()) BitmapFactory.decodeFile(cf.absolutePath)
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
