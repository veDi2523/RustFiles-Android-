package com.zomofile.manager

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class MainActivity : TauriActivity() {
  override val handleBackNavigation: Boolean = false
  private var webViewRef: WebView? = null
  private val thumbPool = Executors.newFixedThreadPool(2)
  @Volatile private var unlockedDek: ByteArray? = null
  @Volatile private var suppressAutoLockOnce: Boolean = false
  private val secureRandom = SecureRandom()
  private val ioPool = Executors.newSingleThreadExecutor()
  private val BIO_KEY_ALIAS = "rustfiles_vault_bio_key"

  override fun onStop() {
    super.onStop()
    if (suppressAutoLockOnce) {
      suppressAutoLockOnce = false
      return
    }
    if (unlockedDek != null) {
      unlockedDek = null
      clearVaultPreviews()
      val wv = webViewRef
      if (wv != null) {
        runOnUiThread {
          wv.evaluateJavascript("window.__zomoVaultAutoLocked && window.__zomoVaultAutoLocked()", null)
        }
      }
    }
  }

  private fun getOrCreateBioKey(): SecretKey {
    val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = ks.getKey(BIO_KEY_ALIAS, null)
    if (existing is SecretKey) return existing
    val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    val spec = KeyGenParameterSpec.Builder(
      BIO_KEY_ALIAS,
      KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
    )
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setKeySize(256)
      .build()
    kg.init(spec)
    return kg.generateKey()
  }

  private fun bioEncrypt(plain: ByteArray): ByteArray {
    val key = getOrCreateBioKey()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val iv = cipher.iv
    val ct = cipher.doFinal(plain)
    return ByteArray(1 + iv.size + ct.size).also {
      it[0] = iv.size.toByte()
      System.arraycopy(iv, 0, it, 1, iv.size)
      System.arraycopy(ct, 0, it, 1 + iv.size, ct.size)
    }
  }

  private fun bioDecrypt(blob: ByteArray): ByteArray {
    val ivLen = blob[0].toInt() and 0xff
    val iv = blob.copyOfRange(1, 1 + ivLen)
    val ct = blob.copyOfRange(1 + ivLen, blob.size)
    val key = getOrCreateBioKey()
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
    return cipher.doFinal(ct)
  }

  override fun onDestroy() {
    clearVaultPreviews()
    unlockedDek = null
    super.onDestroy()
  }

  private fun vaultDir(): File {
    val d = File(filesDir, "private_vault")
    if (!d.exists()) {
      d.mkdirs()
      try { File(d, ".nomedia").createNewFile() } catch (_: Exception) { }
    }
    return d
  }

  private fun vaultPreviewDir(): File {
    val d = File(cacheDir, "vault_preview")
    if (!d.exists()) d.mkdirs()
    return d
  }

  private fun clearVaultPreviews() {
    try {
      val d = File(cacheDir, "vault_preview")
      if (d.exists()) d.listFiles()?.forEach { it.delete() }
    } catch (_: Exception) { }
  }

  private fun vaultMetaFile(): File = File(vaultDir(), "vault.meta")
  private fun vaultIndexFile(): File = File(vaultDir(), "index.enc")

  private fun deriveKek128(secret: String, salt: ByteArray): ByteArray {
    val spec = PBEKeySpec(secret.toCharArray(), salt, 100_000, 128)
    return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
  }

  private fun gcmEncrypt(keyBytes: ByteArray, plain: ByteArray): ByteArray {
    val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
    val ct = cipher.doFinal(plain)
    return ByteArray(iv.size + ct.size).also {
      System.arraycopy(iv, 0, it, 0, iv.size)
      System.arraycopy(ct, 0, it, iv.size, ct.size)
    }
  }

  private fun gcmDecrypt(keyBytes: ByteArray, blob: ByteArray): ByteArray {
    if (blob.size < 28) throw IllegalArgumentException("Corrupted vault data")
    val iv = blob.copyOfRange(0, 12)
    val ct = blob.copyOfRange(12, blob.size)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
    return cipher.doFinal(ct)
  }

  private fun encryptFileGcm(keyBytes: ByteArray, src: File, dst: File) {
    val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
    FileOutputStream(dst).use { rawOut ->
      rawOut.write(iv)
      CipherOutputStream(BufferedOutputStream(rawOut, 16384), cipher).use { cos ->
        BufferedInputStream(FileInputStream(src), 16384).use { bis ->
          val buf = ByteArray(16384)
          var n: Int
          while (bis.read(buf).also { n = it } != -1) cos.write(buf, 0, n)
        }
      }
    }
  }

  private fun decryptFileGcm(keyBytes: ByteArray, src: File, dst: File) {
    FileInputStream(src).use { rawIn ->
      val iv = ByteArray(12)
      var read = 0
      while (read < 12) {
        val r = rawIn.read(iv, read, 12 - read)
        if (r <= 0) throw IllegalArgumentException("Corrupted encrypted file")
        read += r
      }
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
      CipherInputStream(BufferedInputStream(rawIn, 16384), cipher).use { cis ->
        BufferedOutputStream(FileOutputStream(dst), 16384).use { bos ->
          val buf = ByteArray(16384)
          var n: Int
          while (cis.read(buf).also { n = it } != -1) bos.write(buf, 0, n)
        }
      }
    }
  }

  private fun generateRecoveryCode(): String {
    val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val sb = StringBuilder()
    for (i in 0 until 16) {
      if (i > 0 && i % 4 == 0) sb.append('-')
      sb.append(chars[secureRandom.nextInt(chars.length)])
    }
    return sb.toString()
  }

  private fun loadVaultIndex(dek: ByteArray): JSONArray {
    val f = vaultIndexFile()
    if (!f.exists()) return JSONArray()
    return try {
      val plain = gcmDecrypt(dek, f.readBytes())
      JSONArray(String(plain, Charsets.UTF_8))
    } catch (_: Exception) {
      JSONArray()
    }
  }

  private fun saveVaultIndex(dek: ByteArray, arr: JSONArray) {
    val enc = gcmEncrypt(dek, arr.toString().toByteArray(Charsets.UTF_8))
    vaultIndexFile().writeBytes(enc)
  }

  private fun deleteDirRecursive(f: File) {
    if (f.isDirectory) f.listFiles()?.forEach { deleteDirRecursive(it) }
    f.delete()
  }

  private fun maskEmail(email: String): String {
    val at = email.indexOf('@')
    if (at <= 1) return email
    val lead = email.substring(0, 2.coerceAtMost(at))
    return "$lead***${email.substring(at)}"
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
    requestAllFilesAccessIfNeeded()

    onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
      override fun handleOnBackPressed() {
        val wv = webViewRef
        if (wv == null) {
          finish()
          return
        }
        wv.evaluateJavascript("(function(){ return window.__zomoBack ? window.__zomoBack() : false; })()") { res ->
          if (res != "true") {
            finish()
          }
        }
      }
    })
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onWebViewCreate(webView: WebView) {
    super.onWebViewCreate(webView)
    webViewRef = webView
    webView.settings.mediaPlaybackRequiresUserGesture = false
    webView.addJavascriptInterface(ZomoBridge(), "ZomoAndroid")
  }

  private fun resolveMime(file: File, hint: String?): String {
    if (!hint.isNullOrBlank() && hint != "*/*") return hint
    val ext = file.extension.lowercase()
    if (ext == "apk") return "application/vnd.android.package-archive"
    if (ext == "apks" || ext == "xapk") return "application/octet-stream"
    if (ext == "md") return "text/plain"
    if (ext == "log") return "text/plain"
    if (ext == "json") return "application/json"
    if (ext == "pdf") return "application/pdf"
    val detected = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    return detected ?: "*/*"
  }

  private fun requestAllFilesAccessIfNeeded() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
      openAllFilesSettingsInternal()
    }
  }

  private fun openAllFilesSettingsInternal() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      try {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
          data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
      } catch (_: Exception) {
        try {
          startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        } catch (_: Exception) { }
      }
    }
  }

  inner class ZomoBridge {
    @JavascriptInterface
    fun openFile(path: String, mimeHint: String?): String {
      return try {
        val file = File(path)
        if (!file.exists()) return "File does not exist"
        val mime = resolveMime(file, mimeHint)
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)

        if (file.extension.equals("apk", ignoreCase = true) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          if (!packageManager.canRequestPackageInstalls()) {
            runOnUiThread {
              Toast.makeText(this@MainActivity, "Allow installing unknown apps for Rustfiles", Toast.LENGTH_LONG).show()
              val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              }
              startActivity(settingsIntent)
            }
            return "PERMISSION_INSTALL"
          }
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(uri, mime)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "Open with").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread {
          try {
            startActivity(intent)
          } catch (_: ActivityNotFoundException) {
            try {
              startActivity(chooser)
            } catch (_: Exception) {
              Toast.makeText(this@MainActivity, "No app found to open this file", Toast.LENGTH_SHORT).show()
            }
          }
        }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to open file"
      }
    }

    @JavascriptInterface
    fun openWithChooser(path: String, mimeHint: String?): String {
      return try {
        val file = File(path)
        if (!file.exists()) return "File does not exist"
        val mime = resolveMime(file, mimeHint)
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(uri, mime)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(intent, "Open with").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread {
          try {
            startActivity(chooser)
          } catch (_: Exception) {
            Toast.makeText(this@MainActivity, "No app found to open this file", Toast.LENGTH_SHORT).show()
          }
        }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to open chooser"
      }
    }

    @JavascriptInterface
    fun shareFile(path: String, mimeHint: String?): String {
      return try {
        val file = File(path)
        if (!file.exists()) return "File does not exist"
        val mime = resolveMime(file, mimeHint)
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
          type = mime
          putExtra(Intent.EXTRA_STREAM, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Share ${file.name}").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread { startActivity(chooser) }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to share file"
      }
    }

    @JavascriptInterface
    fun shareMultiple(pathsJson: String): String {
      return try {
        val arr = JSONArray(pathsJson)
        val uris = ArrayList<Uri>()
        for (i in 0 until arr.length()) {
          val file = File(arr.getString(i))
          if (file.exists() && file.isFile) {
            uris.add(FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file))
          }
        }
        if (uris.isEmpty()) return "No files to share"
        val intent = if (uris.size == 1) {
          Intent(Intent.ACTION_SEND).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_STREAM, uris[0])
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        } else {
          Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
          }
        }
        val chooser = Intent.createChooser(intent, "Share ${uris.size} file(s)").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread { startActivity(chooser) }
        "OK"
      } catch (e: Exception) {
        e.message ?: "Failed to share files"
      }
    }

    private fun zipAddFile(zos: ZipOutputStream, file: File, entryName: String) {
      if (file.isDirectory) {
        val children = file.listFiles() ?: return
        if (children.isEmpty()) {
          val dirName = if (entryName.endsWith("/")) entryName else "$entryName/"
          zos.putNextEntry(ZipEntry(dirName))
          zos.closeEntry()
        } else {
          for (child in children) {
            zipAddFile(zos, child, "$entryName/${child.name}")
          }
        }
        return
      }
      val buf = ByteArray(16384)
      BufferedInputStream(FileInputStream(file), buf.size).use { bis ->
        zos.putNextEntry(ZipEntry(entryName))
        var n: Int
        while (bis.read(buf).also { n = it } != -1) {
          zos.write(buf, 0, n)
        }
        zos.closeEntry()
      }
    }

    @JavascriptInterface
    fun compressToZip(pathsJson: String, outZipPath: String): String {
      return try {
        val arr = JSONArray(pathsJson)
        if (arr.length() == 0) return "Nothing selected"
        var target = File(outZipPath)
        if (target.exists()) {
          val base = target.nameWithoutExtension
          val parent = target.parentFile
          var idx = 1
          while (target.exists() && idx < 1000) {
            target = File(parent, "$base ($idx).zip")
            idx++
          }
        }
        ZipOutputStream(BufferedOutputStream(FileOutputStream(target))).use { zos ->
          for (i in 0 until arr.length()) {
            val file = File(arr.getString(i))
            if (file.exists() && file.absolutePath != target.absolutePath) {
              zipAddFile(zos, file, file.name)
            }
          }
        }
        "OK:${target.name}"
      } catch (e: Exception) {
        e.message ?: "Compression failed"
      }
    }

    private fun thumbCacheFile(path: String, modified: Long, suffix: String): File {
      val dir = File(cacheDir, "zomo_thumbs").apply { if (!exists()) mkdirs() }
      val raw = "$path|$modified|$suffix"
      val md = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
      val hex = md.joinToString("") { "%02x".format(it) }
      return File(dir, "$hex.jpg")
    }

    private fun scaleBitmap(src: Bitmap, maxDim: Int): Bitmap {
      val w = src.width
      val h = src.height
      if (w <= maxDim && h <= maxDim) return src
      val ratio = w.toFloat() / h.toFloat()
      val nw = if (ratio >= 1f) maxDim else (maxDim * ratio).toInt().coerceAtLeast(1)
      val nh = if (ratio >= 1f) (maxDim / ratio).toInt().coerceAtLeast(1) else maxDim
      return Bitmap.createScaledBitmap(src, nw, nh, true)
    }

    private fun bitmapToDataUrl(bmp: Bitmap, quality: Int = 72): String {
      val out = ByteArrayOutputStream()
      bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
      return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun fileToDataUrl(f: File): String {
      val bytes = f.readBytes()
      return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun saveJpeg(bmp: Bitmap, target: File, quality: Int = 72) {
      FileOutputStream(target).use { fos -> bmp.compress(Bitmap.CompressFormat.JPEG, quality, fos) }
    }

    private fun drawableToBitmap(d: Drawable, size: Int): Bitmap {
      if (d is BitmapDrawable && d.bitmap != null) return scaleBitmap(d.bitmap, size)
      val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(bmp)
      canvas.drawColor(Color.WHITE)
      d.setBounds(0, 0, size, size)
      d.draw(canvas)
      return bmp
    }

    private fun deliverThumbResult(cbId: String, payloadJson: String) {
      val wv = webViewRef ?: return
      runOnUiThread {
        wv.evaluateJavascript("window.__zomoThumbCb && window.__zomoThumbCb('$cbId', $payloadJson)", null)
      }
    }

    @JavascriptInterface
    fun requestThumbAsync(path: String, kind: String, cbId: String) {
      thumbPool.execute {
        try {
          val file = File(path)
          if (!file.exists()) {
            deliverThumbResult(cbId, "null")
            return@execute
          }
          val mod = file.lastModified()
          when (kind) {
            "video" -> {
              // Generate up to 3 evenly spaced frames for moving video thumbnail preview
              val c0 = thumbCacheFile(path, mod, "v0")
              val c1 = thumbCacheFile(path, mod, "v1")
              val c2 = thumbCacheFile(path, mod, "v2")
              val urls = JSONArray()
              if (c0.exists() && c1.exists() && c2.exists()) {
                urls.put(fileToDataUrl(c0))
                urls.put(fileToDataUrl(c1))
                urls.put(fileToDataUrl(c2))
                deliverThumbResult(cbId, urls.toString())
                return@execute
              }
              val mmr = MediaMetadataRetriever()
              try {
                mmr.setDataSource(path)
                val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val marks = if (durMs > 1500L) {
                  listOf((durMs * 150L) to c0, (durMs * 450L) to c1, (durMs * 750L) to c2)
                } else {
                  listOf(0L to c0)
                }
                for ((timeUs, cacheF) in marks) {
                  val raw = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                  val scaled = scaleBitmap(raw, 260)
                  saveJpeg(scaled, cacheF, 70)
                  urls.put(bitmapToDataUrl(scaled, 70))
                  if (scaled !== raw) raw.recycle()
                  scaled.recycle()
                }
              } finally {
                try { mmr.release() } catch (_: Exception) { }
              }
              deliverThumbResult(cbId, if (urls.length() > 0) urls.toString() else "null")
            }
            "pdf" -> {
              val cacheF = thumbCacheFile(path, mod, "pdf")
              if (cacheF.exists()) {
                deliverThumbResult(cbId, JSONArray().put(fileToDataUrl(cacheF)).toString())
                return@execute
              }
              val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
              pfd.use {
                PdfRenderer(it).use { renderer ->
                  if (renderer.pageCount > 0) {
                    renderer.openPage(0).use { page ->
                      val maxW = 240
                      val scale = maxW.toFloat() / page.width.coerceAtLeast(1)
                      val h = (page.height * scale).toInt().coerceIn(100, 340)
                      val bmp = Bitmap.createBitmap(maxW, h, Bitmap.Config.ARGB_8888)
                      bmp.eraseColor(Color.WHITE)
                      page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                      saveJpeg(bmp, cacheF, 76)
                      val url = bitmapToDataUrl(bmp, 76)
                      bmp.recycle()
                      deliverThumbResult(cbId, JSONArray().put(url).toString())
                      return@execute
                    }
                  }
                }
              }
              deliverThumbResult(cbId, "null")
            }
            "apk" -> {
              val cacheF = thumbCacheFile(path, mod, "apk")
              if (cacheF.exists()) {
                deliverThumbResult(cbId, JSONArray().put(fileToDataUrl(cacheF)).toString())
                return@execute
              }
              val pm = packageManager
              val pkgInfo = pm.getPackageArchiveInfo(path, 0)
              val appInfo = pkgInfo?.applicationInfo
              if (appInfo != null) {
                appInfo.sourceDir = path
                appInfo.publicSourceDir = path
                val icon = appInfo.loadIcon(pm)
                val bmp = drawableToBitmap(icon, 160)
                saveJpeg(bmp, cacheF, 82)
                val url = bitmapToDataUrl(bmp, 82)
                bmp.recycle()
                deliverThumbResult(cbId, JSONArray().put(url).toString())
                return@execute
              }
              deliverThumbResult(cbId, "null")
            }
            else -> deliverThumbResult(cbId, "null")
          }
        } catch (_: Exception) {
          deliverThumbResult(cbId, "null")
        }
      }
    }

    /* ===== 128-bit AES-GCM Private Vault ===== */
    @JavascriptInterface
    fun vaultStatus(): String {
      val metaF = vaultMetaFile()
      val obj = JSONObject()
      obj.put("setup", metaF.exists())
      obj.put("unlocked", unlockedDek != null)
      if (metaF.exists()) {
        try {
          val m = JSONObject(metaF.readText())
          val email = m.optString("email", "")
          obj.put("maskedEmail", maskEmail(email))
          obj.put("count", unlockedDek?.let { loadVaultIndex(it).length() } ?: -1)
        } catch (_: Exception) {
          obj.put("maskedEmail", "")
          obj.put("count", -1)
        }
      } else {
        obj.put("maskedEmail", "")
        obj.put("count", 0)
      }
      return obj.toString()
    }

    @JavascriptInterface
    fun vaultSetup(password: String, email: String): String {
      return try {
        val cleanPw = password.trim()
        val cleanEmail = email.trim()
        if (cleanPw.length < 4) return "ERR:Password must be at least 4 characters"
        if (!cleanEmail.contains("@") || !cleanEmail.contains(".")) return "ERR:Enter a valid recovery email"
        val dek = ByteArray(16).also { secureRandom.nextBytes(it) }
        val pwSalt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val pwKek = deriveKek128(cleanPw, pwSalt)
        val pwWrapped = gcmEncrypt(pwKek, dek)

        val recoveryCode = generateRecoveryCode()
        val recSalt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val recKek = deriveKek128(recoveryCode, recSalt)
        val recWrapped = gcmEncrypt(recKek, dek)

        val meta = JSONObject().apply {
          put("algo", "AES-128-GCM")
          put("email", cleanEmail)
          put("pwSalt", Base64.encodeToString(pwSalt, Base64.NO_WRAP))
          put("pwWrappedDek", Base64.encodeToString(pwWrapped, Base64.NO_WRAP))
          put("recSalt", Base64.encodeToString(recSalt, Base64.NO_WRAP))
          put("recWrappedDek", Base64.encodeToString(recWrapped, Base64.NO_WRAP))
        }
        vaultMetaFile().writeText(meta.toString())
        saveVaultIndex(dek, JSONArray())
        unlockedDek = dek
        "OK:$recoveryCode"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Setup failed"}"
      }
    }

    @JavascriptInterface
    fun vaultUnlock(password: String): String {
      return try {
        val metaF = vaultMetaFile()
        if (!metaF.exists()) return "ERR:Vault not set up"
        val m = JSONObject(metaF.readText())
        val pwSalt = Base64.decode(m.getString("pwSalt"), Base64.NO_WRAP)
        val pwWrapped = Base64.decode(m.getString("pwWrappedDek"), Base64.NO_WRAP)
        val kek = deriveKek128(password.trim(), pwSalt)
        val dek = gcmDecrypt(kek, pwWrapped)
        unlockedDek = dek
        "OK"
      } catch (_: Exception) {
        "ERR:Incorrect password"
      }
    }

    @JavascriptInterface
    fun vaultLock() {
      unlockedDek = null
      clearVaultPreviews()
    }

    @JavascriptInterface
    fun vaultSendRecoveryEmail(code: String): String {
      return try {
        val metaF = vaultMetaFile()
        if (!metaF.exists()) return "ERR:Vault not set up"
        val email = JSONObject(metaF.readText()).optString("email", "")
        if (email.isBlank()) return "ERR:No recovery email saved"
        val body = if (code.isNotBlank()) {
          "Your Rustfiles Private Vault Recovery Code:\n\n$code\n\nKeep this email safe. Use this code in Rustfiles > Vault > Forgot Password to reset your password without losing any encrypted files."
        } else {
          "Password reset requested for your Rustfiles Private Vault ($email).\n\nFind the Rustfiles Recovery Code email you saved during vault setup, then enter it inside Rustfiles > Vault > Forgot Password."
        }
        val intent = Intent(Intent.ACTION_SENDTO).apply {
          data = Uri.parse("mailto:${Uri.encode(email)}")
          putExtra(Intent.EXTRA_EMAIL, arrayOf(email))
          putExtra(Intent.EXTRA_SUBJECT, "Rustfiles Private Vault - Recovery Code")
          putExtra(Intent.EXTRA_TEXT, body)
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread {
          try {
            suppressAutoLockOnce = true
            startActivity(Intent.createChooser(intent, "Send recovery email"))
          } catch (_: Exception) {
            Toast.makeText(this@MainActivity, "No email app found", Toast.LENGTH_SHORT).show()
          }
        }
        "OK:$email"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Could not open email app"}"
      }
    }

    @JavascriptInterface
    fun vaultResetPassword(recoveryCode: String, newPassword: String): String {
      return try {
        val cleanCode = recoveryCode.trim().uppercase()
        val cleanPw = newPassword.trim()
        if (cleanPw.length < 4) return "ERR:New password must be at least 4 characters"
        val metaF = vaultMetaFile()
        if (!metaF.exists()) return "ERR:Vault not set up"
        val m = JSONObject(metaF.readText())
        val recSalt = Base64.decode(m.getString("recSalt"), Base64.NO_WRAP)
        val recWrapped = Base64.decode(m.getString("recWrappedDek"), Base64.NO_WRAP)
        val recKek = deriveKek128(cleanCode, recSalt)
        val dek = gcmDecrypt(recKek, recWrapped)

        // Re-wrap existing DEK with new password & a fresh recovery code (no need to re-encrypt files)
        val newPwSalt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val newPwWrapped = gcmEncrypt(deriveKek128(cleanPw, newPwSalt), dek)
        val newCode = generateRecoveryCode()
        val newRecSalt = ByteArray(16).also { secureRandom.nextBytes(it) }
        val newRecWrapped = gcmEncrypt(deriveKek128(newCode, newRecSalt), dek)

        m.put("pwSalt", Base64.encodeToString(newPwSalt, Base64.NO_WRAP))
        m.put("pwWrappedDek", Base64.encodeToString(newPwWrapped, Base64.NO_WRAP))
        m.put("recSalt", Base64.encodeToString(newRecSalt, Base64.NO_WRAP))
        m.put("recWrappedDek", Base64.encodeToString(newRecWrapped, Base64.NO_WRAP))
        metaF.writeText(m.toString())
        unlockedDek = dek
        "OK:$newCode"
      } catch (_: Exception) {
        "ERR:Invalid recovery code"
      }
    }

    @JavascriptInterface
    fun vaultList(): String {
      val dek = unlockedDek ?: return "[]"
      return loadVaultIndex(dek).toString()
    }

    @JavascriptInterface
    fun vaultHideFiles(pathsJson: String): String {
      val dek = unlockedDek ?: return "ERR:LOCKED"
      return try {
        val arr = JSONArray(pathsJson)
        val index = loadVaultIndex(dek)
        var moved = 0
        for (i in 0 until arr.length()) {
          val p = arr.getString(i)
          val src = File(p)
          if (!src.exists() || src.isDirectory) continue
          val id = "${System.currentTimeMillis()}_${secureRandom.nextInt(9999)}"
          val dst = File(vaultDir(), "$id.vlt")
          encryptFileGcm(dek, src, dst)
          val entry = JSONObject().apply {
            put("id", id)
            put("name", src.name)
            put("originalPath", p)
            put("ext", src.extension.lowercase())
            put("size", src.length())
            put("addedAt", System.currentTimeMillis() / 1000L)
          }
          index.put(entry)
          src.delete()
          try {
            MediaScannerConnection.scanFile(this@MainActivity, arrayOf(p), null, null)
          } catch (_: Exception) { }
          moved++
        }
        saveVaultIndex(dek, index)
        "OK:$moved"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Failed to encrypt file"}"
      }
    }

    @JavascriptInterface
    fun vaultRestore(id: String): String {
      val dek = unlockedDek ?: return "ERR:LOCKED"
      return try {
        val index = loadVaultIndex(dek)
        var found: JSONObject? = null
        val kept = JSONArray()
        for (i in 0 until index.length()) {
          val item = index.getJSONObject(i)
          if (item.getString("id") == id && found == null) found = item else kept.put(item)
        }
        if (found == null) return "ERR:Item not found"
        val encFile = File(vaultDir(), "$id.vlt")
        if (!encFile.exists()) {
          saveVaultIndex(dek, kept)
          return "ERR:Encrypted blob missing"
        }
        var dst = File(found.getString("originalPath"))
        dst.parentFile?.mkdirs()
        if (dst.exists()) {
          val stem = dst.nameWithoutExtension
          val ext = if (dst.extension.isEmpty()) "" else ".${dst.extension}"
          dst = File(dst.parentFile, "${stem}_restored_${System.currentTimeMillis() % 10000}$ext")
        }
        decryptFileGcm(dek, encFile, dst)
        encFile.delete()
        saveVaultIndex(dek, kept)
        try {
          MediaScannerConnection.scanFile(this@MainActivity, arrayOf(dst.absolutePath), null, null)
        } catch (_: Exception) { }
        "OK:${dst.name}"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Restore failed"}"
      }
    }

    @JavascriptInterface
    fun vaultDelete(id: String): String {
      val dek = unlockedDek ?: return "ERR:LOCKED"
      return try {
        val index = loadVaultIndex(dek)
        val kept = JSONArray()
        for (i in 0 until index.length()) {
          val item = index.getJSONObject(i)
          if (item.getString("id") != id) kept.put(item)
        }
        File(vaultDir(), "$id.vlt").delete()
        saveVaultIndex(dek, kept)
        "OK"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Delete failed"}"
      }
    }

    @JavascriptInterface
    fun vaultOpenPreview(id: String): String {
      val dek = unlockedDek ?: return "ERR:LOCKED"
      return try {
        val index = loadVaultIndex(dek)
        var targetItem: JSONObject? = null
        for (i in 0 until index.length()) {
          val it = index.getJSONObject(i)
          if (it.getString("id") == id) { targetItem = it; break }
        }
        if (targetItem == null) return "ERR:Item not found"
        val encFile = File(vaultDir(), "$id.vlt")
        if (!encFile.exists()) return "ERR:Missing file"
        val ext = targetItem.optString("ext", "")
        val suffix = if (ext.isNotEmpty()) ".$ext" else ""
        clearVaultPreviews()
        val temp = File(vaultPreviewDir(), "${id}$suffix")
        decryptFileGcm(dek, encFile, temp)
        val mime = resolveMime(temp, null)
        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", temp)
        val intent = Intent(Intent.ACTION_VIEW).apply {
          setDataAndType(uri, mime)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runOnUiThread {
          try {
            suppressAutoLockOnce = true
            startActivity(Intent.createChooser(intent, "Open vault file"))
          } catch (_: Exception) {
            Toast.makeText(this@MainActivity, "No app found to open this file", Toast.LENGTH_SHORT).show()
          }
        }
        "OK"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Failed to open"}"
      }
    }

    @JavascriptInterface
    fun vaultClearPreviews() {
      clearVaultPreviews()
    }

    @JavascriptInterface
    fun vaultPreparePreview(id: String): String {
      val dek = unlockedDek ?: return "ERR:LOCKED"
      return try {
        val index = loadVaultIndex(dek)
        var targetItem: JSONObject? = null
        for (i in 0 until index.length()) {
          val it = index.getJSONObject(i)
          if (it.getString("id") == id) { targetItem = it; break }
        }
        if (targetItem == null) return "ERR:Item not found"
        val encFile = File(vaultDir(), "$id.vlt")
        if (!encFile.exists()) return "ERR:Missing file"
        val ext = targetItem.optString("ext", "")
        val suffix = if (ext.isNotEmpty()) ".$ext" else ""
        clearVaultPreviews()
        val temp = File(vaultPreviewDir(), "${id}$suffix")
        decryptFileGcm(dek, encFile, temp)
        "OK:${temp.absolutePath}"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Preview failed"}"
      }
    }

    @JavascriptInterface
    fun vaultGetThumbAsync(id: String, cbId: String) {
      val dek = unlockedDek ?: return
      thumbPool.execute {
        try {
          val encFile = File(vaultDir(), "$id.vlt")
          if (!encFile.exists() || encFile.length() > 16L * 1024L * 1024L) {
            deliverThumbResult(cbId, "null")
            return@execute
          }
          val temp = File(cacheDir, "vth_$id.tmp")
          try {
            decryptFileGcm(dek, encFile, temp)
            val raw = android.graphics.BitmapFactory.decodeFile(temp.absolutePath)
            if (raw != null) {
              val scaled = scaleBitmap(raw, 180)
              val url = bitmapToDataUrl(scaled, 70)
              if (scaled !== raw) raw.recycle()
              scaled.recycle()
              deliverThumbResult(cbId, JSONArray().put(url).toString())
              return@execute
            }
          } finally {
            try { temp.delete() } catch (_: Exception) { }
          }
          deliverThumbResult(cbId, "null")
        } catch (_: Exception) {
          deliverThumbResult(cbId, "null")
        }
      }
    }

    @JavascriptInterface
    fun biometricStatus(): String {
      val obj = JSONObject()
      val bm = BiometricManager.from(this@MainActivity)
      val bioOnly = BiometricManager.Authenticators.BIOMETRIC_STRONG or
        BiometricManager.Authenticators.BIOMETRIC_WEAK
      val canBio = bm.canAuthenticate(bioOnly) == BiometricManager.BIOMETRIC_SUCCESS
      val canCred = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        bm.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
      } else {
        false
      }
      val metaF = vaultMetaFile()
      var enabled = false
      if (metaF.exists()) {
        try {
          enabled = JSONObject(metaF.readText()).optString("bioWrappedDek", "").isNotBlank()
        } catch (_: Exception) { }
      }
      obj.put("available", canBio || canCred)
      obj.put("hasBiometric", canBio)
      obj.put("enabled", enabled)
      return obj.toString()
    }

    @JavascriptInterface
    fun vaultSetBiometric(enable: Boolean): String {
      return try {
        val metaF = vaultMetaFile()
        if (!metaF.exists()) return "ERR:Vault not set up"
        val m = JSONObject(metaF.readText())
        if (enable) {
          val dek = unlockedDek ?: return "ERR:Unlock vault first"
          val wrapped = bioEncrypt(dek)
          m.put("bioWrappedDek", Base64.encodeToString(wrapped, Base64.NO_WRAP))
        } else {
          m.remove("bioWrappedDek")
        }
        metaF.writeText(m.toString())
        "OK"
      } catch (e: Exception) {
        "ERR:${e.message ?: "Biometric setup failed"}"
      }
    }

    @JavascriptInterface
    fun vaultUnlockWithBiometric() {
      val wv = webViewRef ?: return
      val metaF = vaultMetaFile()
      if (!metaF.exists()) {
        runOnUiThread { wv.evaluateJavascript("window.__zomoBioCb && window.__zomoBioCb('ERR:Vault not set up')", null) }
        return
      }
      val wrappedB64 = try {
        JSONObject(metaF.readText()).optString("bioWrappedDek", "")
      } catch (_: Exception) { "" }
      if (wrappedB64.isBlank()) {
        runOnUiThread { wv.evaluateJavascript("window.__zomoBioCb && window.__zomoBioCb('ERR:Enable biometric inside Vault first')", null) }
        return
      }
      runOnUiThread {
        try {
          val executor = ContextCompat.getMainExecutor(this@MainActivity)
          val prompt = BiometricPrompt(
            this@MainActivity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
              override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                try {
                  val dek = bioDecrypt(Base64.decode(wrappedB64, Base64.NO_WRAP))
                  unlockedDek = dek
                  wv.evaluateJavascript("window.__zomoBioCb && window.__zomoBioCb('OK')", null)
                } catch (_: Exception) {
                  wv.evaluateJavascript("window.__zomoBioCb && window.__zomoBioCb('ERR:Biometric key expired, use password')", null)
                }
              }

              override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val safe = errString.toString().replace("'", "")
                wv.evaluateJavascript("window.__zomoBioCb && window.__zomoBioCb('ERR:$safe')", null)
              }

              override fun onAuthenticationFailed() { }
            }
          )
          val bm = BiometricManager.from(this@MainActivity)
          val bioOnly = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK
          val canBio = bm.canAuthenticate(bioOnly) == BiometricManager.BIOMETRIC_SUCCESS

          val builder = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Private Vault")
            .setSubtitle(if (canBio) "Touch fingerprint sensor or use face unlock" else "Confirm device screen lock")

          if (canBio) {
            // Force native Fingerprint / Face dialog instead of skipping straight to PIN
            builder.setAllowedAuthenticators(bioOnly)
            builder.setNegativeButtonText("Use Password")
            builder.setConfirmationRequired(false)
          } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
          } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
          }

          suppressAutoLockOnce = true
          prompt.authenticate(builder.build())
        } catch (e: Exception) {
          val safe = (e.message ?: "Biometric unavailable").replace("'", "")
          wv.evaluateJavascript("window.__zomoBioCb && window.__zomoBioCb('ERR:$safe')", null)
        }
      }
    }

    @JavascriptInterface
    fun getAppVersion(): String {
      return try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        pi.versionName ?: "1.4.0"
      } catch (_: Exception) { "1.4.0" }
    }

    @JavascriptInterface
    fun checkForUpdate() {
      val wv = webViewRef ?: return
      ioPool.execute {
        val out = JSONObject()
        try {
          val current = getAppVersion()
          out.put("currentVersion", current)
          val url = URL("https://api.github.com/repos/veDi2523/RustFiles-Android-/releases/latest")
          val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("User-Agent", "Rustfiles-Android/$current")
            setRequestProperty("Accept", "application/vnd.github+json")
          }
          val code = conn.responseCode
          if (code !in 200..299) {
            out.put("ok", false)
            out.put("error", "GitHub returned HTTP $code")
          } else {
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name", "").trim()
            val latest = tag.removePrefix("v").removePrefix("V")
            val assets = json.optJSONArray("assets") ?: JSONArray()
            var apkUrl = ""
            var apkSize = 0L
            for (i in 0 until assets.length()) {
              val a = assets.getJSONObject(i)
              val name = a.optString("name", "")
              if (name.endsWith(".apk", ignoreCase = true)) {
                apkUrl = a.optString("browser_download_url", "")
                apkSize = a.optLong("size", 0L)
                break
              }
            }
            out.put("ok", true)
            out.put("latestTag", tag)
            out.put("latestVersion", latest)
            out.put("apkUrl", apkUrl)
            out.put("apkSize", apkSize)
            out.put("releaseUrl", json.optString("html_url", "https://github.com/veDi2523/RustFiles-Android-/releases"))
            out.put("notes", json.optString("body", "").take(300))
            out.put("hasUpdate", compareSemver(latest, current) > 0)
          }
          conn.disconnect()
        } catch (e: Exception) {
          out.put("ok", false)
          out.put("error", e.message ?: "Network error")
        }
        val payload = out.toString()
        runOnUiThread {
          wv.evaluateJavascript("window.__zomoUpdateCb && window.__zomoUpdateCb($payload)", null)
        }
      }
    }

    @JavascriptInterface
    fun downloadAndInstallUpdate(apkUrl: String) {
      val wv = webViewRef ?: return
      if (apkUrl.isBlank()) return
      ioPool.execute {
        try {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            suppressAutoLockOnce = true
            runOnUiThread {
              Toast.makeText(this@MainActivity, "Allow installing updates for Rustfiles", Toast.LENGTH_LONG).show()
              val settingsIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
              }
              startActivity(settingsIntent)
              wv.evaluateJavascript("window.__zomoUpdateDlCb && window.__zomoUpdateDlCb('PERMISSION')", null)
            }
            return@execute
          }
          val outFile = File(cacheDir, "rustfiles-update.apk")
          if (outFile.exists()) outFile.delete()
          var currentUrl = apkUrl
          var conn: HttpURLConnection
          var redirects = 0
          while (true) {
            conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
              instanceFollowRedirects = true
              connectTimeout = 15000
              readTimeout = 30000
              setRequestProperty("User-Agent", "Rustfiles-Android")
            }
            val status = conn.responseCode
            if (status in 300..399 && redirects < 5) {
              val loc = conn.getHeaderField("Location") ?: break
              currentUrl = loc
              conn.disconnect()
              redirects++
              continue
            }
            break
          }
          conn.inputStream.use { ins ->
            FileOutputStream(outFile).use { outs ->
              val buf = ByteArray(16384)
              var n: Int
              while (ins.read(buf).also { n = it } != -1) outs.write(buf, 0, n)
            }
          }
          conn.disconnect()
          val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", outFile)
          val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
          }
          suppressAutoLockOnce = true
          runOnUiThread {
            wv.evaluateJavascript("window.__zomoUpdateDlCb && window.__zomoUpdateDlCb('OK')", null)
            startActivity(installIntent)
          }
        } catch (e: Exception) {
          val safe = (e.message ?: "Download failed").replace("'", "")
          runOnUiThread {
            wv.evaluateJavascript("window.__zomoUpdateDlCb && window.__zomoUpdateDlCb('ERR:$safe')", null)
          }
        }
      }
    }

    @JavascriptInterface
    fun openExternalUrl(url: String) {
      runOnUiThread {
        try {
          suppressAutoLockOnce = true
          startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        } catch (_: Exception) { }
      }
    }

    private fun compareSemver(a: String, b: String): Int {
      val pa = a.split(".").map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
      val pb = b.split(".").map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
      val max = maxOf(pa.size, pb.size)
      for (i in 0 until max) {
        val va = pa.getOrElse(i) { 0 }
        val vb = pb.getOrElse(i) { 0 }
        if (va != vb) return va.compareTo(vb)
      }
      return 0
    }

    @JavascriptInterface
    fun openAllFilesSettings() {
      runOnUiThread { openAllFilesSettingsInternal() }
    }

    @JavascriptInterface
    fun hasAllFilesAccess(): Boolean {
      return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
      } else {
        true
      }
    }
  }
}
