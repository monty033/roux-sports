package net.montycasa.roux.data.nfl

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.montycasa.roux.data.Fixtures
import net.montycasa.roux.data.nhl.ParseResult
import net.montycasa.roux.domain.model.NflGameStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

/**
 * What the football summary adapter states, and what it refuses to invent.
 *
 * Live and scheduled cases are built here as **crafted** payloads: there was no NFL game in progress on 25 November
 * 2026, so those two states were not captured and cannot be presented as captures. Each crafted payload carries a
 * `_crafted` marker saying so.
 */
class NflSummaryAdapterTest {
    @Test
    fun anOvertimeFinalKeepsTheFeedsFinalOtDetail() {
        val detail = parse("nfl-game-401872923.json")

        assertEquals(NflGameStatus.Final("Final/OT"), detail.status)
        assertEquals("DET", detail.home.team.abbrev)
        assertEquals(31, detail.home.score)
        assertEquals("NO", detail.away.team.abbrev)
        assertEquals(30, detail.away.score)
    }

    @Test
    fun theVenueIsTheBuildingAndThePlaceItSitsIn() {
        // The payload nests the city under the venue's address; printing `fullName` alone would say "Ford Field" and
        // leave the reader to know where that is.
        val detail = parse("nfl-game-401872923.json")

        assertEquals("Ford Field", detail.info.venueName)
        assertEquals("Detroit", detail.info.venueCity)
        // A finished game's broadcast list comes back empty, which is what tells the card to draw nothing.
        assertTrue(detail.info.broadcasts.isEmpty())
    }

    @Test
    fun aCarrierIsReadFromTheFieldTheSummaryPutsItIn() {
        // Captured shape, from `summary?event=401873096` on 2026-12-01: the network is `media.shortName` and the market
        // is an object whose `type` reads "National", not the plain string a scoreboard's listing carries.
        val withTv =
            mutate("nfl-game-401872923.json") { root ->
                root["broadcasts"] =
                    Json.parseToJsonElement(
                        """[{"station":"Prime Video","market":{"id":"1","type":"National"},"media":{"shortName":"Prime Video","name":"Prime Video"},"isNational":true}]""",
                    )
            }

        assertEquals(listOf("Prime Video"), withTv.info.broadcasts.map { it.network })
        assertTrue(
            withTv.info.broadcasts
                .single()
                .isNational,
        )
    }

    @Test
    fun eachClubIsNamedByItsOwnNameAndNotItsFullOne() {
        // The summary's team objects send `name: "Lions"` and never `shortDisplayName`, so a club page titled from the
        // short name printed "Detroit Lions Player Stats" on the device while the fixture-fed screenshot said "Lions".
        val detail = parse("nfl-game-401872923.json")

        assertEquals("Saints", detail.away.team.shortName)
        assertEquals("Lions", detail.home.team.shortName)
        assertEquals("New Orleans Saints", detail.away.team.name)
        assertEquals("Detroit Lions", detail.home.team.name)
    }

    @Test
    fun quarterScoresAreReadFromTheHeaderForBothClubsInPayloadOrder() {
        val detail = parse("nfl-game-401872923.json")

        assertEquals(listOf(1, 2, 3, 4, 5), detail.away.quarterScores.map { it.period })
        assertEquals(listOf(0, 0, 14, 10, 6), detail.away.quarterScores.map { it.points })
        assertEquals(listOf(7, 0, 14, 3, 7), detail.home.quarterScores.map { it.points })
    }

    @Test
    fun aRegulationFinalCarriesFourQuarterScores() {
        val detail = parse("nfl-game-401873066.json")

        assertEquals(4, detail.away.quarterScores.size)
        assertEquals(4, detail.home.quarterScores.size)
        assertEquals(listOf(1, 2, 3, 4), detail.away.quarterScores.map { it.period })
    }

