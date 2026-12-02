package com.example.data.dota

import android.content.res.AssetManager

/**
 * Index of the hero minimap icons bundled in `assets/hero-minimap-icons/<heroId>.png`.
 *
 * The files are copies of `website/assets/images/hero-minimap-icons`, written by
 * `scripts/download-hero-icons.py` (custom Wiki icon when one exists, otherwise the standard one;
 * Liquipedia only for heroes the Dota 2 Wiki has no icon for). Unknown heroes, or a hero whose
 * icon is missing, are simply absent, and the UI shows initials.
 */
object HeroMinimapIcons {
    const val ASSET_DIR = "hero-minimap-icons"
    private val SAFE_ID = Regex("[a-z0-9_]+")

    @Volatile
    private var available: Set<String>? = null

    fun assetPath(heroId: String): String = "$ASSET_DIR/$heroId.png"

    /** Hero ids that have a bundled icon, listed once from the APK assets. */
    fun availableIds(assets: AssetManager): Set<String> =
        available ?: synchronized(this) {
            available ?: runCatching { assets.list(ASSET_DIR) }.getOrNull().orEmpty()
                .filter { it.endsWith(".png") }
                .map { it.removeSuffix(".png") }
                .toSet()
                .also { available = it }
        }

    fun hasIcon(assets: AssetManager, heroId: String?): Boolean =
        heroId != null && SAFE_ID.matches(heroId) && heroId in availableIds(assets)

    fun readBytes(assets: AssetManager, heroId: String?): ByteArray? {
        if (heroId == null || !hasIcon(assets, heroId)) return null
        return runCatching { assets.open(assetPath(heroId)).use { it.readBytes() } }.getOrNull()
    }

    /** Up to two initials ("Queen of Pain" -> "QO"), used when a hero has no icon. */
    fun initials(heroName: String): String =
        heroName.split(' ', '-')
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifEmpty { "?" }
}
