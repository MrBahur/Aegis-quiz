package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import com.example.data.dota.HeroAttribute

/**
 * Lightweight on-device preferences store for player profile (last nickname & crest)
 * and room-scoped LAN resume tokens. No accounts, no cloud sync, no match history.
 */
class PlayerPrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getLastNickname(): String = prefs.getString(KEY_NICKNAME, "") ?: ""

    fun getLastCrest(): HeroAttribute {
        val raw = prefs.getString(KEY_CREST, HeroAttribute.STRENGTH.name)
        return HeroAttribute.fromKey(raw)
    }

    fun saveProfile(nickname: String, crest: HeroAttribute) {
        val trimmed = nickname.trim().take(24)
        prefs.edit().apply {
            if (trimmed.isNotEmpty()) putString(KEY_NICKNAME, trimmed)
            putString(KEY_CREST, crest.name)
        }.apply()
    }

    fun getResumeToken(baseUrl: String, roomCode: String?): String? {
        val key = resumeKey(baseUrl, roomCode) ?: return null
        return prefs.getString(key, null)?.takeIf { it.isNotBlank() }
    }

    fun saveResumeToken(baseUrl: String, roomCode: String, token: String) {
        val key = resumeKey(baseUrl, roomCode) ?: return
        if (token.isBlank()) return
        prefs.edit().putString(key, token).apply()
    }

    fun clearResumeToken(baseUrl: String, roomCode: String?) {
        val key = resumeKey(baseUrl, roomCode) ?: return
        prefs.edit().remove(key).apply()
    }

    private fun resumeKey(baseUrl: String, roomCode: String?): String? {
        val normalizedHost = baseUrl.trim().trimEnd('/').lowercase()
        val normalizedCode = roomCode?.trim()?.uppercase().orEmpty()
        if (normalizedHost.isEmpty() || normalizedCode.length != 6) return null
        return "resume_token_${normalizedHost}_$normalizedCode"
    }

    companion object {
        private const val PREFS_NAME = "aegis_quiz_prefs"
        private const val KEY_NICKNAME = "last_nickname"
        private const val KEY_CREST = "last_crest"
    }
}
