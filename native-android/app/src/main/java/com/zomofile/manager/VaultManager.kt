package com.zomofile.manager

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class VaultItem(
    val id: String,
    val name: String,
    val originalPath: String,
    val ext: String,
    val size: Long,
    val addedAt: Long
)

data class VaultStatus(
    val setup: Boolean,
    val unlocked: Boolean,
    val maskedEmail: String,
    val count: Int,
    val bioAvailable: Boolean,
    val bioEnabled: Boolean
)

class VaultManager(private val context: Context) {
    private val bioAlias = "rustfiles_vault_bio_key"
    private val random = SecureRandom()

    @Volatile var unlockedDek: ByteArray? = null
        private set
    @Volatile var suppressAutoLockOnce: Boolean = false

    private fun vaultDir(): File = File(context.filesDir, "private_vault").apply {
        if (!exists()) {
            mkdirs()
            try { File(this, ".nomedia").createNewFile() } catch (_: Exception) { }
        }
    }

    private fun previewDir(): File = File(context.cacheDir, "vault_preview").apply { if (!exists()) mkdirs() }
    private fun metaFile(): File = File(vaultDir(), "vault.meta")
    private fun indexFile(): File = File(vaultDir(), "index.enc")

    fun clearPreviews() {
        try { File(context.cacheDir, "vault_preview").listFiles()?.forEach { it.delete() } } catch (_: Exception) { }
    }

    fun lock() {
        unlockedDek = null
        clearPreviews()
    }

    private fun deriveKek(secret: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(secret.toCharArray(), salt, 100_000, 128)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun gcmEncrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val ct = c.doFinal(plain)
        return ByteArray(iv.size + ct.size).also {
            System.arraycopy(iv, 0, it, 0, iv.size)
            System.arraycopy(ct, 0, it, iv.size, ct.size)
        }
    }

    private fun gcmDecrypt(key: ByteArray, blob: ByteArray): ByteArray {
        val iv = blob.copyOfRange(0, 12)
        val ct = blob.copyOfRange(12, blob.size)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return c.doFinal(ct)
    }

    private fun encryptFile(key: ByteArray, src: File, dst: File) {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        FileOutputStream(dst).use { out ->
            out.write(iv)
            CipherOutputStream(BufferedOutputStream(out, 16384), c).use { cos ->
                BufferedInputStream(FileInputStream(src), 16384).use { bis ->
                    val buf = ByteArray(16384)
                    var n: Int
                    while (bis.read(buf).also { n = it } != -1) cos.write(buf, 0, n)
                }
            }
        }
    }

    private fun decryptFile(key: ByteArray, src: File, dst: File) {
        FileInputStream(src).use { raw ->
            val iv = ByteArray(12)
            var read = 0
            while (read < 12) {
                val r = raw.read(iv, read, 12 - read)
                if (r <= 0) throw IllegalArgumentException("Corrupt vault file")
                read += r
            }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            CipherInputStream(BufferedInputStream(raw, 16384), c).use { cis ->
                BufferedOutputStream(FileOutputStream(dst), 16384).use { bos ->
                    val buf = ByteArray(16384)
                    var n: Int
                    while (cis.read(buf).also { n = it } != -1) bos.write(buf, 0, n)
                }
            }
        }
    }

    private fun getOrCreateBioKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(bioAlias, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(bioAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    private fun bioEncrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, getOrCreateBioKey())
        val iv = c.iv
        val ct = c.doFinal(plain)
        return ByteArray(1 + iv.size + ct.size).also {
            it[0] = iv.size.toByte()
            System.arraycopy(iv, 0, it, 1, iv.size)
            System.arraycopy(ct, 0, it, 1 + iv.size, ct.size)
        }
    }