    @Test
    fun aMissingQuarterValueIsNullRatherThanZero() {
        val detail =
            mutate("nfl-game-401872923.json") { root ->
                val competition =
                    root
                        .getValue("header")
                        .jsonObject
                        .getValue("competitions")
                        .jsonArray
                        .first()
                        .jsonObject
                val competitors =
                    competition.getValue("competitors").jsonArray.map { competitor ->
                        val map = competitor.jsonObject
                        if (map.getValue("homeAway").jsonPrimitive.content != "away") {
                            JsonObject(map)
                        } else {
                            val lines =
                                map.getValue("linescores").jsonArray.mapIndexed { index, line ->
                                    if (index != 1) {
                                        line
                                    } else {
                                        JsonObject(line.jsonObject.toMutableMap().apply { remove("displayValue") })
                                    }
                                }
                            JsonObject(map.toMutableMap().apply { put("linescores", JsonArray(lines)) })
                        }
                    }
                val header = root.getValue("header").jsonObject
                val updatedCompetition = JsonObject(competition.toMutableMap().apply { put("competitors", JsonArray(competitors)) })
                root["header"] =
                    JsonObject(header.toMutableMap().apply { put("competitions", JsonArray(listOf(updatedCompetition))) })
            }

        assertNull("an absent quarter is not a zero", detail.away.quarterScores[1].points)
        assertEquals("the other quarters still state their points", 14, detail.away.quarterScores[2].points)
    }

    @Test
    fun numericStatValuesAreMappedBesideTheVerbatimDisplayStrings() {
        val detail = parse("nfl-game-401872923.json")
        val rows = detail.teamStats.associateBy { it.name }

        val firstDowns = rows.getValue("firstDowns")
        assertEquals("29", firstDowns.away)
        assertEquals(29.0, firstDowns.awayValue!!, 0.0)
        assertEquals(26.0, firstDowns.homeValue!!, 0.0)

        // The captured feed writes "-" in `value` for a few rows while the printed string is a plain number. The bar
        // takes the number from the text rather than losing the comparison.
        val yards = rows.getValue("totalYards")
        assertEquals("469", yards.away)
        assertEquals("369", yards.home)
        assertEquals(469.0, yards.awayValue!!, 0.0)
        assertEquals(369.0, yards.homeValue!!, 0.0)
        assertEquals(3.0, rows.getValue("turnovers").awayValue!!, 0.0)
        assertEquals(1.0, rows.getValue("turnovers").homeValue!!, 0.0)

        val thirdDown = rows.getValue("thirdDownEff")
        assertEquals("8-17", thirdDown.away)
        assertEquals(0.4705882353, thirdDown.awayValue!!, 1e-9)
        assertEquals("31:35", rows.getValue("possessionTime").away)
        assertEquals(1895.0, rows.getValue("possessionTime").awayValue!!, 0.0)
    }

    @Test
    fun anOverallRecordIsReadFromTheTotalRecordEntry() {
        val detail = parse("nfl-game-401872923.json")

        assertEquals("1-0", detail.home.record)
        assertEquals("0-1", detail.away.record)
    }

    @Test
    fun bothClubsPlayerTablesAreMappedInTheFeedsCategoryOrder() {
        val detail = parse("nfl-game-401872923.json")
        // New Orleans has no defensive interceptions category in this capture; Detroit has all ten.
        val awayCategories =
            listOf(
                "passing",
                "rushing",
                "receiving",
                "fumbles",
                "defensive",
                "kickReturns",
                "puntReturns",
                "kicking",
                "punting",
            )
        val homeCategories =
            listOf(
                "passing",
                "rushing",
                "receiving",
                "fumbles",
                "defensive",
                "interceptions",
                "kickReturns",
                "puntReturns",
                "kicking",
                "punting",
            )

        assertEquals(awayCategories, detail.away.playerTables.map { it.category })
        assertEquals(homeCategories, detail.home.playerTables.map { it.category })

        val passing = detail.away.playerTables.first()
        assertEquals(listOf("C/ATT", "YDS", "AVG", "TD", "INT", "SACKS", "QBR", "RTG"), passing.labels)
        val shough = passing.rows.first()
        assertEquals("4360689", shough.athleteId)
        assertEquals("T. Shough", shough.athleteName)
        assertEquals(listOf("35/56", "410", "7.3", "3", "2", "5-32", "47.6", "87.6"), shough.values)
        assertEquals(
            "the summary athlete's own headshot is mapped for the row",
            "https://a.espncdn.com/i/headshots/nfl/players/full/4360689.png",
            shough.headshotUrl,
        )

        val goff =
            detail.home.playerTables
                .first()
                .rows
                .first()
        assertEquals("3046779", goff.athleteId)
        assertEquals("J. Goff", goff.athleteName)
    }

