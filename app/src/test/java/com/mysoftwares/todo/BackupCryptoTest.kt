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

    @Test fun plainBackupIsNotEncrypted() {
        assertFalse(BackupCrypto.isEncrypted("""{"app":"OfficeToDo","tasks":[]}"""))
        assertFalse(BackupCrypto.isEncrypted("not json"))
    }
}
