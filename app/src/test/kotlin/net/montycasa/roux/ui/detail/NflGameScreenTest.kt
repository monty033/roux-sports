package net.montycasa.roux.ui.detail

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import net.montycasa.roux.domain.Freshness
import net.montycasa.roux.domain.LoadError
import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.NflGameStatus
import net.montycasa.roux.domain.model.NflPlayerId
import net.montycasa.roux.domain.model.NflPlayerLine
import net.montycasa.roux.domain.model.NflPlayerTable
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId
import java.util.Locale

/**
 * Football's game page: what the hero states, how the four sections read, and the two states that only exist as
 * synthetic fixtures today. The live and scheduled tests say **crafted** because no NFL game was in progress or
 * scheduled when the 25 November corpus was taken; they prove the layout, not a captured feed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NflGameScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private fun show(
        detail: net.montycasa.roux.domain.model.NflGameDetail = NflGameFixtures.finalDetail(),
        game: net.montycasa.roux.domain.model.Game = NflGameFixtures.finalGame(),
        freshness: Freshness = Freshness.Fresh,
        error: LoadError? = null,
        onRetry: () -> Unit = {},
        onPlayerClick: (NflPlayerId) -> Unit = {},
    ) {
        rule.setContent {
            RouxTheme {
                NflGameScreen(
                    game = game,
                    state = NflGameUiState(detail = Loadable(detail, freshness, error)),
                    onBack = {},
                    onRetry = onRetry,
                    onPlayerClick = onPlayerClick,
                    zone = ZoneId.of("America/New_York"),
                    locale = Locale.US,
                )
            }
        }
    }

    @Test
    fun aFinalGameReadsTheFeedsFinalWording() {
        show(detail = NflGameFixtures.finalDetail().copy(status = NflGameStatus.Final("Final")))

        rule.onNodeWithTag("nflGame.status").assertTextEquals("Final")
        rule.onAllNodesWithText("Final/OT").assertCountEquals(0)
    }

    @Test
    fun anOvertimeFinalReadsFinalOt() {
        show()

        rule.onNodeWithTag("nflGame.status").assertTextEquals("Final/OT")
    }

    @Test
    fun theHeroShowsBothClubsTheirScoresAndTheFeedsRecords() {
        show()

        rule.onNodeWithTag("nflGame.hero.away.city").assertTextEquals("NEW ORLEANS")
        rule.onNodeWithTag("nflGame.hero.away.name").assertTextEquals("Saints")
        rule.onNodeWithTag("nflGame.hero.home.city").assertTextEquals("DETROIT")
        rule.onNodeWithTag("nflGame.hero.home.name").assertTextEquals("Lions")
        rule.onNodeWithTag("nflGame.hero.away.score").assertTextEquals("30")
        rule.onNodeWithTag("nflGame.hero.home.score").assertTextEquals("31")
        rule.onNodeWithTag("nflGame.hero.away.record").assertTextEquals("0-1")
        rule.onNodeWithTag("nflGame.hero.home.record").assertTextEquals("1-0")
    }

    /**
     * The longest full name in the captured football corpus, at the 360 dp reference width, with a record and a
     * two-digit score beside it. Hockey's anatomy gives the place its own line, so the nickname is the only text on
     * the club row and must fit there without wrapping or being cut.
     */
    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp-mdpi")
    fun theLongestCapturedClubNameFitsOnOneLineAtTheReferenceWidth() {
        val longest = "Washington Commanders"
        val detail =
            NflGameFixtures.finalDetail().let { detail ->
                detail.copy(
                    away =
                        detail.away.copy(
                            team = detail.away.team.copy(name = longest, shortName = "Commanders"),
                            record = "17-2",
                            score = 42,
                        ),
                )
            }
        show(detail = detail)

        rule.onNodeWithTag("nflGame.hero.away.city").assertTextEquals("WASHINGTON")
        rule.onNodeWithTag("nflGame.hero.away.name").assertTextEquals("Commanders")
        val layout = textLayout("nflGame.hero.away.name")
        assertEquals("'$longest' wrapped onto ${layout.lineCount} lines", 1, layout.lineCount)
        assertTrue(
            "'${layout.layoutInput.text}' is clipped: line=${layout.getLineRight(0)} " +
                "max=${layout.layoutInput.constraints.maxWidth} size=${layout.size} lines=${layout.lineCount}",
            layout.getLineRight(0) <= layout.layoutInput.constraints.maxWidth,
        )
        rule.onNodeWithTag("nflGame.hero.away.record").assertIsDisplayed()
        rule.onNodeWithTag("nflGame.hero.away.score").assertIsDisplayed()
    }

    private fun textLayout(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    @Test
    fun theHerosRecordSitsBesideTheNameAndTheScoreStaysAtTheTrailingEdge() {
        show()

        val nameBounds = rule.onNodeWithTag("nflGame.hero.away.name").fetchSemanticsNode().boundsInRoot
        val recordBounds = rule.onNodeWithTag("nflGame.hero.away.record").fetchSemanticsNode().boundsInRoot
        val scoreBounds = rule.onNodeWithTag("nflGame.hero.away.score").fetchSemanticsNode().boundsInRoot
        val clubBounds = rule.onNodeWithTag("nflGame.hero.away.club").fetchSemanticsNode().boundsInRoot
        val layout = textLayout("nflGame.hero.away.name")
        val maxGapPx = with(rule.density) { 12.dp.toPx() }

        // The text's own right edge, not the node's: a weighted name expands its box and leaves the record visually
        // adrift even though the two nodes touch.
        val gap = recordBounds.left - (nameBounds.left + layout.getLineRight(0))
        assertTrue("the record must sit beside the name, not at the far edge: gap=$gap px", gap in 0f..maxGapPx)
        assertEquals("the score must stay at the row's trailing edge", clubBounds.right, scoreBounds.right, 1f)
    }

    @Test
    fun aFourQuarterGameDrawsNoOvertimeColumn() {
        show(detail = NflGameFixtures.regulationDetail())

        listOf("1", "2", "3", "4", "T").forEach { label ->
            rule.onNodeWithTag("nflGame.quarter.header.$label").assertExists()
            rule.onNodeWithTag("nflGame.quarter.NO.$label").assertExists()
            rule.onNodeWithTag("nflGame.quarter.DET.$label").assertExists()
        }
        rule.onAllNodesWithTag("nflGame.quarter.header.OT").assertCountEquals(0)
        rule.onNodeWithTag("nflGame.quarter.NO.T").assertTextEquals("30")
        rule.onNodeWithTag("nflGame.quarter.DET.T").assertTextEquals("31")
    }

    @Test
    fun aFiveQuarterGameDrawsTheOvertimeColumn() {
        show(detail = NflGameFixtures.overtimeDetail())

        rule.onNodeWithTag("nflGame.quarter.header.OT").assertExists()
        rule.onNodeWithTag("nflGame.quarter.NO.OT").assertTextEquals("6")
        rule.onNodeWithTag("nflGame.quarter.DET.OT").assertTextEquals("7")
        rule.onNodeWithTag("nflGame.quarter.crest.NO").assertExists()
        rule.onNodeWithTag("nflGame.quarter.crest.DET").assertExists()
    }

    @Test
    fun theHeroOmitsARecordTheFeedDidNotState() {
        val withoutRecords =
            NflGameFixtures.finalDetail().let { detail ->
                detail.copy(
                    away = detail.away.copy(record = null),
                    home = detail.home.copy(record = null),
                )
            }
        show(detail = withoutRecords)

        rule.onAllNodesWithTag("nflGame.hero.away.record").assertCountEquals(0)
        rule.onAllNodesWithTag("nflGame.hero.home.record").assertCountEquals(0)
        // An absent record is not a 0-0 line.
        rule.onAllNodesWithText("0-0").assertCountEquals(0)
    }

    @Test
    fun scoringRowsGroupByQuarterAndCarryTheRunningScore() {
        show()

        listOf(1, 3, 4, 5).forEach { quarter ->
            rule.onNodeWithTag("nflGame.scoring.quarter.$quarter").assertExists()
        }
        rule.onNodeWithTag("nflGame.scoring.quarter.5").assertTextEquals("OT")
        rule.onNodeWithTag("nflGame.scoring.1.0.clock").assertTextEquals("3:39")
        rule.onNodeWithTag("nflGame.scoring.1.0.crest.DET").assertExists()
        rule.onAllNodesWithTag("nflGame.scoring.1.0.club").assertCountEquals(0)
        rule.onNodeWithTag("nflGame.scoring.3.1.crest.NO").assertExists()
        rule.onNodeWithTag("nflGame.scoring.1.0.text").assertTextEquals("Jahmyr Gibbs 1 Yd Rush (Jake Bates Kick)")
        rule.onNodeWithTag("nflGame.scoring.1.0.score").assertTextEquals("0–7")
        // Payload order is kept inside the quarter: 11:14 before 4:27.
        rule.onNodeWithTag("nflGame.scoring.3.0.clock").assertTextEquals("11:14")
        rule.onNodeWithTag("nflGame.scoring.3.1.clock").assertTextEquals("4:27")
    }

    @Test
    fun aScoringCrestIsFortyFourAndItsGutterAddsNoRowHeight() {
        show()

        listOf(Triple(1, 0, "DET"), Triple(3, 1, "NO")).forEach { (quarter, index, abbrev) ->
            val tag = "nflGame.scoring.$quarter.$index"
            val gutter = rule.onNodeWithTag("$tag.crestGutter", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertEquals("gutter $quarter.$index must report zero height", 0f, (gutter.bottom - gutter.top).value, 0.01f)
            val crest = rule.onNodeWithTag("$tag.crest.$abbrev", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertEquals("crest $quarter.$index width", 44f, (crest.right - crest.left).value, 1f)
            assertEquals("crest $quarter.$index height", 44f, (crest.bottom - crest.top).value, 1f)
        }
    }

    @Test
    fun aScoringCrestStaysOnTheFirstSentenceLineWhenTheSentenceWraps() {
        val longText =
            "Amon-Ra St. Brown 4 Yd pass from J. Goff (Jake Bates Kick) after the previous play was reviewed " +
                "and a personal foul was declined"
        val detail =
            NflGameFixtures.finalDetail().let { detail ->
                detail.copy(
                    scoring =
                        detail.scoring.map { quarter ->
                            if (quarter.number != 1) {
                                quarter
                            } else {
                                quarter.copy(plays = quarter.plays.map { it.copy(text = longText) })
                            }
                        },
                )
            }
        show(detail = detail)

        val layout = textLayout("nflGame.scoring.1.0.text")
        assertTrue(
            "the sentence must wrap for this test: text=${layout.layoutInput.text.text}",
            layout.lineCount > 1,
        )
        val text = rule.onNodeWithTag("nflGame.scoring.1.0.text", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val crest = rule.onNodeWithTag("nflGame.scoring.1.0.crest.DET", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val firstLineCentre = text.top.value + (layout.getLineTop(0) + layout.getLineBottom(0)) / (2f * rule.density.density)
        val crestCentre = (crest.top.value + crest.bottom.value) / 2f
        assertEquals(firstLineCentre, crestCentre, 2f)
    }

    @Test
    fun everyStatWithBothNumbersDrawsASplitBarAndAMissingNumberDrawsNone() {
        show()

        // Every row of the seven draws a bar when both clubs state a number, including the two whose numeric field the
        // feed leaves as "-" but whose printed text is a plain number.
        listOf(
            "firstDowns",
            "totalYards",
            "netPassingYards",
            "rushingYards",
            "turnovers",
            "thirdDownEff",
            "possessionTime",
        ).forEach { name ->
            rule.onNodeWithTag("nflGame.stat.$name.bar").assertExists()
        }
    }

    @Test
    fun aStatMissingOneSidesNumberDrawsNoBar() {
        val missingHomeValue =
            NflGameFixtures.finalDetail().copy(
                teamStats =
                    NflGameFixtures.finalDetail().teamStats.map { stat ->
                        if (stat.name == "rushingYards") stat.copy(homeValue = null) else stat
                    },
            )
        show(detail = missingHomeValue)

        rule.onAllNodesWithTag("nflGame.stat.rushingYards.bar").assertCountEquals(0)
    }

    @Test
    fun teamStatsPrintRatioValuesVerbatimAndLeaveAMissingSideBlank() {
        val missingHomeRushing =
            NflGameFixtures.finalDetail().copy(
                teamStats =
                    NflGameFixtures.finalDetail().teamStats.map { stat ->
                        if (stat.name == "rushingYards") stat.copy(home = null) else stat
                    },
            )
        show(detail = missingHomeRushing)

        rule.onNodeWithTag("nflGame.stat.thirdDownEff.away").assertTextEquals("8-17")
        rule.onNodeWithTag("nflGame.stat.thirdDownEff.home").assertTextEquals("5-13")
        rule.onNodeWithTag("nflGame.stat.possessionTime.away").assertTextEquals("31:35")
        rule.onNodeWithTag("nflGame.stat.possessionTime.home").assertTextEquals("36:51")
        rule.onNodeWithTag("nflGame.stat.rushingYards.away").assertTextEquals("91")
        rule.onNodeWithTag("nflGame.stat.rushingYards.home").assertTextEquals("")
    }

    @Test
    fun leadersPrintOneLinePerCategoryWithTheFeedsValue() {
        show()

        rule.onNodeWithTag("nflGame.leaders.DET.club").assertTextEquals("Lions")
        rule.onNodeWithTag("nflGame.leaders.DET.crest").assertExists()
        rule.onNodeWithTag("nflGame.leaders.NO.club").assertTextEquals("Saints")
        rule.onNodeWithTag("nflGame.leaders.DET.passingYards.category").assertTextEquals("Passing Yards")
        rule
            .onNodeWithTag("nflGame.leaders.DET.passingYards.line")
            .assertTextEquals("J. Goff · 26/39, 206 YDS, 2 TD")
        rule
            .onNodeWithTag("nflGame.leaders.NO.passingYards.line")
            .assertTextEquals("T. Shough · 35/56, 410 YDS, 3 TD, 2 INT")
        listOf("passingYards", "rushingYards", "receivingYards", "sacks", "totalTackles").forEach { category ->
            rule.onNodeWithTag("nflGame.leaders.DET.$category").assertExists()
        }
    }

    @Test
    fun thePagerHasThreePagesAndTheStripNamesBothClubs() {
        show()

        rule.onNodeWithTag("nflGame.pager").assertExists()
        rule.onNodeWithTag("detail.tab.strip").assertExists()
        rule.onNodeWithTag("nflGame.page.game").assertExists()
        rule.onNodeWithTag("detail.tab.Game").assertIsSelected()

        swipeToAway()
        rule.onNodeWithTag("detail.tab.NO").assertIsSelected()

        rule.onNodeWithTag("detail.tab.DET").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("nflGame.page.club.DET").assertExists()
        rule.onNodeWithTag("detail.tab.DET").assertIsSelected()
    }

    @Test
    fun aShortSwipeMovesFromGameToTheAwayClubPage() {
        show()

        rule.onNodeWithTag("nflGame.pager").performTouchInput {
            swipeLeft(startX = right - 20f, endX = right - 140f, durationMillis = 100)
        }
        rule.waitForIdle()

        rule.onNodeWithTag("nflGame.page.club.NO").assertExists()
        rule.onNodeWithTag("nflGame.players.NO").assertExists()
    }

    @Test
    fun aSwipeThatStartsOnAPlayerNameTurnsThePage() {
        // The name column is frozen while the numbers scroll, so a drag across a name belongs to the pager. If this
        // ever fails, the table has swallowed the gesture and the club pages stop turning from the rows.
        show()
        swipeToAway()

        rule.onNodeWithTag("nflGame.pager").performTouchInput {
            // 80 dp in from the pager's left edge is inside the name column, which never scrolls.
            swipeLeft(startX = left + 80f, endX = left - 40f, durationMillis = 100)
        }
        rule.waitForIdle()

        rule.onNodeWithTag("nflGame.page.club.DET").assertExists()
    }

    @Test
    fun aClubPageNamesTheClubOnceSoTheHeroDropsThePlace() {
        // The card says "Saints Player Stats" and the pill says Saints, so the city above the score would be the third
        // naming of the same club on one screen.
        show()
        rule.onNodeWithTag("nflGame.hero.away.city").assertExists()

        swipeToAway()

        rule.onNodeWithTag("nflGame.page.club.NO").assertExists()
        rule.onAllNodesWithTag("nflGame.hero.away.city").assertCountEquals(0)
        rule.onAllNodesWithTag("nflGame.hero.home.city").assertCountEquals(0)
        rule.onNodeWithTag("nflGame.hero.away.name").assertTextEquals("Saints")
    }

    @Test
    fun theComparisonCardIsCalledGameStatsAndSitsAboveTheScoringSummary() {
        // Hockey calls this card "Game stats" and puts it before the summary; football named it "Team stats" and put it
        // after, so a reader who learned one page had the other backwards.
        show()

        rule.onNodeWithText("GAME STATS").assertExists()
        rule.onAllNodesWithText("TEAM STATS").assertCountEquals(0)
        val stats = rule.onNodeWithTag("nflGame.section.stats").getUnclippedBoundsInRoot()
        val summary = rule.onNodeWithTag("nflGame.section.scoring").getUnclippedBoundsInRoot()
        assertTrue("game stats should sit above the scoring summary", stats.top < summary.top)
    }

    @Test
    fun theGameInfoCardStatesTheVenueAndCarriesTheNationalNetworkFirst() {
        show(detail = NflGameFixtures.finalDetailWithInfo())

        rule.onNodeWithTag("nflGame.section.info").assertExists()
        rule.onNodeWithText("Venue").assertExists()
        rule.onNodeWithText("Ford Field · Detroit").assertExists()
        // National first, then the local listing: the order is the feed's market, not payload order.
        rule.onNodeWithText("Prime Video · FOX").assertExists()
    }

    @Test
    fun aGameWithNoVenueAndNoCarrierDrawsNoGameInfoCard() {
        // A finished game's payload carries neither, so the card would be an empty frame claiming a game nobody aired.
        show()

        rule.onAllNodesWithTag("nflGame.section.info").assertCountEquals(0)
    }

    @Test
    fun aLeaderCrestIsTwentySixPointsLikeHockeys() {
        show()

        val crest = rule.onNodeWithTag("nflGame.leaders.NO.crest").getUnclippedBoundsInRoot()
        assertEquals(26f, (crest.bottom - crest.top).value, 0.5f)
    }

    @Test
    fun eachClubPageShowsOnlyItsOwnPlayerTables() {
        show()

        swipeToAway()
        rule
            .onNodeWithTag("nflGame.players.NO.passing.row.0.name", useUnmergedTree = true)
            .assertTextEquals("T. Shough")
        rule.onAllNodesWithTag("nflGame.players.DET").assertCountEquals(0)
        rule.onAllNodesWithText("J. Goff").assertCountEquals(0)

        rule.onNodeWithTag("detail.tab.DET").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("nflGame.page.club.DET").assertExists()
        rule
            .onNodeWithTag("nflGame.players.DET.passing.row.0.name", useUnmergedTree = true)
            .assertTextEquals("J. Goff")
        rule.onAllNodesWithTag("nflGame.players.NO").assertCountEquals(0)
        rule.onAllNodesWithText("T. Shough").assertCountEquals(0)
    }

    @Test
    fun anAthleteRowWithAnIdOpensThePlayerAndARowWithoutOneDoesNot() {
        val table =
            NflPlayerTable(
                category = "passing",
                labels = listOf("C/ATT", "YDS"),
                rows =
                    listOf(
                        NflPlayerLine("4360689", "T. Shough", listOf("35/56", "410")),
                        NflPlayerLine(null, "No Id Player", listOf("1/1", "9")),
                    ),
            )
        val detail =
            NflGameFixtures.finalDetail().let { detail ->
                detail.copy(away = detail.away.copy(playerTables = listOf(table)))
            }
        val opened = mutableListOf<NflPlayerId>()
        show(detail = detail, onPlayerClick = { opened += it })
        swipeToAway()

        rule.onNodeWithTag("nflGame.players.NO.passing.row.0").assertHasClickAction().performClick()
        assertEquals(listOf(NflPlayerId("4360689")), opened)
        rule.onNodeWithTag("nflGame.players.NO.passing.row.1").assertHasNoClickAction()
    }

    @Test
    fun aGameWithNoPlayerTablesStillOpensTheClubPageAndStatesTheAbsence() {
        show(detail = NflGameFixtures.craftedScheduledDetail(), game = NflGameFixtures.scheduledGame())

        swipeToAway("GB")
        rule.onNodeWithTag("nflGame.players.GB").assertExists()
        rule.onNodeWithText("Player stats were not reported for this game.").assertExists()
    }

    @Test
    fun theFirstHeaderRowCarriesTheUppercaseCategoryBesideTheFeedsLabels() {
        show()
        swipeToAway()

        val heading = rule.onNodeWithTag("nflGame.players.NO.passing.heading").getUnclippedBoundsInRoot()
        val label = rule.onNodeWithTag("nflGame.players.NO.passing.header.C/ATT").getUnclippedBoundsInRoot()
        assertEquals("the category is not on the header row", heading.top.value, label.top.value, 1f)
        assertEquals("the category is not on the header row", heading.bottom.value, label.bottom.value, 1f)
        assertTrue(
            "the category must sit in the name column, left of the stat labels",
            heading.right.value <= label.left.value,
        )
        rule.onNodeWithTag("nflGame.players.NO.passing.heading").assertTextEquals("PASSING")
        // One header row, not the category heading above a row of its own.
        rule.onAllNodesWithText("PASSING").assertCountEquals(1)
    }

    @Test
    fun onlyTheStatRowScrollsSoTheNameColumnStaysPinned() {
        show()
        swipeToAway()

        val nameBefore =
            rule
                .onNodeWithTag("nflGame.players.NO.passing.row.0.name", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val valueBefore =
            rule
                .onNodeWithTag("nflGame.players.NO.passing.row.0.value.0", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val statRow = rule.onNodeWithTag("nflGame.players.NO.passing", useUnmergedTree = true)
        // Stay inside the stat row's own travel: asking for more than it can consume lets the pager take the remainder.
        statRow.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(100f, 0f) }
        rule.waitForIdle()

        val nameAfter =
            rule
                .onNodeWithTag("nflGame.players.NO.passing.row.0.name", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val valueAfter =
            rule
                .onNodeWithTag("nflGame.players.NO.passing.row.0.value.0", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        assertEquals("the pinned name moved when the stat row scrolled", nameBefore.left.value, nameAfter.left.value, 0.1f)
        assertEquals("the pinned name moved when the stat row scrolled", nameBefore.top.value, nameAfter.top.value, 0.1f)
        assertTrue("the stat row did not scroll: before=${valueBefore.left} after=${valueAfter.left}", valueAfter.left < valueBefore.left)
    }

    @Test
    fun aFootballRowDrawsTheFeedsHeadshotOrInitialsAndClipsNothing() {
        val passing =
            NflPlayerTable(
                category = "passing",
                labels = listOf("C/ATT", "YDS", "AVG", "TD", "INT", "SACKS", "QBR", "RTG"),
                rows =
                    listOf(
                        NflPlayerLine(
                            athleteId = "4360689",
                            athleteName = "T. Shough",
                            values = listOf("35/56", "410", "7.3", "3", "2", "5-32", "47.6", "87.6"),
                            headshotUrl = "https://a.espncdn.com/i/headshots/nfl/players/full/4360689.png",
                        ),
                        NflPlayerLine(
                            athleteId = "3046779",
                            athleteName = "J. Goff",
                            values = listOf("26/39", "206", "5.3", "2", "0", "1-2", "52.8", "96.7"),
                        ),
                    ),
            )
        val detail =
            NflGameFixtures.finalDetail().let { detail ->
                detail.copy(away = detail.away.copy(playerTables = listOf(passing)))
            }
        show(detail = detail)
        swipeToAway()

        rule.onNodeWithTag("nflGame.players.NO.passing.row.0.mugshot", useUnmergedTree = true).assertExists()
        rule
            .onNodeWithTag("nflGame.players.NO.passing.4360689.mugshot.image", useUnmergedTree = true)
            .assertExists()
        // Artwork cannot load in the test JVM, so the initials stand in until it does.
        rule.onNodeWithText("TS", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("nflGame.players.NO.passing.row.1.mugshot", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("nflGame.players.NO.passing.3046779.mugshot.image", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("JG", useUnmergedTree = true).assertExists()
    }

    @Test
    fun categoryHeadingsReadAsUppercaseWords() {
        assertEquals("PASSING", playerCategoryHeading("passing"))
        assertEquals("KICK RETURNS", playerCategoryHeading("kickReturns"))
        assertEquals("PUNT RETURNS", playerCategoryHeading("puntReturns"))
    }

    @Test
    fun theClubCardStillNamesTheClubAndItsPlayerStats() {
        show()
        swipeToAway()

        rule.onNodeWithText("SAINTS PLAYER STATS").assertExists()
        rule.onNodeWithTag("nflGame.players.NO.passing.heading").assertTextEquals("PASSING")
    }

    @Test
    fun thePagerStillReceivesASwipeFromTheClubPage() {
        show()
        swipeToAway()

        rule.onNodeWithTag("nflGame.pager").performTouchInput {
            swipe(
                start = Offset(right - 20f, top + 40f),
                end = Offset(right - 140f, top + 40f),
                durationMillis = 100,
            )
        }
        rule.waitForIdle()
        rule.onNodeWithTag("nflGame.page.club.DET").assertExists()
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h640dp-mdpi")
    fun thePassingStatRowScrollsAndFitsItsLabels() {
        show()
        swipeToAway()

        assertTrue(
            "the eight-column passing stat row must attach a horizontal scroll",
            hasHorizontalScroll("nflGame.players.NO.passing"),
        )
        val travel = horizontalTravel("nflGame.players.NO.passing")
        assertTrue("the eight-column passing table must scroll, travel=$travel", travel > 0f)
        listOf("C/ATT", "QBR", "RTG", "AVG").forEach { label ->
            val layout = textLayout("nflGame.players.NO.passing.header.$label")
            assertEquals("'$label' wrapped", 1, layout.lineCount)
            assertTrue(
                "'$label' is clipped: line=${layout.getLineRight(0)} max=${layout.layoutInput.constraints.maxWidth}",
                layout.getLineRight(0) <= layout.layoutInput.constraints.maxWidth,
            )
        }
    }

    private fun swipeToAway(abbreviation: String = "NO") {
        rule.onNodeWithTag("nflGame.pager").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithTag("nflGame.page.club.$abbreviation").assertExists()
    }

    private fun hasHorizontalScroll(tag: String): Boolean =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null

    private fun horizontalTravel(tag: String): Float =
        rule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
            ?.maxValue
            ?.invoke() ?: 0f

    @Test
    fun aCraftedLiveGameShowsItsQuarterAndClockAndLiveScores() {
        // Crafted, not captured: no NFL game was in progress on 25 November 2026. This proves the layout only.
        show(detail = NflGameFixtures.craftedLiveDetail(), game = NflGameFixtures.liveGame())

        rule.onNodeWithTag("nflGame.status").assertTextEquals("Q3 14:12")
        rule.onNodeWithTag("nflGame.hero.away.score").assertTextEquals("10")
        rule.onNodeWithTag("nflGame.hero.home.score").assertTextEquals("17")
        rule.onNodeWithTag("nflGame.section.scoring").assertIsDisplayed()
    }

    @Test
    fun aCraftedScheduledGameShowsTheKickoffAndNoBodySections() {
        // Crafted, not captured: no NFL game was scheduled on 25 November 2026. This proves the layout only.
        show(detail = NflGameFixtures.craftedScheduledDetail(), game = NflGameFixtures.scheduledGame())

        rule.onNodeWithTag("nflGame.status").assertTextEquals("Thu, Nov 19 · 8:15 PM")
        rule.onAllNodesWithTag("nflGame.hero.away.score").assertCountEquals(0)
        rule.onAllNodesWithTag("nflGame.section.quarter").assertCountEquals(0)
        rule.onAllNodesWithTag("nflGame.quarter.table").assertCountEquals(0)
        rule.onAllNodesWithTag("nflGame.section.scoring").assertCountEquals(0)
        rule.onAllNodesWithTag("nflGame.section.stats").assertCountEquals(0)
        rule.onAllNodesWithTag("nflGame.section.leaders").assertCountEquals(0)
    }

    @Test
    fun aFailedGameOffersTheSharedRetry() {
        rule.setContent {
            RouxTheme {
                NflGameScreen(
                    game = NflGameFixtures.finalGame(),
                    state = NflGameUiState(detail = Loadable(null, Freshness.Missing, LoadError.Network)),
                    onBack = {},
                    onRetry = {},
                    zone = ZoneId.of("America/New_York"),
                    locale = Locale.US,
                )
            }
        }

        rule.onNodeWithTag("nflGame.failure").assertIsDisplayed()
        rule.onNodeWithTag("nflGame.retry").assertExists()
    }

    @Test
    fun aFailedSummaryOffersTheRetry() {
        var retried = 0
        rule.setContent {
            RouxTheme {
                NflGameScreen(
                    game = NflGameFixtures.finalGame(),
                    state = NflGameUiState(detail = Loadable(null, Freshness.Missing, LoadError.Network)),
                    onBack = {},
                    onRetry = { retried++ },
                    zone = ZoneId.of("America/New_York"),
                    locale = Locale.US,
                )
            }
        }

        rule.onNodeWithText("The game could not be loaded.").assertIsDisplayed()
        rule.onNodeWithTag("nflGame.retry").performClick()
        assertEquals(1, retried)
    }

    @Test
    fun aStaleCopySaysItIsTheLastSavedVersion() {
        show(freshness = Freshness.Stale(kotlin.time.Instant.parse("2026-11-25T20:00:00Z")))

        rule.onNodeWithTag("nflGame.stale").assertTextEquals("Showing the last saved version of this game.")
    }
}
