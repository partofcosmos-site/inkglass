package com.dualplane.inkglass.ai

import android.os.Build
import android.util.Base64
import com.dualplane.inkglass.BuildConfig

/**
 * Hardware-locked personal key-chain & OmniRoute gateway vault for personal-only device builds.
 * Public builds ship with empty BuildConfig fields (IS_PERSONAL_BUILD = false).
 * Keys/tokens are never logged, never shown in UI, and only unlock on the owner's authorized devices.
 */
object PersonalKeyVault {

    private val XOR_MASK = "InkGlassPersonalDeviceLock2026!".toByteArray(Charsets.UTF_8)

    fun isDeviceAuthorized(): Boolean {
        if (!BuildConfig.IS_PERSONAL_BUILD) return false
        val allowed = BuildConfig.ALLOWED_MODELS
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (allowed.isEmpty()) return false
        val model = (Build.MODEL ?: "").trim()
        return allowed.any { model.equals(it, ignoreCase = true) || model.startsWith(it, ignoreCase = true) }
    }

    private fun decodeXor(obf: String): String {
        val clean = obf.trim()
        if (clean.isEmpty()) return ""
        return runCatching {
            val raw = Base64.decode(clean, Base64.DEFAULT)
            val decoded = ByteArray(raw.size) { i ->
                (raw[i].toInt() xor XOR_MASK[i % XOR_MASK.size].toInt()).toByte()
            }
            String(decoded, Charsets.UTF_8).trim()
        }.getOrDefault("")
    }

    private val cachedKeys: List<String> by lazy {
        if (!isDeviceAuthorized()) return@lazy emptyList()
        decodeXor(BuildConfig.PERSONAL_KEYS_OBF)
            .lines()
            .map { it.trim() }
            .filter { it.length >= 20 }
    }

    private val cachedGatewayToken: String by lazy {
        if (!isDeviceAuthorized()) return@lazy ""
        decodeXor(BuildConfig.PERSONAL_GATEWAY_TOKEN_OBF)
    }

    fun getKeys(): List<String> = cachedKeys

    fun activeKeyCount(): Int = cachedKeys.size

    fun getPersonalWorkerUrl(): String =
        if (isDeviceAuthorized()) BuildConfig.PERSONAL_WORKER_URL.trim() else ""

    fun getPersonalGatewayUrl(): String =
        if (isDeviceAuthorized()) BuildConfig.PERSONAL_GATEWAY_URL.trim() else ""

    fun getPersonalGatewayToken(): String = cachedGatewayToken

    fun hasGatewayConfigured(): Boolean =
        getPersonalGatewayUrl().isNotBlank() && getPersonalGatewayToken().isNotBlank()

    fun getPersonalBeamRelays(): List<String> {
        if (!isDeviceAuthorized()) return emptyList()
        return BuildConfig.PERSONAL_BEAM_RELAYS
            .split(",")
            .map { it.trim().trimEnd('/') }
            .filter { it.isNotEmpty() }
    }
}
