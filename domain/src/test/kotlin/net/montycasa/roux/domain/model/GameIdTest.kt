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
}
