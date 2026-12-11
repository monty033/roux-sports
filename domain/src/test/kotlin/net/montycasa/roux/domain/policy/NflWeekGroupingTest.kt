package net.montycasa.roux.domain.policy

import net.montycasa.roux.domain.model.Game
import net.montycasa.roux.domain.model.GameId
import net.montycasa.roux.domain.model.GameState
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Instant

class NflWeekGroupingTest {
    private fun game(
        id: String,
        kickoffUtc: String,
        state: GameState = GameState.Scheduled,
        home: String = "PHI",
    ): Game =
        Game(
            id = GameId(League.NFL, id),
            // The feed files a game under its UTC date part, which for a night game is the day after its
            // Eastern day. Grouping must not trust it.
            date = kickoffUtc.take(10),
            state = state,
            home = TeamRef(TeamKey(League.NFL, home)),
            away = TeamRef(TeamKey(League.NFL, "DAL")),
            startTimeUtc = Instant.parse(kickoffUtc),
        )

    /** Thursday night, Sunday afternoon, Sunday night (01:20Z Monday) and Monday night, all Eastern. */
    private val week =
        listOf(
            game("mon", "2026-11-03T01:15:00Z"),
            game("sunnight", "2026-11-02T01:20:00Z"),
            game("thu", "2026-10-29T23:15:00Z"),
            game("sun", "2026-11-01T18:00:00Z"),
        )

    @Test
    fun gamesAreGroupedUnderTheirEasternDaysInDayOrder() {
        val groups = NflWeekGrouping.group(week)

        assertEquals(listOf("2026-10-29", "2026-11-01", "2026-11-02"), groups.map { it.date })
        assertEquals(listOf("thu"), groups[0].games.map { it.id.value })
        assertEquals(listOf("sun", "sunnight"), groups[1].games.map { it.id.value }.sorted())
        assertEquals(listOf("mon"), groups[2].games.map { it.id.value })
    }

    @Test
    fun theSundayNightGameSitsUnderSundayNotMonday() {
        val groups = NflWeekGrouping.group(week)
        val byDate = groups.associate { it.date to it.games.map { game -> game.id.value } }

        assertEquals(listOf("sun", "sunnight"), byDate.getValue("2026-11-01"))
        assertEquals(listOf("mon"), byDate.getValue("2026-11-02"))
    }

    @Test
    fun withinADayTheDayOrderAppliesLiveThenFavoritesThenKickoff() {
        val early = game("early", "2026-11-01T18:00:00Z")
        val lateFav = game("latefav", "2026-11-01T23:00:00Z", home = "BUF")
        val live = game("live", "2026-11-02T01:20:00Z", state = GameState.Live())
        val groups =
            NflWeekGrouping.group(listOf(early, lateFav, live), favorites = setOf(TeamKey(League.NFL, "BUF")))

        assertEquals(listOf("2026-11-01"), groups.map { it.date })
        assertEquals(listOf("live", "latefav", "early"), groups.single().games.map { it.id.value })
    }

    @Test
    fun aGameWithNoReadableKickoffFallsBackToItsFiledDateLast() {
        val undated = game("undated", "2026-11-01T18:00:00Z").copy(startTimeUtc = null, date = "2026-11-01")
        val unfiled = game("unfiled", "2026-11-01T18:00:00Z").copy(startTimeUtc = null, date = "")

        val groups = NflWeekGrouping.group(listOf(unfiled, undated))

        assertEquals(listOf("2026-11-01", ""), groups.map { it.date })
    }
}
