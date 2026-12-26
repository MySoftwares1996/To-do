package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupCryptoTest {
    @Test fun roundTripAndWrongPassword() {
        val plain = """{"app":"OfficeToDo","tasks":[{"title":"HDFC a/c 5010 – pay ₹1,20,000"}]}"""
        val enc = BackupCrypto.encrypt(plain, "s3cret")
        assertTrue(BackupCrypto.isEncrypted(enc))
        assertFalse(enc.contains("HDFC"))               // the content is not readable in the file
        assertEquals(plain, BackupCrypto.decrypt(enc, "s3cret"))
        assertNull(BackupCrypto.decrypt(enc, "wrong"))  // wrong password is detected
    }

    @Test fun newFilesRecordTheirRoundsAndOldFilesStillOpen() {
        val enc = BackupCrypto.encrypt("hello", "pw")
        assertEquals(600_000, org.json.JSONObject(enc).getInt("rounds"))
        // A file made by an older version has no "rounds" field (120,000 rounds).
        val f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val salt = ByteArray(16) { it.toByte() }; val iv = ByteArray(12) { it.toByte() }
        val key = javax.crypto.spec.SecretKeySpec(f.generateSecret(javax.crypto.spec.PBEKeySpec("pw".toCharArray(), salt, 120_000, 256)).encoded, "AES")
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, key, javax.crypto.spec.GCMParameterSpec(128, iv))
        val b = java.util.Base64.getEncoder()
        val old = org.json.JSONObject().put("app", "OfficeToDo").put("enc", 1).put("salt", b.encodeToString(salt))
            .put("iv", b.encodeToString(iv)).put("data", b.encodeToString(c.doFinal("old backup".toByteArray()))).toString()
        assertEquals("old backup", BackupCrypto.decrypt(old, "pw"))
    }

    @Test fun plainBackupIsNotEncrypted() {
        assertFalse(BackupCrypto.isEncrypted("""{"app":"OfficeToDo","tasks":[]}"""))
        assertFalse(BackupCrypto.isEncrypted("not json"))
    }
}
