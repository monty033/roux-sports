package net.montycasa.roux.data.nfl

import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.model.NflStatCategory
import net.montycasa.roux.domain.model.NflTeamStatistics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The categories a club's statistics payload describes, read from all three captures.
 *
 * Buffalo, San Francisco and Kansas City are here together because the census over them is the claim this stage relies
 * on: eleven categories and 167 entries in each, in the same feed order. A change to one club's payload alone would be
 * easy to mistake for a change in the feed.
 */
class NflTeamStatisticsAdapterTest {
    private fun statistics(club: String): NflTeamStatistics =
        when (val result = NflTeamStatisticsAdapter.parse(fixture(club))) {
            is ParseResult.Success -> result.value
            is ParseResult.Failure -> error("Parse failed: ${result.reason}")
        }

    private fun fixture(club: String): String =
        NflTeamStatisticsAdapterTest::class.java
            .getResourceAsStream("/fx-nfl/$CAPTURE/nfl-team-stats-$club.json")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("Fixture resource not found: nfl-team-stats-$club.json")

    @Test
    fun allThreeClubsCarryElevenCategoriesAndOneHundredSixtySevenStatLinesInFeedOrder() {
        val expectedCategories =
            listOf(
                "passing",
                "rushing",
                "receiving",
                "miscellaneous",
                "defensive",
                "defensiveInterceptions",
                "general",
                "returning",
                "kicking",
                "punting",
                "scoring",
            )
        listOf("buf", "sf", "kc").forEach { club ->
            val stats = statistics(club)

            assertEquals("$club categories", expectedCategories, stats.categories.map { it.name })
            assertEquals("$club stat lines", 167, stats.categories.sumOf { it.stats.size })
            assertEquals("$club first category", "passing", stats.categories.first().name)
            assertEquals("$club last category", "scoring", stats.categories.last().name)
        }
    }

    @Test
    fun aCompoundStatUsesItsDisplayValueAndHasNoPerGameValue() {
        val passing = statistics("buf").category("passing")

        val compound = passing.stats.single { it.abbreviation == "CMP-ATT" }
        assertEquals("Comp-Att", compound.label)
        assertEquals("205-324", compound.value)
        assertNull("the feed states no per-game value for a compound", compound.perGameValue)
    }

    @Test
    fun aPlainStatKeepsBothItsDisplayAndPerGameValues() {
        val passing = statistics("buf").category("passing")

        val percentage = passing.stats.single { it.abbreviation == "CMP%" }
        assertEquals("Completion Percentage", percentage.label)
        assertEquals("63.3", percentage.value)
        assertEquals("62.541", percentage.perGameValue)
    }

    @Test
    fun aStatWhoseDisplayValueIsBlankIsDropped() {
        val json =
            """
            {"team":{"abbreviation":"BUF","displayName":"Buffalo Bills"},
             "results":{"stats":{"categories":[
               {"name":"passing","displayName":"Passing","stats":[
                 {"name":"kept","displayName":"Kept","abbreviation":"K","displayValue":"1"},
                 {"name":"blank","displayName":"Blank","abbreviation":"B","displayValue":"   ","value":2.0}
               ]}
             ]}}}
            """.trimIndent()

        val passing = parsed(json).category("passing")
        assertEquals(listOf("Kept"), passing.stats.map { it.label })
        assertEquals(listOf("1"), passing.stats.map { it.value })
    }

    @Test
    fun aCategoryLeftWithNoStatsIsDroppedEntirely() {
        val json =
            """
            {"team":{"abbreviation":"BUF","displayName":"Buffalo Bills"},
             "results":{"stats":{"categories":[
               {"name":"passing","displayName":"Passing","stats":[
                 {"name":"blank","displayName":"Blank","abbreviation":"B","displayValue":""}
               ]},
               {"name":"rushing","displayName":"Rushing","stats":[
                 {"name":"attempts","displayName":"Rushing Attempts","abbreviation":"ATT","displayValue":"270"}
               ]}
             ]}}}
            """.trimIndent()

        val categories = parsed(json).categories
        assertEquals("an empty category is not an empty heading", listOf("rushing"), categories.map { it.name })
    }

    @Test
    fun aPayloadWithNoCategoriesAtAllIsAFailure() {
        val result =
            NflTeamStatisticsAdapter.parse(
                """
                {"team":{"abbreviation":"BUF","displayName":"Buffalo Bills"},
                 "results":{"stats":{"categories":[]}}}
                """.trimIndent(),
            )

        assertTrue("no categories is a failure, not an empty card: $result", result is ParseResult.Failure)
    }

    @Test
    fun theSeasonLabelIsTheRequestedSeasonRatherThanTheAnsweredOne() {
        val json =
            """
            {"team":{"abbreviation":"BUF","displayName":"Buffalo Bills"},
             "season":{"year":2025,"displayName":"2025"},
             "requestedSeason":{"year":2026,"displayName":"2026"},
             "results":{"stats":{"categories":[
               {"name":"passing","displayName":"Passing","stats":[
                 {"name":"attempts","displayName":"Attempts","abbreviation":"ATT","displayValue":"324"}
               ]}
             ]}}}
            """.trimIndent()

        assertEquals("2026", parsed(json).seasonLabel)
    }

    private fun parsed(json: String): NflTeamStatistics =
        when (val result = NflTeamStatisticsAdapter.parse(json)) {
            is ParseResult.Success -> result.value
            is ParseResult.Failure -> error("Parse failed: ${result.reason}")
        }

    private fun NflTeamStatistics.category(name: String): NflStatCategory =
        categories.singleOrNull { it.name == name } ?: error("No category named $name")

    private companion object {
        const val CAPTURE = "2026-11-29"
    }
}
