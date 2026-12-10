package net.montycasa.roux.data.nfl

import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.model.DateIndexEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

/**
 * A week payload holds several game days, and a game's day is its kickoff in America/New_York: the Sunday-night
 * game is stamped on the following UTC day, so counting UTC date parts would invent a phantom Monday and
 * misfile the Sunday night game. These tests read the committed captures and pin each week's Eastern days
 * exactly, counts and all, so a zone change or a label read is a red test rather than a quiet shift.
 */
class NflWeekIndexTest {
    private fun fixture(name: String): String =
        NflWeekIndexTest::class.java
            .getResourceAsStream("/fx-nfl/$CAPTURE/$name")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("Fixture resource not found: $name")

    private fun gameDays(name: String): List<DateIndexEntry> =
        when (val result = NflWeekIndex.gameDays(fixture(name))) {
            is ParseResult.Success -> result.value
            is ParseResult.Failure -> error("Parse failed for $name: ${result.reason}")
        }

    private fun entry(
        date: String,
        count: Int,
    ): DateIndexEntry = DateIndexEntry(date, count)

    @Test
    fun week11GameDaysAreItsEasternDaysWithTheSundayNightGameOnSunday() {
        // 401873077 kicks off 2026-11-23T01:20Z - 20:20 Sunday in New York - and the Thursday game
        // 401873066 is 2026-11-20T01:15Z, Thursday evening Eastern. UTC date parts would read Nov 20, 22, 23
        // and 24; the Eastern days are these three, and Nov 20 and Nov 24 must not appear at all.
        assertEquals(
            listOf(
                entry("2026-11-19", 1),
                entry("2026-11-22", 11),
                entry("2026-11-23", 1),
            ),
            gameDays("nfl-scoreboard-week-11.json"),
        )
    }

    @Test
    fun week12GameDaysAreItsEasternDaysAcrossThanksgivingAndTheWeekend() {
        // The late Thanksgiving game (2026-11-27T01:20Z) is Nov 26 in New York, the Sunday-night game
        // (2026-11-30T01:20Z) is Nov 29, and the Monday game (2026-12-01T01:15Z) is Nov 30.
        assertEquals(
            listOf(
                entry("2026-11-25", 1),
                entry("2026-11-26", 3),
                entry("2026-11-27", 1),
                entry("2026-11-29", 10),
                entry("2026-11-30", 1),
            ),
            gameDays("nfl-scoreboard-week-12.json"),
        )
    }

    @Test
    fun week1GameDaysAreItsEasternDaysUnderDaylightTime() {
        // September is EDT (UTC-4), so the Sunday-night game at 2026-09-14T00:20Z is 20:20 Sunday, and the
        // Monday game at 2026-09-15T00:15Z is Monday evening. A fixed EST offset would misfile both.
        assertEquals(
            listOf(
                entry("2026-09-09", 1),
                entry("2026-09-10", 1),
                entry("2026-09-13", 13),
                entry("2026-09-14", 1),
            ),
            gameDays("nfl-scoreboard-week-1.json"),
        )
    }

    @Test
    fun theIndexIsSparseSortedAndSumsToTheCapturedGameCount() {
        val days = gameDays("nfl-scoreboard-week-12.json")

        assertTrue("no zero-count day may be indexed", days.all { it.numberOfGames > 0 })
        assertEquals("days are in date order", days.map { it.date }.sorted(), days.map { it.date })
        assertEquals("one entry per day", days.size, days.map { it.date }.distinct().size)
        assertEquals("every captured game is counted once", 16, days.sumOf { it.numberOfGames })
    }

    @Test
    fun thePreseasonWeekIndexesByEasternDay() {
        // Three games stamped 2026-08-14T00:00Z are 20:00 Thursday in New York, so the Thursday count is
        // six, not the three their UTC date part suggests. All sixteen preseason games are finals.
        assertEquals(
            listOf(
                entry("2026-08-13", 6),
                entry("2026-08-14", 3),
                entry("2026-08-15", 7),
            ),
            gameDays("nfl-scoreboard-preseason-week-2.json"),
        )
    }

    @Test
    fun thePostseasonWeekIndexesItsPlaceholderSlateByEasternDay() {
        // The Wild Card placeholders kick off at 05:00Z - midnight in New York - on Jan 16, 17 and 18, with
        // TBD teams on both sides. The teams are unknown, but the days are real, so the counts stand.
        assertEquals(
            listOf(
                entry("2027-01-16", 2),
                entry("2027-01-17", 3),
                entry("2027-01-18", 1),
            ),
            gameDays("nfl-scoreboard-postseason-week-1.json"),
        )
    }

