package com.kiftd.app.data

import android.content.Context
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class SessionStore(context: Context) {
    private val sp = context.getSharedPreferences("kiftd_session", Context.MODE_PRIVATE)

    var serverUrl: String
        get() = sp.getString("server_url", "") ?: ""
        set(value) = sp.edit().putString("server_url", value.trim().trimEnd('/')).apply()

    var username: String
        get() = sp.getString("username", "") ?: ""
        set(value) = sp.edit().putString("username", value).apply()

    var cookie: String
        get() = sp.getString("cookie", "") ?: ""
        set(value) = sp.edit().putString("cookie", value).apply()

    var rememberPassword: Boolean
        get() = sp.getBoolean("remember_password", false)
        set(value) = sp.edit().putBoolean("remember_password", value).apply()

    private var encPassword: String
        get() = sp.getString("enc_password", "") ?: ""
        set(value) = sp.edit().putString("enc_password", value).apply()

    val hasSession: Boolean
        get() = serverUrl.isNotEmpty() && cookie.isNotEmpty()

    fun clearCookie() {
        sp.edit().remove("cookie").apply()
    }

    fun saveCredentials(username: String, passwordPlain: String) {
        this.username = username
        encPassword = PasswordCipher.encrypt(passwordPlain)
        rememberPassword = true
    }

    fun loadPassword(): String? {
        if (!rememberPassword) return null
        val stored = encPassword
        if (stored.isEmpty()) return null
        return runCatching { PasswordCipher.decrypt(stored) }.getOrNull()
    }

    fun clearCredentials() {
        rememberPassword = false
        encPassword = ""
    }

    companion object {
        fun sha256Hex(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun normalizeServer(input: String): String {
            val t = input.trim().trimEnd('/')
            if (t.isEmpty()) return ""
            return if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
        }
    }
}

// Light local obfuscation for the remembered password. A fixed app-level key is
// acceptable here: personal-use app, threat model is only casual file inspection,
// and the alternative (Android Keystore) adds complexity without much benefit.
object PasswordCipher {
    private const val IV_LEN = 12

    private val key: SecretKey by lazy {
        val material = MessageDigest.getInstance("SHA-256")
            .digest("kiftd-remember-password-v1".toByteArray(Charsets.UTF_8))
        SecretKeySpec(material, "AES")
    }

    fun encrypt(plain: String): String {
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key.key, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ciphertext, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String {
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        require(data.size > IV_LEN) { "ciphertext too short" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key.key, GCMParameterSpec(128, data, 0, IV_LEN))
        return String(cipher.doFinal(data, IV_LEN, data.size - IV_LEN), Charsets.UTF_8)
    }
}

