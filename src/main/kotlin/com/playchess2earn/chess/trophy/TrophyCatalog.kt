package com.playchess2earn.chess.trophy


/**
 * The rules of one trophy: what the tier targets are, what each tier is worth in
 * XP, and whether it can be earned at all yet.
 *
 * [tiers] and [xp] are always three entries — bronze, silver, gold. A [single]
 * trophy is binary (earned or not): its three targets are equal and only the
 * bronze tier carries XP, which keeps the shape uniform for the client's tier
 * arithmetic instead of forcing a second code path.
 */
data class TrophyDefinition(
    val key: TrophyKey,
    val category: TrophyCategory,
    val rarity: TrophyRarity,
    val tiers: List<Long>,
    val xp: List<Int>,
    val single: Boolean = false,
    /** Non-null when the trophy is unreachable; see [TrophyLock]. */
    val lock: TrophyLock? = null,
)

/**
 * Every trophy the product knows about, in display order.
 *
 * This is the single source of the game's rules: the client holds no copy of the
 * targets, it renders whatever the API sends. Retuning a target is a change here
 * and nowhere else — `trophy_progress` stores only `have`, so no row goes stale
 * and no migration is needed.
 *
 * Names, descriptions and units are deliberately absent: those are copy, they
 * get translated, and they live in the client's i18n keyed by [TrophyKey].
 */
