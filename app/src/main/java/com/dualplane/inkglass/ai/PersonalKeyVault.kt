package com.dualplane.inkglass.ai

import android.os.Build
import android.util.Base64
import com.dualplane.inkglass.BuildConfig

/**
 * Hardware-locked personal key-chain vault for personal-only device builds.
 * Public builds ship with empty BuildConfig fields (IS_PERSONAL_BUILD = false).
 * Keys are never logged, never shown in UI, and only unlock on the owner's authorized devices.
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

    private val cachedKeys: List<String> by lazy {
        if (!isDeviceAuthorized()) return@lazy emptyList()
        val obf = BuildConfig.PERSONAL_KEYS_OBF.trim()
        if (obf.isEmpty()) return@lazy emptyList()
        runCatching {
            val raw = Base64.decode(obf, Base64.DEFAULT)
            val decoded = ByteArray(raw.size) { i ->
                (raw[i].toInt() xor XOR_MASK[i % XOR_MASK.size].toInt()).toByte()
            }
            String(decoded, Charsets.UTF_8)
                .lines()
                .map { it.trim() }
                .filter { it.length >= 20 }
        }.getOrDefault(emptyList())
    }

    fun getKeys(): List<String> = cachedKeys

    fun activeKeyCount(): Int = cachedKeys.size

    fun getPersonalWorkerUrl(): String =
        if (isDeviceAuthorized()) BuildConfig.PERSONAL_WORKER_URL.trim() else ""
}
