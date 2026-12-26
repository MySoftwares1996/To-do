package com.mysoftwares.todo

import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password protection for backup files: AES-256-GCM with a key from PBKDF2 (SHA-256, 600,000 rounds; older files with 120,000 still open).
 * A wrong password is detected (the authentication tag does not match); the password is never stored.
 */
object BackupCrypto {
    /** New files use this; the number is written into the file, so older backups (120,000) still open. */
    private const val ROUNDS = 600_000
    private const val OLD_ROUNDS = 120_000

    private fun key(password: String, salt: ByteArray, rounds: Int): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(password.toCharArray(), salt, rounds, 256)).encoded, "AES")
    }

    fun isEncrypted(text: String): Boolean =
        runCatching { JSONObject(text).let { it.optInt("enc", 0) == 1 && it.has("data") } }.getOrDefault(false)

    fun encrypt(plain: String, password: String): String {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(password, salt, ROUNDS), GCMParameterSpec(128, iv))
        val enc = Base64.getEncoder()
        return JSONObject()
            .put("app", "OfficeToDo").put("enc", 1).put("rounds", ROUNDS)
            .put("salt", enc.encodeToString(salt)).put("iv", enc.encodeToString(iv))
            .put("data", enc.encodeToString(c.doFinal(plain.toByteArray(Charsets.UTF_8))))
            .toString()
    }

    /** The original text, or null if the password is wrong or the file is damaged. */
    fun decrypt(text: String, password: String): String? = try {
        val o = JSONObject(text)
        val dec = Base64.getDecoder()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(password, dec.decode(o.getString("salt")), o.optInt("rounds", OLD_ROUNDS).coerceIn(1, 5_000_000)), GCMParameterSpec(128, dec.decode(o.getString("iv"))))
        String(c.doFinal(dec.decode(o.getString("data"))), Charsets.UTF_8)
    } catch (_: Exception) { null }
}
