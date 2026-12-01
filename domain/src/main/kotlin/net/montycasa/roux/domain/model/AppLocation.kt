package net.montycasa.roux.domain.model

/**
 * Where the reader was standing when the app last left the foreground.
 *
 * [tab] and [route] are route strings rather than an enum the store would have to keep in step with a page: the
 * host is the only place that knows which destinations this build actually offers. A stored tab this build does not
 * know is not a location it can open, so the store reads the whole record as absent rather than guessing a page.
 */
data class AppLocation(
    val leagueId: String,
    val tab: String,
    val route: String? = null,
) {
    companion object {
        /** The top-level destinations this build has. A tab outside this set is a record it cannot honour. */
        val tabs: Set<String> = setOf("scores", "standings", "teams")
    }
}
