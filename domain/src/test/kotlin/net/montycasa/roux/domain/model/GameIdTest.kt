package net.montycasa.roux.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The ledger key a game is stored under. It is not the display id: the same id string can name a football game and a
 * hockey game, and a ledger row that treated them as one would announce the wrong game's score.
 */
class GameIdTest {
    @Test
    fun hockeyKeepsItsUnprefixedLedgerKey() {
        // The previous build wrote this key. Changing it would orphan every existing row and re-announce a game.
        assertEquals("2025020123", GameId(League.NHL, "2025020123").ledgerKey)
    }

    @Test
    fun footballsLedgerKeyCarriesItsLeague() {
        assertEquals("nfl:401873107", GameId(League.NFL, "401873107").ledgerKey)
    }

    @Test
    fun theSameValueInTwoLeaguesIsTwoLedgerRows() {
        assertNotEquals(
            GameId(League.NHL, "401873107").ledgerKey,
            GameId(League.NFL, "401873107").ledgerKey,
        )
    }

    @Test
    fun aKeyReadBackNamesTheSameGameItWasWrittenFor() {
        for (id in listOf(GameId(League.NHL, "2025020123"), GameId(League.NFL, "401873107"), GameId(League.NFL, "2025020123"))) {
            assertEquals("$id round-trips through its own key", id, GameId.fromKey(id.ledgerKey))
        }
    }

    @Test
    fun aKeyWithNoLeagueIsHockeys() {
        // What every earlier build wrote, into the ledger and into the input of every watch it queued.
        assertEquals(GameId(League.NHL, "2025020123"), GameId.fromKey("2025020123"))
        // A bare football id is not football's: without the prefix it names hockey's namespace, which is the point
        // of the prefix.
        assertEquals(GameId(League.NHL, "401873107"), GameId.fromKey("401873107"))
    }
}