    private fun bioDecrypt(blob: ByteArray): ByteArray {
        val len = blob[0].toInt() and 0xff
        val iv = blob.copyOfRange(1, 1 + len)
        val ct = blob.copyOfRange(1 + len, blob.size)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, getOrCreateBioKey(), GCMParameterSpec(128, iv))
        return c.doFinal(ct)
    }

    private fun genCode(): String {
        val chars = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return buildString {
            repeat(16) { i ->
                if (i > 0 && i % 4 == 0) append('-')
                append(chars[random.nextInt(chars.length)])
            }
        }
    }

    private fun mask(email: String): String {
        val at = email.indexOf('@')
        if (at <= 1) return email
        return "${email.substring(0, 2.coerceAtMost(at))}***${email.substring(at)}"
    }

    fun status(): VaultStatus {
        val mf = metaFile()
        val bm = BiometricManager.from(context)
        val bioOnly = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        val bioAvail = bm.canAuthenticate(bioOnly) == BiometricManager.BIOMETRIC_SUCCESS ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                bm.canAuthenticate(BiometricManager.Authenticators.DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS)
        if (!mf.exists()) return VaultStatus(false, false, "", 0, bioAvail, false)
        return try {
            val m = JSONObject(mf.readText())
            VaultStatus(
                setup = true,
                unlocked = unlockedDek != null,
                maskedEmail = mask(m.optString("email", "")),
                count = unlockedDek?.let { loadIndex(it).length() } ?: -1,
                bioAvailable = bioAvail,
                bioEnabled = m.optString("bioWrappedDek", "").isNotBlank()
            )
        } catch (_: Exception) {
            VaultStatus(true, unlockedDek != null, "", -1, bioAvail, false)
        }
    }

    fun setup(password: String, email: String): Result<String> = runCatching {
        val pw = password.trim()
        val em = email.trim()
        require(pw.length >= 4) { "Password must be at least 4 characters" }
        require(em.contains("@") && em.contains(".")) { "Enter a valid recovery email" }
        val dek = ByteArray(16).also { random.nextBytes(it) }
        val pwSalt = ByteArray(16).also { random.nextBytes(it) }
        val code = genCode()
        val recSalt = ByteArray(16).also { random.nextBytes(it) }
        val meta = JSONObject().apply {
            put("algo", "AES-128-GCM")
            put("email", em)
            put("pwSalt", Base64.encodeToString(pwSalt, Base64.NO_WRAP))
            put("pwWrappedDek", Base64.encodeToString(gcmEncrypt(deriveKek(pw, pwSalt), dek), Base64.NO_WRAP))
            put("recSalt", Base64.encodeToString(recSalt, Base64.NO_WRAP))
            put("recWrappedDek", Base64.encodeToString(gcmEncrypt(deriveKek(code, recSalt), dek), Base64.NO_WRAP))
        }
        metaFile().writeText(meta.toString())
        saveIndex(dek, JSONArray())
        unlockedDek = dek
        code
    }

    fun unlock(password: String): Boolean = try {
        val m = JSONObject(metaFile().readText())
        val salt = Base64.decode(m.getString("pwSalt"), Base64.NO_WRAP)
        val wrapped = Base64.decode(m.getString("pwWrappedDek"), Base64.NO_WRAP)
        unlockedDek = gcmDecrypt(deriveKek(password.trim(), salt), wrapped)
        true
    } catch (_: Exception) { false }

    fun setBiometric(enable: Boolean): Result<Unit> = runCatching {
        val mf = metaFile()
        require(mf.exists()) { "Set up Private Vault first" }
        val m = JSONObject(mf.readText())
        if (enable) {
            val dek = unlockedDek ?: error("Unlock Vault first")
            m.put("bioWrappedDek", Base64.encodeToString(bioEncrypt(dek), Base64.NO_WRAP))
        } else {
            m.remove("bioWrappedDek")
        }
        mf.writeText(m.toString())
    }

    fun promptBiometric(activity: FragmentActivity, onSuccess: () -> Unit, onFallback: (String?) -> Unit) {
        val mf = metaFile()
        val wrapped = if (mf.exists()) runCatching { JSONObject(mf.readText()).optString("bioWrappedDek", "") }.getOrDefault("") else ""
        if (wrapped.isBlank()) { onFallback("Enable biometric inside Settings first"); return }
        val bm = BiometricManager.from(activity)
        val bioOnly = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.BIOMETRIC_WEAK
        val canBio = bm.canAuthenticate(bioOnly) == BiometricManager.BIOMETRIC_SUCCESS
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    try {
                        unlockedDek = bioDecrypt(Base64.decode(wrapped, Base64.NO_WRAP))
                        onSuccess()
                    } catch (_: Exception) {
                        onFallback("Biometric key expired, use password")
                    }
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    val msg = errString.toString()
                    onFallback(if (msg.contains("cancel", true) || msg.contains("password", true)) null else msg)
                }
            })
        val b = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Private Vault")
            .setSubtitle(if (canBio) "Touch fingerprint sensor or use face unlock" else "Confirm device screen lock")
        if (canBio) {
            b.setAllowedAuthenticators(bioOnly).setNegativeButtonText("Use Password").setConfirmationRequired(false)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            b.setAllowedAuthenticators(BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION") b.setDeviceCredentialAllowed(true)
        }
        suppressAutoLockOnce = true
        prompt.authenticate(b.build())
    }

    fun resetPassword(recoveryCode: String, newPassword: String): Result<String> = runCatching {
        require(newPassword.trim().length >= 4) { "Password must be at least 4 characters" }
        val m = JSONObject(metaFile().readText())
        val recSalt = Base64.decode(m.getString("recSalt"), Base64.NO_WRAP)
        val recWrapped = Base64.decode(m.getString("recWrappedDek"), Base64.NO_WRAP)
        val dek = gcmDecrypt(deriveKek(recoveryCode.trim().uppercase(), recSalt), recWrapped)
        val newPwSalt = ByteArray(16).also { random.nextBytes(it) }
        val newCode = genCode()
        val newRecSalt = ByteArray(16).also { random.nextBytes(it) }
        m.put("pwSalt", Base64.encodeToString(newPwSalt, Base64.NO_WRAP))
        m.put("pwWrappedDek", Base64.encodeToString(gcmEncrypt(deriveKek(newPassword.trim(), newPwSalt), dek), Base64.NO_WRAP))
        m.put("recSalt", Base64.encodeToString(newRecSalt, Base64.NO_WRAP))
        m.put("recWrappedDek", Base64.encodeToString(gcmEncrypt(deriveKek(newCode, newRecSalt), dek), Base64.NO_WRAP))
        metaFile().writeText(m.toString())
        unlockedDek = dek
        newCode
    }

    fun openRecoveryEmail(code: String) {
        val email = runCatching { JSONObject(metaFile().readText()).optString("email", "") }.getOrDefault("")
        if (email.isBlank()) return
        val body = if (code.isNotBlank())
            "Your Rustfiles Private Vault Recovery Code:\n\n$code\n\nKeep this email safe to reset your password anytime."
        else
            "Rustfiles Private Vault password reset requested for $email.\nFind your saved Recovery Code email and enter it in Rustfiles."
        suppressAutoLockOnce = true
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(email)}")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(email))
            putExtra(Intent.EXTRA_SUBJECT, "Rustfiles Vault Recovery Code")
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Send recovery email")) }
    }

    private fun loadIndex(dek: ByteArray): JSONArray = try {
        if (!indexFile().exists()) JSONArray() else JSONArray(String(gcmDecrypt(dek, indexFile().readBytes()), Charsets.UTF_8))
    } catch (_: Exception) { JSONArray() }

    private fun saveIndex(dek: ByteArray, arr: JSONArray) {
        val enc = gcmEncrypt(dek, arr.toString().toByteArray(Charsets.UTF_8))
        val target = indexFile()
        val tmp = File(vaultDir(), "index.enc.tmp")
        FileOutputStream(tmp).use {
            it.write(enc)
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.writeBytes(enc)
            tmp.delete()
        }
    }

    fun listItems(): List<VaultItem> {
        val dek = unlockedDek ?: return emptyList()
        val arr = loadIndex(dek)
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            VaultItem(o.optString("id"), o.optString("name"), o.optString("originalPath"), o.optString("ext"), o.optLong("size"), o.optLong("addedAt"))
        }
    }

    fun hideFiles(paths: List<String>): Result<Int> = runCatching {
        val dek = unlockedDek ?: error("Vault locked")
        val arr = loadIndex(dek)
        var count = 0
        for (p in paths) {
            val src = File(p)
            if (!src.exists() || src.isDirectory) continue
            val id = "${System.currentTimeMillis()}_${random.nextInt(9999)}"
            encryptFile(dek, src, File(vaultDir(), "$id.vlt"))
            arr.put(JSONObject().apply {
                put("id", id); put("name", src.name); put("originalPath", p)
                put("ext", src.extension.lowercase()); put("size", src.length())
                put("addedAt", System.currentTimeMillis() / 1000L)
            })
            src.delete()
            runCatching { MediaScannerConnection.scanFile(context, arrayOf(p), null, null) }
            count++
        }
        saveIndex(dek, arr)
        count
    }

    fun restore(id: String): Result<String> = runCatching {
        val dek = unlockedDek ?: error("Vault locked")
        val arr = loadIndex(dek)
        var found: JSONObject? = null
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("id") == id && found == null) found = o else kept.put(o)
        }
        val item = found ?: error("Item not found")
        val enc = File(vaultDir(), "$id.vlt")
        var dst = File(item.getString("originalPath"))
        dst.parentFile?.mkdirs()
        if (dst.exists()) {
            val ext = if (dst.extension.isEmpty()) "" else ".${dst.extension}"
            dst = File(dst.parentFile, "${dst.nameWithoutExtension}_restored_${System.currentTimeMillis() % 10000}$ext")
        }
        decryptFile(dek, enc, dst)
        enc.delete()
        saveIndex(dek, kept)
        runCatching { MediaScannerConnection.scanFile(context, arrayOf(dst.absolutePath), null, null) }
        dst.name
    }

    fun delete(id: String) {
        val dek = unlockedDek ?: return
        val arr = loadIndex(dek)
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("id") != id) kept.put(o)
        }
        File(vaultDir(), "$id.vlt").delete()
        saveIndex(dek, kept)
    }

    fun preparePreview(item: VaultItem): File? = try {
        val dek = unlockedDek ?: return null
        clearPreviews()
        val ext = if (item.ext.isNotEmpty()) ".${item.ext}" else ""
        val out = File(previewDir(), "${item.id}$ext")
        decryptFile(dek, File(vaultDir(), "${item.id}.vlt"), out)
        out
    } catch (_: Exception) { null }

    fun decodeThumb(item: VaultItem): Bitmap? {
        return try {
            val dek = unlockedDek ?: return null
            val enc = File(vaultDir(), "${item.id}.vlt")
            if (!enc.exists() || enc.length() > 16L * 1024L * 1024L) return null
            val tmp = File(context.cacheDir, "vth_${item.id}.tmp")
            try {
                decryptFile(dek, enc, tmp)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(tmp.absolutePath, bounds)
                val opts = BitmapFactory.Options().apply { inSampleSize = (maxOf(bounds.outWidth, bounds.outHeight) / 180).coerceAtLeast(1) }
                BitmapFactory.decodeFile(tmp.absolutePath, opts)
            } finally { tmp.delete() }
        } catch (_: Exception) { null }
    }
}
