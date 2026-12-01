package com.example.data.dota

import kotlin.random.Random

object DotaQuizEngine {
    private val allSeeds: List<HeroSeed> = dotaHeroSeedsPart1 + dotaHeroSeedsPart2

    val allHeroes: List<DotaHero> = allSeeds.map { seed ->
        DotaHero(
            id = seed.id,
            name = seed.name,
            title = seed.title,
            attribute = seed.attribute
        )
    }

    val heroesById: Map<String, DotaHero> = allHeroes.associateBy { it.id }

    val allQuotes: List<HeroQuote> = allSeeds.flatMap { seed ->
        seed.lines.mapIndexed { idx, line ->
            HeroQuote(
                id = "${seed.id}_${idx + 1}",
                heroId = seed.id,
                quote = line
            )
        }
    }

    val quotesById: Map<String, HeroQuote> = allQuotes.associateBy { it.id }

    private val heroesByAttribute: Map<HeroAttribute, List<DotaHero>> =
        allHeroes.groupBy { it.attribute }

    /**
     * Samples [roundCount] distinct-hero authentic quote IDs matching [filter].
     * Ensures no hero appears twice within a single match.
     */
    fun sampleQuestionIds(
        roundCount: Int,
        filter: AttributeFilter,
        random: Random = Random.Default
    ): List<String> {
        val eligibleHeroes = when (filter) {
            AttributeFilter.ALL -> allHeroes
            AttributeFilter.STRENGTH -> heroesByAttribute[HeroAttribute.STRENGTH].orEmpty()
            AttributeFilter.AGILITY -> heroesByAttribute[HeroAttribute.AGILITY].orEmpty()
            AttributeFilter.INTELLIGENCE -> heroesByAttribute[HeroAttribute.INTELLIGENCE].orEmpty()
            AttributeFilter.UNIVERSAL -> heroesByAttribute[HeroAttribute.UNIVERSAL].orEmpty()
        }

        val quotesByHero = allQuotes.groupBy { it.heroId }
        val selectedHeroes = eligibleHeroes.shuffled(random).take(roundCount.coerceIn(1, 20))
        return selectedHeroes.mapNotNull { hero ->
            val heroQuotes = quotesByHero[hero.id].orEmpty()
            heroQuotes.randomOrNull(random)?.id
        }
    }

    /**
     * Deterministically builds the exact 4-choice Kahoot tile layout for [roundIndex]
     * using [matchSeed] so every Android device and local Wi-Fi browser renders identical choices.
     */
    fun resolveQuestion(
        questionId: String,
        matchSeed: Long,
        roundIndex: Int
    ): ResolvedQuestion? {
        val quote = quotesById[questionId] ?: return null
        val correctHero = heroesById[quote.heroId] ?: return null

        val prng = Random(matchSeed xor ((roundIndex + 1).toLong() * 0x9E3779B97F4A7C15UL.toLong()))

        val sameAttrPool = heroesByAttribute[correctHero.attribute]
            .orEmpty()
            .filter { it.id != correctHero.id }
            .shuffled(prng)

        val otherAttrPool = allHeroes
            .filter { it.id != correctHero.id && it.attribute != correctHero.attribute }
            .shuffled(prng)

        val distractors = buildList {
            addAll(sameAttrPool.take(2))
            addAll(otherAttrPool.take(3 - size))
            if (size < 3) {
                addAll(allHeroes.filter { it.id != correctHero.id && it !in this }.shuffled(prng).take(3 - size))
            }
        }

        val choices = (listOf(correctHero) + distractors).shuffled(prng)
        val correctIndex = choices.indexOfFirst { it.id == correctHero.id }.coerceAtLeast(0)

        return ResolvedQuestion(
            roundIndex = roundIndex,
            quoteId = quote.id,
            quote = quote.quote,
            correctHero = correctHero,
            choices = choices,
            correctIndex = correctIndex
        )
    }

    fun generateRoomCode(random: Random = Random.Default): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return buildString(6) {
            repeat(6) {
                append(alphabet[random.nextInt(alphabet.length)])
            }
        }
    }
}