    @Test
    fun aCategoryWithNoAthletesProducesNoTable() {
        val withoutAwayPassing =
            mutate("nfl-game-401872923.json") { root ->
                val boxscore = root.getValue("boxscore").jsonObject
                val players =
                    boxscore.getValue("players").jsonArray.map { block ->
                        val map = block.jsonObject
                        if (map
                                .getValue("team")
                                .jsonObject
                                .getValue("abbreviation")
                                .jsonPrimitive.content != "NO"
                        ) {
                            JsonObject(map)
                        } else {
                            val statistics =
                                map.getValue("statistics").jsonArray.map { category ->
                                    val categoryMap = category.jsonObject
                                    if (categoryMap.getValue("name").jsonPrimitive.content != "passing") {
                                        category
                                    } else {
                                        JsonObject(categoryMap.toMutableMap().apply { put("athletes", JsonArray(emptyList())) })
                                    }
                                }
                            JsonObject(map.toMutableMap().apply { put("statistics", JsonArray(statistics)) })
                        }
                    }
                root["boxscore"] =
                    JsonObject(boxscore.toMutableMap().apply { put("players", JsonArray(players)) })
            }

        assertEquals(8, withoutAwayPassing.away.playerTables.size)
        assertTrue(withoutAwayPassing.away.playerTables.none { it.category == "passing" })
        assertEquals("the other club keeps its passing table", 10, withoutAwayPassing.home.playerTables.size)
    }

    @Test
    fun anAthleteWithoutAnIdKeepsTheRow() {
        val withoutAwayId =
            mutate("nfl-game-401872923.json") { root ->
                val boxscore = root.getValue("boxscore").jsonObject
                val players =
                    boxscore.getValue("players").jsonArray.map { block ->
                        val map = block.jsonObject
                        if (map
                                .getValue("team")
                                .jsonObject
                                .getValue("abbreviation")
                                .jsonPrimitive.content != "NO"
                        ) {
                            JsonObject(map)
                        } else {
                            val statistics =
                                map.getValue("statistics").jsonArray.map { category ->
                                    val categoryMap = category.jsonObject
                                    if (categoryMap.getValue("name").jsonPrimitive.content != "passing") {
                                        category
                                    } else {
                                        val athletes =
                                            categoryMap.getValue("athletes").jsonArray.mapIndexed { index, athlete ->
                                                val athleteMap = athlete.jsonObject
                                                if (index != 0) {
                                                    athlete
                                                } else {
                                                    val inner = athleteMap.getValue("athlete").jsonObject
                                                    JsonObject(
                                                        athleteMap.toMutableMap().apply {
                                                            put(
                                                                "athlete",
                                                                JsonObject(inner.toMutableMap().apply { remove("id") }),
                                                            )
                                                        },
                                                    )
                                                }
                                            }
                                        JsonObject(categoryMap.toMutableMap().apply { put("athletes", JsonArray(athletes)) })
                                    }
                                }
                            JsonObject(map.toMutableMap().apply { put("statistics", JsonArray(statistics)) })
                        }
                    }
                root["boxscore"] =
                    JsonObject(boxscore.toMutableMap().apply { put("players", JsonArray(players)) })
            }

        val shough =
            withoutAwayId.away.playerTables
                .first()
                .rows
                .first()
        assertNull("a missing id must stay missing", shough.athleteId)
        assertEquals("the row still draws with its name", "T. Shough", shough.athleteName)
        assertEquals(listOf("35/56", "410", "7.3", "3", "2", "5-32", "47.6", "87.6"), shough.values)
    }

    @Test
    fun aLoneFirstNameIsLeftAsTheFeedStatesIt() {
        // A player the feed gives without a surname has nothing to abbreviate; printing "S." would invent a name.
        assertEquals("Shough", abbreviatedPlayerName(null, null, "Shough"))
        assertEquals("T. Shough", abbreviatedPlayerName("Tyler", "Shough", "Tyler Shough"))
        // With no surname stated there is nothing to keep, so the name is printed as the feed gives it.
        assertEquals("Tyler Shough", abbreviatedPlayerName(null, null, "Tyler Shough"))
        assertNull(abbreviatedPlayerName(null, null, null))
    }

