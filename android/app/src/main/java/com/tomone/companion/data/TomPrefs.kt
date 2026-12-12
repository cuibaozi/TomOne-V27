package com.tomone.companion.data

import android.content.Context
import java.security.MessageDigest

data class QrDraft(val payload: String, val label: String, val both: Boolean)

class TomPrefs(context: Context) {
    private val sp = context.getSharedPreferences("tomone_companion_prefs", Context.MODE_PRIVATE)

    val host: String get() = sp.getString("host", null) ?: ""
    val token: String get() = sp.getString("token", null).orEmpty()
    val mac: String get() = sp.getString("mac", null).orEmpty()
    val pairingRequired: Boolean get() = sp.getBoolean("pairing_required", false)

    fun requirePairing() {
        sp.edit().putBoolean("pairing_required", true).apply()
    }

    // Legacy production units may share a pairing code. Isolate their drafts by
    // address until a firmware update reports a stable device MAC.
    private fun keyFor(host: String, token: String, mac: String): String {
        if (token.isBlank()) return ""
        val device = mac.ifBlank { "legacy:$host" }
        return MessageDigest.getInstance("SHA-256").digest("$device/$token".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private val activeKey: String get() = keyFor(host, token, mac)
    private val addressKey: String get() = keyFor(host, token, "")

    init {
        // A legacy slot has no reliable owner. Offer it only as an explicit import
        // to the configuration present before upgrade. Never prefill it silently.
        if (!sp.contains("legacy_qr_owner")) {
            sp.edit().putString("legacy_qr_owner", activeKey).apply()
        }
    }

    fun saveConnection(host: String, token: String, mac: String) {
        // DHCP may have reassigned this IP to another cat with the same pairing
        // code. An address-keyed draft must never replace a MAC-keyed one.
        sp.edit().putString("host", host).putString("token", token).putString("mac", mac)
            .remove("pairing_required").apply()
    }

    var lastVideoUrl: String
        get() = sp.getString("last_video_url", "") ?: ""
        set(value) = sp.edit().putString("last_video_url", value.trim()).apply()

    var lastLeftText: String
        get() = sp.getString("last_left_text", "你好") ?: "你好"
        set(value) = sp.edit().putString("last_left_text", value).apply()

    var lastRightText: String
        get() = sp.getString("last_right_text", "汤姆猫") ?: "汤姆猫"
        set(value) = sp.edit().putString("last_right_text", value).apply()

    fun defaultQrLabel(slot: Int): String = when (slot) {
        2 -> "PAY ME"
        3 -> "FOLLOW"
        else -> "WECHAT"
    }

    private fun qrKey(slot: Int, legacy: Boolean): String = when {
        !legacy -> "qr_${activeKey}_${slot}_"
        slot == 1 -> "last_qr_"
        else -> "last_qr${slot}_"
    }

    fun emptyQr(slot: Int) = QrDraft("", defaultQrLabel(slot), false)

    private fun readQr(prefix: String, slot: Int): QrDraft {
        val fallback = emptyQr(slot)
        if (pairingRequired || token.isBlank()) return fallback
        return QrDraft(
            sp.getString(prefix + "payload", "").orEmpty(),
            sp.getString(prefix + "label", fallback.label) ?: fallback.label,
            sp.getBoolean(prefix + "both", false),
        )
    }

    // Only MAC-scoped drafts may prefill an editor. The other two stores require
    // an explicit import, even when the app is currently paired to old firmware.
    fun getQr(slot: Int): QrDraft =
        if (mac.isBlank()) emptyQr(slot) else readQr(qrKey(slot, false), slot)

    fun addressQr(slot: Int): QrDraft = readQr("qr_${addressKey}_${slot}_", slot)

    fun legacyQr(slot: Int): QrDraft {
        val owner = sp.getString("legacy_qr_owner", "")
        return if (owner == activeKey || owner == addressKey) readQr(qrKey(slot, true), slot)
               else emptyQr(slot)
    }

    private fun removeQr(edit: android.content.SharedPreferences.Editor, slot: Int) {
        val prefix = qrKey(slot, false)
        edit.remove(prefix + "payload").remove(prefix + "label").remove(prefix + "both")
    }

    fun saveQr(slot: Int, draft: QrDraft?) {
        if (token.isBlank() || pairingRequired) return
        val edit = sp.edit()
        val prefix = qrKey(slot, false)
        if (draft == null) removeQr(edit, slot)
        else edit.putString(prefix + "payload", draft.payload)
            .putString(prefix + "label", draft.label)
            .putBoolean(prefix + "both", draft.both)
        if (activeKey == sp.getString("legacy_qr_owner", "")) {
            val old = qrKey(slot, true)
            edit.remove(old + "payload").remove(old + "label").remove(old + "both")
        }
        edit.apply()
    }

    fun clearConnection() {
        for (slot in 1..3) saveQr(slot, null)
        sp.edit().remove("host").remove("token").remove("mac").remove("pairing_required").apply()
    }
}
