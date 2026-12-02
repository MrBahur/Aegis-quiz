package com.example.data.dota

import kotlin.math.roundToInt

enum class HeroAttribute(val label: String, val shortLabel: String) {
    STRENGTH("Strength", "STR"),
    AGILITY("Agility", "AGI"),
    INTELLIGENCE("Intelligence", "INT"),
    UNIVERSAL("Universal", "UNI");

    companion object {
        fun fromRaw(raw: String): HeroAttribute =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: STRENGTH

        fun fromKey(raw: String?): HeroAttribute = fromRaw(raw.orEmpty())
    }
}

enum class AttributeFilter(val label: String) {
    ALL("All Heroes"),
    STRENGTH("Strength"),
    AGILITY("Agility"),
    INTELLIGENCE("Intelligence"),
    UNIVERSAL("Universal");

    companion object {
        fun fromRaw(raw: String): AttributeFilter =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ALL

        fun fromKey(raw: String?): AttributeFilter = fromRaw(raw.orEmpty())
    }
}

data class DotaHero(
    val id: String,
    val name: String,
    val title: String,
    val attribute: HeroAttribute
)

data class HeroQuote(
    val id: String,
    val heroId: String,
    val quote: String
)

data class ResolvedQuestion(
    val roundIndex: Int,
    val quoteId: String,
    val quote: String,
    val correctHero: DotaHero,
    val choices: List<DotaHero>,
    val correctIndex: Int
)

data class ScoreBreakdown(
    val base: Int,
    val speed: Int,
    val streak: Int,
    val total: Int
)

object KahootScoring {
    const val BASE_POINTS = 500
    const val MAX_SPEED_BONUS = 500
    const val STREAK_STEP_BONUS = 100
    const val MAX_STREAK_BONUS = 500

    fun computeRoundBreakdown(
        isCorrect: Boolean,
        remainingMs: Long,
        totalMs: Long,
        newStreak: Int
    ): ScoreBreakdown {
        if (!isCorrect) return ScoreBreakdown(base = 0, speed = 0, streak = 0, total = 0)
        val clampedRatio = if (totalMs > 0L) {
            (remainingMs.coerceIn(0L, totalMs)).toDouble() / totalMs.toDouble()
        } else 0.0
        val speedBonus = (MAX_SPEED_BONUS * clampedRatio).roundToInt()
        val streakBonus = if (newStreak >= 2) {
            ((newStreak - 1) * STREAK_STEP_BONUS).coerceAtMost(MAX_STREAK_BONUS)
        } else 0
        return ScoreBreakdown(
            base = BASE_POINTS,
            speed = speedBonus,
            streak = streakBonus,
            total = BASE_POINTS + speedBonus + streakBonus
        )
    }

    fun computeRoundPoints(
        isCorrect: Boolean,
        remainingMs: Long,
        totalMs: Long,
        newStreak: Int
    ): Int = computeRoundBreakdown(isCorrect, remainingMs, totalMs, newStreak).total

    fun killstreakLabel(streak: Int): String? = when {
        streak >= 10 -> "BEYOND GODLIKE!"
        streak == 9 -> "GODLIKE!"
        streak == 8 -> "MONSTER KILL!"
        streak == 7 -> "WICKED SICK!"
        streak == 6 -> "UNSTOPPABLE!"
        streak == 5 -> "MEGA KILL!"
        streak == 4 -> "DOMINATING!"
        streak == 3 -> "KILLING SPREE!"
        streak == 2 -> "DOUBLE KILL!"
        else -> null
    }
}