    @Test
    fun anEmptyWeekIsAnEmptyIndexNotAFailure() {
        val result = NflWeekIndex.gameDays("""{"events":[]}""")

        assertEquals(ParseResult.Success(emptyList<DateIndexEntry>()), result)
    }

    @Test
    fun anUnreadableKickoffContributesNoDayRatherThanAGuessedOne() {
        val json =
            """
            {"events":[
              {"id":"1","date":"2026-11-23T01:20Z"},
              {"id":"2","date":"not-a-kickoff"},
              {"id":"3"}]}
            """.trimIndent()

        // The first game is Sunday night in New York; the other two state no readable kickoff at all.
        val result = NflWeekIndex.gameDays(json) as ParseResult.Success

        assertEquals(listOf(entry("2026-11-22", 1)), result.value)
    }

    @Test
    fun aPayloadWithNoEventsFieldIsAFailureNotAnEmptyWeek() {
        assertTrue(NflWeekIndex.gameDays("""{"leagues":[]}""") is ParseResult.Failure)
        assertTrue(NflWeekIndex.gameDays("not json") is ParseResult.Failure)
    }

    @Test
    fun theWeekANamedPayloadBelongsToComesFromItsSeasonAndWeekBlocks() {
        assertEquals(
            NflWeekRef(seasonType = 1, week = 2),
            NflWeekIndex.weekOf(fixture("nfl-scoreboard-preseason-week-2.json")),
        )
        assertEquals(
            NflWeekRef(seasonType = 3, week = 1),
            NflWeekIndex.weekOf(fixture("nfl-scoreboard-postseason-week-1.json")),
        )
        assertEquals(
            NflWeekRef(seasonType = 2, week = 11),
            NflWeekIndex.weekOf(fixture("nfl-scoreboard-week-11.json")),
        )
    }

    private fun calendar(): List<NflCalendarWeek> = NflWeekIndex.calendarWeeks(fixture("nfl-scoreboard-week-11.json"))

    private fun List<NflCalendarWeek>.refOf(label: String): NflWeekRef = first { it.label == label }.ref

    @Test
    fun theCalendarIndexesPreseasonRegularAndPostseasonButNotTheOffSeason() {
        val weeks = calendar()

        // Four preseason entries, eighteen regular-season weeks and four postseason rounds: 26 in all.
        assertEquals(26, weeks.size)
        assertEquals(4, weeks.count { it.ref.seasonType == 1 })
        assertEquals(18, weeks.count { it.ref.seasonType == 2 })
        assertEquals(4, weeks.count { it.ref.seasonType == 3 })
        assertTrue(
            "the off season (4) must not be indexed",
            weeks.none { it.ref.seasonType == 4 },
        )
    }

    @Test
    fun theWeekNumberComesFromTheEntryValueNotItsLabel() {
        val weeks = calendar()

        // "Preseason Week 1" carries value "2": the Hall of Fame Weekend before it is week 1 of the
        // preseason season type. Reading the label would ask ESPN for week 1 and get that one game.
        assertEquals(NflWeekRef(seasonType = 1, week = 1), weeks.refOf("Hall of Fame Weekend"))
        assertEquals(NflWeekRef(seasonType = 1, week = 2), weeks.refOf("Preseason Week 1"))
        assertEquals(NflWeekRef(seasonType = 1, week = 4), weeks.refOf("Preseason Week 3"))
        assertEquals(NflWeekRef(seasonType = 2, week = 1), weeks.refOf("Week 1"))
        assertEquals(NflWeekRef(seasonType = 3, week = 1), weeks.refOf("Wild Card"))
    }

    @Test
    fun theCurrentWeekIsTheOneWhoseRangeContainsNow() {
        val weeks = calendar()

        assertEquals(
            NflWeekRef(seasonType = 2, week = 11),
            NflWeekIndex.weekAt(weeks, Instant.parse("2026-11-21T12:00:00Z"))?.ref,
        )
        // Both ends of a range are inside it, as the feed writes them (07:59Z out, 08:00Z in).
        assertEquals(
            NflWeekRef(seasonType = 2, week = 11),
            NflWeekIndex.weekAt(weeks, Instant.parse("2026-11-25T07:59:00Z"))?.ref,
        )
        assertEquals(
            NflWeekRef(seasonType = 2, week = 12),
            NflWeekIndex.weekAt(weeks, Instant.parse("2026-11-25T08:00:00Z"))?.ref,
        )
    }

