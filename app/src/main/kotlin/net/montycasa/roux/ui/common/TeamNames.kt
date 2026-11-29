package net.montycasa.roux.ui.common

import net.montycasa.roux.domain.model.League
import net.montycasa.roux.domain.model.TeamRef

/**
 * How a club is written on a page: city first, then the club's own name.
 *
 * The scores feed only carries the nickname (`name.default` is "Flyers"), and the game page has to name a club properly
 * before any endpoint has answered, so the city cannot come from the payload. The league's clubs are stable, so the
 * table is written down once and keyed by the abbreviation the feed does carry.
 *
 * A club missing from this table still renders: [cityAndName] falls back to whatever name the payload supplied, then to
 * the abbreviation, because a misplaced club should look wrong, not blank.
 */
internal object TeamNames {
    private val byAbbrev =
        mapOf(
            "ANA" to ("Anaheim" to "Ducks"),
            "BOS" to ("Boston" to "Bruins"),
            "BUF" to ("Buffalo" to "Sabres"),
            "CGY" to ("Calgary" to "Flames"),
            "CAR" to ("Carolina" to "Hurricanes"),
            "CHI" to ("Chicago" to "Blackhawks"),
            "COL" to ("Colorado" to "Avalanche"),
            "CBJ" to ("Columbus" to "Blue Jackets"),
            "DAL" to ("Dallas" to "Stars"),
            "DET" to ("Detroit" to "Red Wings"),
            "EDM" to ("Edmonton" to "Oilers"),
            "FLA" to ("Florida" to "Panthers"),
            "LAK" to ("Los Angeles" to "Kings"),
            "MIN" to ("Minnesota" to "Wild"),
            "MTL" to ("Montréal" to "Canadiens"),
            "NSH" to ("Nashville" to "Predators"),
            "NJD" to ("New Jersey" to "Devils"),
            "NYI" to ("New York" to "Islanders"),
            "NYR" to ("New York" to "Rangers"),
            "OTT" to ("Ottawa" to "Senators"),
            "PHI" to ("Philadelphia" to "Flyers"),
            "PIT" to ("Pittsburgh" to "Penguins"),
            "SJS" to ("San Jose" to "Sharks"),
            "SEA" to ("Seattle" to "Kraken"),
            "STL" to ("St. Louis" to "Blues"),
            "TBL" to ("Tampa Bay" to "Lightning"),
            "TOR" to ("Toronto" to "Maple Leafs"),
            "UTA" to ("Utah" to "Mammoth"),
            "VAN" to ("Vancouver" to "Canucks"),
            "VGK" to ("Vegas" to "Golden Knights"),
            "WSH" to ("Washington" to "Capitals"),
            "WPG" to ("Winnipeg" to "Jets"),
        )

    /** The city, or null when this club is not one of the league's current 32. */
    fun city(abbrev: String): String? = byAbbrev[abbrev.uppercase()]?.first

    /** The club's own name ("Flyers"), or null for an unrecognised abbreviation. */
    fun nickname(abbrev: String): String? = byAbbrev[abbrev.uppercase()]?.second

    /**
     * The city and club name as the page writes them, falling back to the payload and then the abbreviation.
     *
     * **The table answers only for hockey.** Ten NFL abbreviations also name an NHL club — "BUF" is Buffalo in both,
     * "DET" is Detroit in both, but the clubs are the Sabres and the Lions — so letting the table answer for another
     * league prints a hockey club on a football page. Another league's payload states its own names, and where it does
     * not the abbreviation is the honest answer.
     */
    fun cityAndName(team: TeamRef): Pair<String?, String> {
        if (team.key.league != League.NHL) {
            val full = team.name?.takeIf { it.isNotBlank() }
            val club = team.shortName?.takeIf { it.isNotBlank() } ?: full ?: team.abbrev
            // The place is only known when the feed stated the club on its own: "Buffalo Bills" minus "Bills" is
            // Buffalo. Without that word the full name is printed whole rather than split on a guess.
            val place =
                full
                    ?.takeIf { it != club && it.endsWith(" $club") }
                    ?.removeSuffix(" $club")
                    ?.trim()
                    ?.ifBlank { null }
            return place to club
        }
        return city(team.abbrev) to (nickname(team.abbrev) ?: team.name ?: team.abbrev)
    }

    /**
     * The club in full: the city and its own name, e.g. "Toronto Maple Leafs".
     *
     * The card headers print the nickname alone, which is right for a heading the eye can place. A spoken sentence
     * cannot lean on a heading beside it, so it names the club in full.
     */
    fun fullName(team: TeamRef): String {
        val (city, name) = cityAndName(team)
        return listOfNotNull(city, name).joinToString(" ")
    }
}
