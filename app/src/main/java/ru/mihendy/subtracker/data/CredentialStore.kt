package ru.mihendy.subtracker.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface CredentialStore {
    fun read(): SyncCredentials?
    fun write(credentials: SyncCredentials?)
}

/** Вызывается на IO. Файл вне резервных копий, ключ не покидает Android Keystore. */
class EncryptedCredentialStore(directory: File) : CredentialStore {
    private val file = AtomicFile(File(directory, "sync-token"))
    private val alias = "subtracker-sync"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        generator.init(KeyGenParameterSpec.Builder(alias, purposes)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return generator.generateKey()
    }

    override fun read(): SyncCredentials? = protectedIo {
        val bytes = try {
            file.readFully()
        } catch (e: java.io.FileNotFoundException) {
            return@protectedIo null
        }
        if (bytes.size < 28) throw IOException("Повреждён файл авторизации")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        val value = cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        // В старых файлах есть только схема и токен. Пробелов в токене быть не может.
        val parts = value.split(' ', limit = 3)
        if (parts.size < 2) throw IOException("Повреждён файл авторизации")
        SyncCredentials(parts[0], parts[1], parts.getOrNull(2))
    }

    override fun write(credentials: SyncCredentials?) = protectedIo {
        if (credentials == null) {
            file.delete()
            if (file.baseFile.exists()) throw IOException("Не удалось отключить синхронизацию")
            return@protectedIo
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val value = listOfNotNull(credentials.scheme, credentials.token, credentials.login).joinToString(" ")
        val bytes = cipher.doFinal(value.encodeToByteArray())
        val stream = file.startWrite()
        try {
            stream.write(cipher.iv)
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: IOException) {
            file.failWrite(stream)
            throw e
        }
    }

    private inline fun <T> protectedIo(block: () -> T): T = try {
        block()
    } catch (e: GeneralSecurityException) {
        throw IOException("Ошибка защищённого хранилища", e)
    }
}