    @Test
    fun betweenWeeksTheNextWeekIsCurrent() {
        val weeks = calendar()

        // The one-minute gap between the last preseason week and regular week 1...
        assertEquals(
            NflWeekRef(seasonType = 2, week = 1),
            NflWeekIndex.weekAt(weeks, Instant.parse("2026-09-06T06:59:30Z"))?.ref,
        )
        // ...and the gap between weeks 11 and 12 both resolve forward, never back.
        assertEquals(
            NflWeekRef(seasonType = 2, week = 12),
            NflWeekIndex.weekAt(weeks, Instant.parse("2026-11-25T07:59:30Z"))?.ref,
        )
        // Before the season starts the next week is the first one there is.
        assertEquals(
            NflWeekRef(seasonType = 1, week = 1),
            NflWeekIndex.weekAt(weeks, Instant.parse("2026-08-01T12:00:00Z"))?.ref,
        )
    }

    @Test
    fun afterTheLastIndexedWeekThereIsNoCurrentWeek() {
        val weeks = calendar()

        // February 2027 is the off season in this calendar: a range with no entries and no weeks to index.
        assertNull(NflWeekIndex.weekAt(weeks, Instant.parse("2027-03-01T12:00:00Z")))
        assertNull(NflWeekIndex.weekOn(weeks, "2027-03-01"))
    }

    @Test
    fun aDateBelongsToTheWeekWhoseRangeContainsItsMidday() {
        val weeks = calendar()

        assertEquals(
            NflWeekRef(seasonType = 2, week = 11),
            NflWeekIndex.weekOn(weeks, "2026-11-22")?.ref,
        )
        assertEquals(
            NflWeekRef(seasonType = 3, week = 1),
            NflWeekIndex.weekOn(weeks, "2027-01-16")?.ref,
        )
        // The Wednesday the next week starts is already that week's.
        assertEquals(
            NflWeekRef(seasonType = 2, week = 12),
            NflWeekIndex.weekOn(weeks, "2026-11-25")?.ref,
        )
        assertNull(NflWeekIndex.weekOn(weeks, "not-a-date"))
        assertNull(NflWeekIndex.weekOn(weeks, "2026-13-40"))
    }

    @Test
    fun neighborsCrossSeasonTypeBoundaries() {
        val weeks = calendar()
        val lastPreseason = weeks.first { it.ref == NflWeekRef(1, 4) }
        val firstRegular = weeks.first { it.ref == NflWeekRef(2, 1) }
        val lastRegular = weeks.first { it.ref == NflWeekRef(2, 18) }
        val firstPostseason = weeks.first { it.ref == NflWeekRef(3, 1) }

        assertEquals(
            listOf(NflWeekRef(1, 4), NflWeekRef(2, 1)),
            NflWeekIndex.window(weeks, lastPreseason, weeksBefore = 0, weeksAfter = 1).map { it.ref },
        )
        assertEquals(
            listOf(NflWeekRef(1, 4), NflWeekRef(2, 1)),
            NflWeekIndex.window(weeks, firstRegular, weeksBefore = 1, weeksAfter = 0).map { it.ref },
        )
        assertEquals(
            listOf(NflWeekRef(2, 18), NflWeekRef(3, 1)),
            NflWeekIndex.window(weeks, lastRegular, weeksBefore = 0, weeksAfter = 1).map { it.ref },
        )
        assertEquals(
            listOf(NflWeekRef(2, 18), NflWeekRef(3, 1)),
            NflWeekIndex.window(weeks, firstPostseason, weeksBefore = 1, weeksAfter = 0).map { it.ref },
        )
    }

    @Test
    fun windowsClipAtTheEndsOfTheIndexedSeason() {
        val weeks = calendar()
        val first = weeks.first()
        val last = weeks.last()
        val middle = weeks.first { it.ref == NflWeekRef(2, 11) }

        assertEquals(
            listOf(NflWeekRef(1, 1), NflWeekRef(1, 2)),
            NflWeekIndex.window(weeks, first, weeksBefore = 3, weeksAfter = 1).map { it.ref },
        )
        assertEquals(
            listOf(NflWeekRef(3, 3), NflWeekRef(3, 4)),
            NflWeekIndex.window(weeks, last, weeksBefore = 1, weeksAfter = 3).map { it.ref },
        )
        assertEquals(
            listOf(NflWeekRef(2, 10), NflWeekRef(2, 11), NflWeekRef(2, 12)),
            NflWeekIndex.window(weeks, middle, weeksBefore = 1, weeksAfter = 1).map { it.ref },
        )
    }

    private companion object {
        const val CAPTURE = "2026-11-18"
    }
}
