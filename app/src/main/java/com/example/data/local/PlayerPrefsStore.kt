package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import com.example.data.dota.HeroAttribute

/**
 * Lightweight on-device preferences store for player profile (last nickname & crest)
 * and room-scoped LAN resume tokens. No accounts, no cloud sync, no match history.
 *
 * Resume tokens are private credentials: they live in their own [SESSION_PREFS_NAME] file, which
 * `res/xml/backup_rules.xml` and `res/xml/data_extraction_rules.xml` exclude from cloud backup and
 * device transfer. Tokens written by earlier builds into the profile file are moved on first use.
 */
class PlayerPrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val sessionPrefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(SESSION_PREFS_NAME, Context.MODE_PRIVATE)

    init {
        migrateLegacyTokens()
    }

    private fun migrateLegacyTokens() {
        val legacy = prefs.all.filterKeys { it.startsWith(RESUME_PREFIX) }
        if (legacy.isEmpty()) return
        val sessionEdit = sessionPrefs.edit()
        legacy.forEach { (key, value) -> if (value is String) sessionEdit.putString(key, value) }
        sessionEdit.apply()
        val profileEdit = prefs.edit()
        legacy.keys.forEach { profileEdit.remove(it) }
        profileEdit.apply()
    }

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
        return sessionPrefs.getString(key, null)?.takeIf { it.isNotBlank() }
    }

    fun saveResumeToken(baseUrl: String, roomCode: String, token: String) {
        val key = resumeKey(baseUrl, roomCode) ?: return
        if (token.isBlank()) return
        sessionPrefs.edit().putString(key, token).apply()
    }

    fun clearResumeToken(baseUrl: String, roomCode: String?) {
        val key = resumeKey(baseUrl, roomCode) ?: return
        sessionPrefs.edit().remove(key).apply()
    }

    private fun resumeKey(baseUrl: String, roomCode: String?): String? {
        val normalizedHost = baseUrl.trim().trimEnd('/').lowercase()
        val normalizedCode = roomCode?.trim()?.uppercase().orEmpty()
        if (normalizedHost.isEmpty() || normalizedCode.length != 6) return null
        return "$RESUME_PREFIX${normalizedHost}_$normalizedCode"
    }

    companion object {
        private const val PREFS_NAME = "aegis_quiz_prefs"
        const val SESSION_PREFS_NAME = "aegis_quiz_sessions"
        private const val RESUME_PREFIX = "resume_token_"
        private const val KEY_NICKNAME = "last_nickname"
        private const val KEY_CREST = "last_crest"
    }
}
