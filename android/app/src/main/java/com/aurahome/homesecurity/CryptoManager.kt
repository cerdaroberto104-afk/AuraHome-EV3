package com.aurahome.homesecurity

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-128-GCM: confidencialidad + integridad + autenticidad del mensaje.
 * Formato MQTT:  Base64( IV[12] | CIFRADO | TAG[16] )
 * El topic se incluye como AAD (dato autenticado): un mensaje copiado a otro topic no valida.
 * Es el mismo formato que usan el ESP32 (mbedtls) y el puente Python (cryptography).
 */
object CryptoManager {
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    private fun clave(): SecretKeySpec {
        val hex = BuildConfig.AES_KEY_HEX
        require(hex.length == 32) { "AES_KEY_HEX debe tener 32 caracteres hexadecimales (local.properties)" }
        val bytes = ByteArray(16) { i -> hex.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        return SecretKeySpec(bytes, "AES")
    }

    fun cifrar(plano: String, topic: String): String {
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, clave(), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(topic.toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal(plano.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    }

    /** Devuelve null si el mensaje fue alterado, usa otra clave o llegó por otro topic. */
    fun descifrar(b64: String, topic: String): String? {
        return try {
            val raw = Base64.decode(b64, Base64.NO_WRAP)
            if (raw.size < IV_LEN + 16) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, clave(), GCMParameterSpec(TAG_BITS, raw.copyOfRange(0, IV_LEN)))
            cipher.updateAAD(topic.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(raw, IV_LEN, raw.size - IV_LEN), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}