    @Test
    fun aLeaderUsesTheFeedsOwnShortNameAndAPlayerRowUsesFirstInitialAndLastName() {
        val detail = parse("nfl-game-401872923.json")

        // Leaders arrive with shortName already in hockey's "J. Goff" shape, so the feed's form is kept verbatim.
        val homeLeaders = detail.leaders.first { it.teamAbbrev == "DET" }
        assertEquals(
            "J. Goff",
            homeLeaders.categories
                .first { it.name == "passingYards" }
                .leaders
                .first()
                .athleteName,
        )

        // Player-table athletes have no shortName, so the name is built from firstName and lastName.
        val awayPassing = detail.away.playerTables.first { it.category == "passing" }
        assertEquals("T. Shough", awayPassing.rows.first().athleteName)
    }

    @Test
    fun aClubWithoutARecordIsBlankRatherThanZeroZero() {
        val withoutAwayRecord =
            mutate("nfl-game-401872923.json") { root ->
                val competition =
                    root
                        .getValue("header")
                        .jsonObject
                        .getValue("competitions")
                        .jsonArray
                        .first()
                        .jsonObject
                val competitors =
                    competition.getValue("competitors").jsonArray.map { competitor ->
                        val map = competitor.jsonObject
                        if (map.getValue("homeAway").jsonPrimitive.content != "away") {
                            JsonObject(map)
                        } else {
                            JsonObject(map.toMutableMap().apply { remove("record") })
                        }
                    }
                val header = root.getValue("header").jsonObject
                val updatedCompetition = JsonObject(competition.toMutableMap().apply { put("competitors", JsonArray(competitors)) })
                root["header"] =
                    JsonObject(
                        header.toMutableMap().apply { put("competitions", JsonArray(listOf(updatedCompetition))) },
                    )
            }

        assertNull("an absent record must stay absent", withoutAwayRecord.away.record)
        assertEquals("the other club keeps its record", "1-0", withoutAwayRecord.home.record)
    }

    @Test
    fun scoringPlaysGroupByThePeriodObjectNotAnInteger() {
        val detail = parse("nfl-game-401872923.json")

        // The payload's periods are objects: a parser that looked for an int would see no quarter at all.
        assertEquals(listOf(1, 3, 4, 5), detail.scoring.map { it.number })
        assertEquals(10, detail.scoring.sumOf { it.plays.size })

        val third = detail.scoring.first { it.number == 3 }
        assertEquals(listOf("11:14", "8:54", "4:27", "0:28"), third.plays.map { it.clock })
        assertEquals("DET", third.plays.first().teamAbbrev)
        assertTrue("the first Q3 play is Detroit's", third.plays.first().isHome)
        assertEquals("Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)", third.plays.first().text)
        assertEquals(0, third.plays.first().awayScore)
        assertEquals(14, third.plays.first().homeScore)
    }

    @Test
    fun aRatioNeverEarnsABarEvenWhenItsOwnValueIsMissing() {
        // A ratio or a clock holds two quantities, so it must not be read as one number: a single bar across "35/56"
        // would invent a comparison the feed never made.
        val withRatioNumbers =
            mutate("nfl-game-401872923.json") { root ->
                val boxscore = root.getValue("boxscore").jsonObject
                val teams =
                    boxscore.getValue("teams").jsonArray.map { team ->
                        val teamMap = team.jsonObject
                        val statistics =
                            teamMap.getValue("statistics").jsonArray.map { stat ->
                                val statMap = stat.jsonObject.toMutableMap()
                                if (statMap["name"]?.jsonPrimitive?.content == "totalYards") {
                                    statMap["displayValue"] = JsonPrimitive("35/56")
                                    statMap["value"] = JsonPrimitive("-")
                                }
                                JsonObject(statMap)
                            }
                        JsonObject(teamMap.toMutableMap().apply { put("statistics", JsonArray(statistics)) })
                    }
                root["boxscore"] = JsonObject(boxscore.toMutableMap().apply { put("teams", JsonArray(teams)) })
            }

        val yards = withRatioNumbers.teamStats.first { it.name == "totalYards" }
        assertEquals("35/56", yards.away)
        assertNull(yards.awayValue)
        assertNull(yards.homeValue)
    }

