package com.example.data.remote

import com.example.BuildConfig
import java.util.Base64

/**
 * Decodifica en memoria la clave de Geoapify cifrada en BuildConfig,
 * evitando almacenarla en texto plano en el código o en el APK compilado.
 */
object GeoapifyKeyProvider {
    private val mask = byteArrayOf(0x5A, 0x3C, 0x71, 0x1F, 0x4B, 0x6E, 0x2D, 0x53)

    @Volatile
    private var cachedKey: String? = null

    fun getApiKey(): String {
        cachedKey?.let { return it }
        val encoded = BuildConfig.GEOAPIFY_KEY_ENC
        if (encoded.isBlank()) return ""
        return try {
            val xored = Base64.getDecoder().decode(encoded)
            val plain = ByteArray(xored.size) { i ->
                (xored[i].toInt() xor mask[i % mask.size].toInt()).toByte()
            }
            String(plain, Charsets.UTF_8).also { cachedKey = it }
        } catch (_: Exception) {
            ""
        }
    }
}