object TrophyCatalog {
    val ALL: List<TrophyDefinition> = listOf(
        // ---- mastery ----
        TrophyDefinition(
            key = TrophyKey.CLIMBER,
            category = TrophyCategory.MASTERY,
            rarity = TrophyRarity.RARE,
            tiers = listOf(1500, 1700, 2000),
            xp = listOf(50, 120, 300),
        ),
        TrophyDefinition(
            key = TrophyKey.STREAK,
            category = TrophyCategory.MASTERY,
            rarity = TrophyRarity.EPIC,
            tiers = listOf(3, 7, 15),
            xp = listOf(40, 100, 250),
        ),
        // Locked: measuring "beat someone 300 above you" needs each player's
        // rating as it stood before the game. A rematch is another round on the
        // same game id, so rating_history holds 2 rows per *round* keyed only on
        // game_id, and games.white_rating_delta accumulates across rounds
        // (GameService.settleRating). Pre-game ratings are therefore not
        // recoverable today. Unlock once rating_history carries a round number.
        TrophyDefinition(
            key = TrophyKey.GIANT_KILLER,
            category = TrophyCategory.MASTERY,
            rarity = TrophyRarity.LEGENDARY,
            tiers = listOf(1, 5, 15),
            xp = listOf(80, 200, 500),
            lock = TrophyLock.COMING_SOON,
        ),

        // ---- grind ----
        TrophyDefinition(
            key = TrophyKey.MARATHON,
            category = TrophyCategory.GRIND,
            rarity = TrophyRarity.RARE,
            tiers = listOf(1000, 5000, 10000),
            xp = listOf(60, 150, 400),
        ),
        // Gold is "played every variant": GameVariant has exactly nine members,
        // so the mockup's 13 was unreachable.
        TrophyDefinition(
            key = TrophyKey.ALL_ROUNDER,
            category = TrophyCategory.GRIND,
            rarity = TrophyRarity.EPIC,
            tiers = listOf(3, 6, 9),
            xp = listOf(50, 130, 320),
        ),
        TrophyDefinition(
            key = TrophyKey.NIGHT_OWL,
            category = TrophyCategory.GRIND,
            rarity = TrophyRarity.COMMON,
            tiers = listOf(10, 50, 200),
            xp = listOf(20, 60, 150),
        ),

        // ---- earnings ----
        TrophyDefinition(
            key = TrophyKey.FIRST_CASH,
            category = TrophyCategory.EARNINGS,
            rarity = TrophyRarity.COMMON,
            tiers = listOf(1, 1, 1),
            xp = listOf(30, 0, 0),
            single = true,
        ),
        // Locked: lifetime winnings need a wallet. MoneyService is a stub.
        TrophyDefinition(
            key = TrophyKey.HIGH_ROLLER,
            category = TrophyCategory.EARNINGS,
            rarity = TrophyRarity.LEGENDARY,
            tiers = listOf(100, 1000, 10000),
            xp = listOf(60, 180, 600),
            lock = TrophyLock.COMING_SOON,
        ),
        // Locked: "recover a negative balance" needs a balance.
        TrophyDefinition(
            key = TrophyKey.COMEBACK,
            category = TrophyCategory.EARNINGS,
            rarity = TrophyRarity.EPIC,
            tiers = listOf(1, 5, 20),
            xp = listOf(50, 140, 360),
            lock = TrophyLock.COMING_SOON,
        ),

        // ---- tournaments ----
        // All locked: there is no tournament module yet.
        TrophyDefinition(
            key = TrophyKey.DEBUT,
            category = TrophyCategory.TOURNAMENTS,
            rarity = TrophyRarity.COMMON,
            tiers = listOf(1, 1, 1),
            xp = listOf(30, 0, 0),
            single = true,
            lock = TrophyLock.COMING_SOON,
        ),
        TrophyDefinition(
            key = TrophyKey.PODIUM,
            category = TrophyCategory.TOURNAMENTS,
            rarity = TrophyRarity.EPIC,
            tiers = listOf(1, 5, 20),
            xp = listOf(60, 160, 420),
            lock = TrophyLock.COMING_SOON,
        ),
        TrophyDefinition(
            key = TrophyKey.CHAMPION,
            category = TrophyCategory.TOURNAMENTS,
            rarity = TrophyRarity.LEGENDARY,
            tiers = listOf(1, 3, 10),
            xp = listOf(120, 300, 800),
            lock = TrophyLock.COMING_SOON,
        ),

        // ---- social ----
        TrophyDefinition(
            key = TrophyKey.CIRCLE,
            category = TrophyCategory.SOCIAL,
            rarity = TrophyRarity.RARE,
            tiers = listOf(5, 25, 100),
            xp = listOf(30, 90, 240),
        ),
        TrophyDefinition(
            key = TrophyKey.DUO,
            category = TrophyCategory.SOCIAL,
            rarity = TrophyRarity.EPIC,
            tiers = listOf(10, 100, 500),
            xp = listOf(40, 120, 320),
        ),
        TrophyDefinition(
            key = TrophyKey.RIVALRY,
            category = TrophyCategory.SOCIAL,
            rarity = TrophyRarity.RARE,
            tiers = listOf(10, 25, 50),
            xp = listOf(40, 100, 220),
        ),
        TrophyDefinition(
            key = TrophyKey.RECRUITER,
            category = TrophyCategory.SOCIAL,
            rarity = TrophyRarity.EPIC,
            tiers = listOf(1, 5, 25),
            xp = listOf(50, 150, 400),
        ),

        // ---- fairplay ----
        TrophyDefinition(
            key = TrophyKey.CLEAN_HANDS,
            category = TrophyCategory.FAIRPLAY,
            rarity = TrophyRarity.RARE,
            tiers = listOf(30, 180, 365),
            xp = listOf(40, 120, 300),
        ),
        TrophyDefinition(
            key = TrophyKey.GOOD_SPORT,
            category = TrophyCategory.FAIRPLAY,
            rarity = TrophyRarity.COMMON,
            tiers = listOf(10, 50, 250),
            xp = listOf(20, 60, 150),
        ),
        // Not statically locked: MODERATOR_ONLY is decided per user, since a
        // moderator can actually earn it. TrophyComputer applies that.
        TrophyDefinition(
            key = TrophyKey.JUROR,
            category = TrophyCategory.FAIRPLAY,
            rarity = TrophyRarity.LEGENDARY,
            tiers = listOf(10, 50, 200),
            xp = listOf(80, 220, 600),
        ),
    )

    private val byKey: Map<TrophyKey, TrophyDefinition> = ALL.associateBy { it.key }

    /** The rules for [key]. Every [TrophyKey] has exactly one definition. */
    fun of(key: TrophyKey): TrophyDefinition = byKey.getValue(key)
}