    fun ratioShapedAndClockShapedStatsAreKeptVerbatim() {
        val detail = parse("nfl-game-401873066.json")
        val rows = detail.teamStats.associateBy { it.name }

        assertEquals(
            listOf(
                "firstDowns",
                "totalYards",
                "netPassingYards",
                "rushingYards",
                "turnovers",
                "thirdDownEff",
                "possessionTime",
            ),
            detail.teamStats.map { it.name },
        )
        // A ratio is not averaged and a game clock is not turned into seconds.
        assertEquals("1-11", rows.getValue("thirdDownEff").away)
        assertEquals("8-14", rows.getValue("thirdDownEff").home)
        assertEquals("22:14", rows.getValue("possessionTime").away)
        assertEquals("37:46", rows.getValue("possessionTime").home)
        assertEquals("167", rows.getValue("totalYards").away)
        assertEquals("354", rows.getValue("totalYards").home)
    }

    @Test
    fun aStatMissingFromOneSideIsBlankOnThatSide() {
        val withoutAwayRushing =
            mutate("nfl-game-401873066.json") { root ->
                val boxscore = root.getValue("boxscore").jsonObject
                val teams =
                    boxscore.getValue("teams").jsonArray.map { team ->
                        val map = team.jsonObject
                        if (map.getValue("homeAway").jsonPrimitive.content != "away") {
                            JsonObject(map)
                        } else {
                            JsonObject(
                                map.toMutableMap().apply {
                                    put(
                                        "statistics",
                                        JsonArray(
                                            map.getValue("statistics").jsonArray.filterNot { stat ->
                                                stat.jsonObject["name"]?.jsonPrimitive?.content == "rushingYards"
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                    }
                root["boxscore"] =
                    JsonObject(
                        boxscore.toMutableMap().apply { put("teams", JsonArray(teams)) },
                    )
            }

        val rushing = withoutAwayRushing.teamStats.first { it.name == "rushingYards" }

        assertNull("the away side was omitted, so it must not be zero-filled", rushing.away)
        assertEquals("167", rushing.home)
    }

    @Test
    fun aClubWithNoLeadersKeepsItsEntryAndStatesNoCategories() {
        val withoutNoLeaders =
            mutate("nfl-game-401872923.json") { root ->
                val leaders =
                    root.getValue("leaders").jsonArray.map { team ->
                        val map = team.jsonObject
                        if (map
                                .getValue("team")
                                .jsonObject
                                .getValue("abbreviation")
                                .jsonPrimitive.content != "NO"
                        ) {
                            JsonObject(map)
                        } else {
                            JsonObject(map.toMutableMap().apply { put("leaders", JsonArray(emptyList())) })
                        }
                    }
                root["leaders"] = JsonArray(leaders)
            }

        val no = withoutNoLeaders.leaders.first { it.teamAbbrev == "NO" }

        assertTrue("the club is still named by the payload", no.categories.isEmpty())
        assertTrue(
            "the other club keeps its categories",
            withoutNoLeaders.leaders
                .first { it.teamAbbrev == "DET" }
                .categories
                .isNotEmpty(),
        )
    }

    @Test
    fun aCraftedLivePayloadCarriesThePeriodTheClockAndTheLiveScores() {
        val detail = parseJson(craftedLive)

        val status = detail.status
        assertTrue("the crafted payload must be live, got $status", status is NflGameStatus.Live)
        status as NflGameStatus.Live
        assertEquals(3, status.period)
        assertEquals("14:12", status.clock)
        assertEquals(17, detail.home.score)
        assertEquals(10, detail.away.score)
        assertEquals(
            1,
            detail.scoring
                .single()
                .plays.size,
        )
        assertEquals(listOf(0, 3, 7, 0), detail.away.quarterScores.map { it.points })
        assertEquals(listOf(7, 3, 7, 0), detail.home.quarterScores.map { it.points })
    }

    @Test
    fun aCraftedScheduledPayloadCarriesTheKickoffAndNoBodySections() {
        val detail = parseJson(craftedScheduled)

        val status = detail.status
        assertTrue("the crafted payload must be scheduled, got $status", status is NflGameStatus.Scheduled)
        status as NflGameStatus.Scheduled
        assertEquals(Instant.parse("2026-11-26T01:00:00Z"), status.startTimeUtc)
        assertNull("a scheduled game states no score", detail.home.score)
        assertNull(detail.away.score)
        assertTrue("there is no scoring before kickoff", detail.scoring.isEmpty())
        assertTrue("there are no quarter scores before kickoff", detail.away.quarterScores.isEmpty())
        assertTrue("there are no team stats before kickoff", detail.teamStats.isEmpty())
        assertTrue("there are no leaders before kickoff", detail.leaders.isEmpty())
    }

    private fun parse(name: String) = parseJson(Fixtures.nflGame(name))

    private fun parseJson(json: String) =
        when (val result = NflSummaryAdapter.parse(json)) {
            is ParseResult.Success -> result.value
            is ParseResult.Failure -> error("parse failed: ${result.reason}")
        }

    private fun mutate(
        name: String,
        change: (MutableMap<String, JsonElement>) -> Unit,
    ) = parseJson(mutateJson(name, change))

    private fun mutateJson(
        name: String,
        change: (MutableMap<String, JsonElement>) -> Unit,
    ): String {
        val root = Json.parseToJsonElement(Fixtures.nflGame(name)).jsonObject.toMutableMap()
        change(root)
        return Json.encodeToString(JsonElement.serializer(), JsonObject(root))
    }

    /**
     * Crafted, not captured: there was no NFL game in progress or scheduled at capture time. The marker records that
     * provenance in the payload itself.
     */
    private val craftedLive =
        """
        {
          "_crafted": "Synthetic fixture, not a capture: no NFL game was in progress on 2026-11-25.",
          "header": {
            "competitions": [{
              "date": "2026-11-26T01:00Z",
              "status": {
                "period": 3,
                "displayClock": "14:12",
                "type": {
                  "name": "STATUS_IN_PROGRESS",
                  "state": "in",
                  "completed": false,
                  "detail": "14:12 - 3rd Quarter"
                }
              },
              "competitors": [
                {
                  "homeAway": "home",
                  "score": "17",
                  "team": {"id": "14", "abbreviation": "LAR", "displayName": "Los Angeles Rams"},
                  "linescores": [
                    {"displayValue": "7"},
                    {"displayValue": "3"},
                    {"displayValue": "7"},
                    {"displayValue": "0"}
                  ]
                },
                {
                  "homeAway": "away",
                  "score": "10",
                  "team": {"id": "9", "abbreviation": "GB", "displayName": "Green Bay Packers"},
                  "linescores": [
                    {"displayValue": "0"},
                    {"displayValue": "3"},
                    {"displayValue": "7"},
                    {"displayValue": "0"}
                  ]
                }
              ]
            }]
          },
          "scoringPlays": [{
            "text": "Kyren Williams 7 Yd Rush (Brandon McManus Kick)",
            "awayScore": 10,
            "homeScore": 17,
            "period": {"number": 3},
            "clock": {"displayValue": "14:12"},
            "team": {"id": "14", "abbreviation": "LAR"}
          }]
        }
        """.trimIndent()

    /** Crafted, not captured: a scheduled game is synthetic here, as the brief says it must be. */
    private val craftedScheduled =
        """
        {
          "_crafted": "Synthetic fixture, not a capture: no NFL game was scheduled on 2026-11-25.",
          "header": {
            "competitions": [{
              "date": "2026-11-26T01:00Z",
              "status": {
                "type": {
                  "name": "STATUS_SCHEDULED",
                  "state": "pre",
                  "completed": false,
                  "detail": "Thu, November 26th at 8:00 PM EST"
                }
              },
              "competitors": [
                {
                  "homeAway": "home",
                  "team": {"id": "14", "abbreviation": "LAR", "displayName": "Los Angeles Rams"}
                },
                {
                  "homeAway": "away",
                  "team": {"id": "9", "abbreviation": "GB", "displayName": "Green Bay Packers"}
                }
              ]
            }]
          }
        }
        """.trimIndent()
}
