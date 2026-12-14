package app.protect.spike

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Minimal signed blocklist update (Phase 2 hardening).
 *
 * Security model:
 * - HTTPS fetch of a small JSON manifest.
 * - Manifest is signed (Ed25519) over the canonical string: version + "\n" + sha256 + "\n" + url.
 * - Public key is pinned in the app (Base64 X.509 SubjectPublicKeyInfo).
 * - Downloaded blocklist is verified by SHA-256 before atomic swap.
 * - No auto-apply without user action; no telemetry.
 *
 * This is intentionally small/dependency-free for the prototype.
 */
object BlocklistUpdater {
    private const val TAG = "BlocklistUpdater"
    private const val PREFS = "protect_blocklist"
    private const val KEY_VERSION = "version"
    private const val KEY_ETAG = "etag"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_LAST_ERROR = "last_error"
    private const val KEY_SOURCE = "source"

    // Pinned public key (X.509 SPKI, Base64). Replace with real release key.
    // Default uses Ed25519 when available; falls back to SHA256withECDSA for the same key type.
    // Placeholder key is valid-format; updates will verify only when manifest is signed by matching private key.
    private const val PINNED_PUBLIC_KEY_B64 = "MCowBQYDK2VwAyEACnbccv1lkhNXDg9IKbY3NTIwu1/QKx8nzAVlf8LZ0xs="

    data class Manifest(val version: Long, val sha256: String, val url: String, val signatureB64: String)

    data class Status(val version: String, val source: String, val lastCheck: Long, val lastError: String?)

    fun status(context: Context): Status {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Status(
            version = p.getString(KEY_VERSION, "bundled") ?: "bundled",
            source = p.getString(KEY_SOURCE, "bundled asset") ?: "bundled asset",
            lastCheck = p.getLong(KEY_LAST_CHECK, 0L),
            lastError = p.getString(KEY_LAST_ERROR, null),
        )
    }

    fun localBlocklistFile(context: Context): File = File(context.filesDir, "blocklist.txt")
    fun localAllowlistFile(context: Context): File = File(context.filesDir, "allowlist.txt")

    fun checkAndApply(context: Context, manifestUrl: String): Result<String> = runCatching {
        val manifest = fetchManifest(manifestUrl)
        verifyManifest(manifest)
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val current = p.getString(KEY_VERSION, "bundled") ?: "bundled"
        if (current == manifest.version.toString()) {
            p.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).putString(KEY_LAST_ERROR, null).apply()
            return@runCatching "Blocklist is up to date (v${manifest.version})"
        }
        val bytes = download(manifest.url)
        val actual = sha256Hex(bytes)
        require(actual == manifest.sha256.lowercase()) { "SHA-256 mismatch" }
        validateBlocklist(bytes)
        val target = localBlocklistFile(context)
        val backup = File(context.filesDir, "blocklist.prev.txt")
        if (target.exists()) target.copyTo(backup, overwrite = true)
        atomicWrite(target, bytes)
        p.edit()
            .putString(KEY_VERSION, manifest.version.toString())
            .putString(KEY_SOURCE, manifest.url)
            .putLong(KEY_LAST_CHECK, System.currentTimeMillis())
            .putString(KEY_LAST_ERROR, null)
            .apply()
        "Updated blocklist to v${manifest.version} (${bytes.size} bytes). Restart protection to load it."
    }.onFailure {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).putString(KEY_LAST_ERROR, it.message).apply()
        Log.w(TAG, "Update failed", it)
    }

    private fun fetchManifest(url: String): Manifest {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            require(code == 200) { "Manifest HTTP $code" }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val o = JSONObject(body)
            return Manifest(
                version = o.getLong("version"),
                sha256 = o.getString("sha256").lowercase().trim(),
                url = o.getString("url").trim(),
                signatureB64 = o.getString("signature").trim(),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun verifyManifest(m: Manifest) {
        require(m.url.startsWith("https://")) { "Update URL must be HTTPS" }
        val msg = "${m.version}\n${m.sha256}\n${m.url}".toByteArray(Charsets.UTF_8)
        val pubBytes = Base64.decode(PINNED_PUBLIC_KEY_B64, Base64.DEFAULT)
        val keySpec = X509EncodedKeySpec(pubBytes)
        val key = try {
            KeyFactory.getInstance("Ed25519").generatePublic(keySpec)
        } catch (_: Exception) {
            try {
                KeyFactory.getInstance("EC").generatePublic(keySpec)
            } catch (_: Exception) {
                KeyFactory.getInstance("RSA").generatePublic(keySpec)
            }
        }
        val candidates = when (key.algorithm.uppercase()) {
            "ED25519", "EDDSA", "1.3.101.112" -> listOf("Ed25519")
            "EC" -> listOf("SHA256withECDSA")
            "RSA" -> listOf("SHA256withRSA")
            else -> listOf("SHA256with${key.algorithm}")
        }
        val sigBytes = Base64.decode(m.signatureB64, Base64.DEFAULT)
        var verified = false
        var lastErr: Exception? = null
        for (alg in candidates) {
            try {
                val sig = Signature.getInstance(alg)
                sig.initVerify(key)
                sig.update(msg)
                if (sig.verify(sigBytes)) {
                    verified = true; break
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        if (!verified) {
            if (lastErr != null) throw IllegalArgumentException("Signature verification unavailable/failed: ${lastErr.message}")
            throw IllegalArgumentException("Invalid manifest signature")
        }
    }

    private fun download(url: String): ByteArray {
        require(url.startsWith("https://")) { "Blocklist URL must be HTTPS" }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("Accept", "text/plain")
        }
        try {
            val code = conn.responseCode
            require(code == 200) { "Blocklist HTTP $code" }
            val bytes = conn.inputStream.use { it.readBytes() }
            require(bytes.size in 32..2_000_000) { "Unexpected blocklist size" }
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    private fun validateBlocklist(bytes: ByteArray) {
        val text = bytes.toString(Charsets.UTF_8)
        var count = 0
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            require(line.length <= 253) { "Invalid domain length" }
            require(line.all { it.isLetterOrDigit() || it == '-' || it == '.' || it == '_' }) { "Invalid domain: $line" }
            require('.' in line) { "Invalid domain: $line" }
            count++
        }
        require(count >= 10) { "Blocklist too small ($count)" }
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
