package net.montycasa.roux.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamKey
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.ui.common.CrestArtwork
import net.montycasa.roux.ui.scores.CREST_TAG
import net.montycasa.roux.ui.scores.LOGO_TAG
import net.montycasa.roux.ui.scores.LocalTeamLogoArtwork
import net.montycasa.roux.ui.theme.RouxTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import net.montycasa.roux.ui.detail.TeamLogo as DetailTeamLogo
import net.montycasa.roux.ui.scores.TeamLogo as ScoresTeamLogo

/**
 * Football's club artwork is drawn smaller than hockey's inside the same slot.
 *
 * Measured across every club, hockey's marks fill a median 0.22 of a 44 dp slot's area and football's 0.40, so football
 * is drawn at sqrt(0.22 / 0.40) ≈ 0.74 and hockey stays at 1. These tests read the image node's rendered bounds, not the
 * constant, so deleting the scale from either [TeamLogo][DetailTeamLogo] path fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rUS-w411dp-h923dp-mdpi")
class CrestArtworkScaleTest {
    @get:Rule
    val rule = createComposeRule()

    private val slot = 44.dp

    private val hockey =
        TeamRef(
            TeamKey(League.NHL, "BOS"),
            logoUrl = "https://assets.nhle.com/logos/nhl/svg/BOS_light.svg",
        )

    private val football =
        TeamRef(
            TeamKey(League.NFL, "PHI"),
            logoUrl = "https://a.espncdn.com/i/teamlogos/nfl/500/phi.png",
        )

    private fun showDetail(team: TeamRef) {
        rule.setContent {
            RouxTheme {
                Box(Modifier.requiredSize(slot).testTag("slot")) {
                    DetailTeamLogo(team = team, crestSize = slot)
                }
            }
        }
    }

    private fun showScores(team: TeamRef) {
        rule.setContent {
            RouxTheme {
                CompositionLocalProvider(LocalTeamLogoArtwork provides true) {
                    Box(Modifier.requiredSize(slot).testTag("slot")) {
                        ScoresTeamLogo(team = team, crestSize = slot)
                    }
                }
            }
        }
    }

    private fun bounds(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot()

    /** The slot and the artwork's centre stay put; only the artwork's size changes. */
    private fun assertArtwork(
        artTag: String,
        expectedDp: Float,
    ) {
        val slotBounds = bounds("slot")
        assertEquals("slot width", 44f, (slotBounds.right - slotBounds.left).value, 0.01f)
        assertEquals("slot height", 44f, (slotBounds.bottom - slotBounds.top).value, 0.01f)

        val art = bounds(artTag)
        assertEquals("$artTag width", expectedDp, (art.right - art.left).value, 0.5f)
        assertEquals("$artTag height", expectedDp, (art.bottom - art.top).value, 0.5f)
        assertEquals(
            "$artTag must stay centred in its slot",
            (slotBounds.left.value + slotBounds.right.value) / 2f,
            (art.left.value + art.right.value) / 2f,
            0.5f,
        )
    }

    @Test
    fun theLeagueScaleItselfIsOneForHockeyAndThreeQuartersForFootball() {
        assertEquals(1f, CrestArtwork.of(League.NHL), 0.0001f)
        assertEquals(0.74f, CrestArtwork.of(League.NFL), 0.0001f)
    }

    @Test
    fun theDetailLogoDrawsHockeyAtTheFullSlot() {
        showDetail(hockey)
        assertArtwork(artTag = "detail.logo.BOS", expectedDp = 44f)
    }

    @Test
    fun theDetailLogoDrawsFootballAtSeventyFourPercentOfTheSlot() {
        showDetail(football)
        assertArtwork(artTag = "detail.logo.PHI", expectedDp = 44f * 0.74f)
    }

    @Test
    fun theScoresLogoDrawsHockeyAtTheFullSlot() {
        showScores(hockey)
        assertArtwork(artTag = LOGO_TAG, expectedDp = 44f)
        // The badge disc is the slot, and it does not shrink with the artwork.
        assertEquals("hockey badge disc width", 44f, (bounds(CREST_TAG).right - bounds(CREST_TAG).left).value, 0.01f)
    }

    @Test
    fun theScoresLogoDrawsFootballAtSeventyFourPercentOfTheSlot() {
        showScores(football)
        assertArtwork(artTag = LOGO_TAG, expectedDp = 44f * 0.74f)
        // The badge disc is the slot, and it does not shrink with the artwork.
        assertEquals("football badge disc width", 44f, (bounds(CREST_TAG).right - bounds(CREST_TAG).left).value, 0.01f)
    }
}
