package org.tunaos.mail.backend.session

import java.io.File
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The encrypted-file primitives of [EncryptedFileSessionStore], kept apart to keep the store focused. */
internal class SessionSealer(
    private val directory: File,
    private val key: () -> SecretKey,
) {
    fun seal(accountUuid: String, session: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(accountUuid.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        check(iv.size == IV_LENGTH) { "unexpected IV length" }
        return iv + cipher.doFinal(session.toByteArray(Charsets.UTF_8))
    }

    fun open(accountUuid: String, sealed: ByteArray): String? {
        if (sealed.size <= IV_LENGTH) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed, 0, IV_LENGTH))
        cipher.updateAAD(accountUuid.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(sealed, IV_LENGTH, sealed.size - IV_LENGTH).toString(Charsets.UTF_8)
    }

    fun replaceFile(file: File, content: ByteArray) {
        val temporary = File(directory, "${file.name}.tmp")
        temporary.writeBytes(content)
        // A rename within one directory replaces the old file in one step, and needs no API above the app's minimum.
        if (!temporary.renameTo(file)) {
            temporary.delete()
            throw IOException("could not replace the session file")
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val TAG_BITS = 128
    }
}
