package net.montycasa.roux.data.net

import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.discardRemaining
import io.ktor.client.statement.readRawBytes
import okio.IOException

/**
 * Centralises ESPN URL and path knowledge: this is the only production file that may build an ESPN URL.
 *
 * Dates are ISO `YYYY-MM-DD` strings at the boundary and compact `YYYYMMDD` in the query, which is the form ESPN's
 * scoreboard takes. They are validated rather than interpolated blindly, so anything that is not a date - "now", a
 * timestamp, an already-compact date - throws having built nothing.
 *
 * Responses stay unparsed because the raw-response cache writes what the server sent; parsing belongs to the
 * adapters. The caller owns [client], which should come from [EspnHttpClientFactory]: it owns the host allowlist, so
 * a [baseUrl] naming any other host fails there rather than being contacted.
 */
class EspnApi(
    private val client: HttpClient,
    private val baseUrl: String = "https://${EspnHttpClientFactory.DATA_HOST}",
) {
    /** The NFL scoreboard for one day, given as ISO `YYYY-MM-DD`. */
    suspend fun scoreboard(date: String): ApiResult {
        require(ISO_DATE.matches(date)) { "ESPN dates are ISO YYYY-MM-DD, got '$date'" }
        return get("/apis/site/v2/sports/football/nfl/scoreboard?dates=${date.replace("-", "")}")
    }

    /**
     * The NFL scoreboard for the current week, with no day asked for.
     *
     * This is the calendar carrier: every scoreboard payload repeats `leagues[0].calendar`, and this one is the
     * current week's own games as well, so a caller that needs the calendar for the current week gets that week in
     * the same request rather than paying for a second one to read the ranges from.
     */
    suspend fun currentScoreboard(): ApiResult = get("/apis/site/v2/sports/football/nfl/scoreboard")

    /**
     * The NFL scoreboard for one whole week of one season type.
     *
     * [seasonType] is 1 (preseason), 2 (regular season) or 3 (postseason) - the calendar group's `value`, so the
     * off season (4) has no week scoreboard to ask for. [week] is the calendar entry's `value` inside that season
     * type, not the number in its label: "Preseason Week 1" is week 2. Both are validated rather than interpolated
     * blindly, so an out-of-range value builds no request.
     */
    suspend fun weekScoreboard(
        seasonType: Int,
        week: Int,
    ): ApiResult {
        require(seasonType in 1..3) { "ESPN season types are 1, 2 or 3, got $seasonType" }
        require(week >= 1) { "ESPN weeks are positive, got $week" }
        return get("/apis/site/v2/sports/football/nfl/scoreboard?seasontype=$seasonType&week=$week")
    }

    /**
     * The NFL standings: two conference tables, or - when [group] names one - that conference's four divisions.
     *
     * The group ids are not the conference numbering they resemble: the AFC answers **8** and the NFC **7**, while 9
     * answers the conference level with no rows at all. `docs/nfl-sources.md` records the probe that found this.
     */
    suspend fun standings(group: Int? = null): ApiResult =
        get(
            if (group == null) {
                "/apis/v2/sports/football/nfl/standings"
            } else {
                "/apis/v2/sports/football/nfl/standings?level=3&group=$group"
            },
        )

    /**
     * The NFL clubs, all thirty-two in one payload.
     *
     * The feed states no division here and a `limit` parameter changes nothing, so neither is sent; the division
     * grouping comes from [standings].
     */
    suspend fun teams(): ApiResult = get("/apis/site/v2/sports/football/nfl/teams")

    /**
     * One club's season. The feed keys a club by its lowercase abbreviation here, not by the numeric id it uses
     * elsewhere, so the caller passes the abbreviation it already holds.
     */
    suspend fun teamSchedule(abbreviation: String): ApiResult =
        get("/apis/site/v2/sports/football/nfl/teams/${abbreviation.lowercase()}/schedule")

    /**
     * One club's current roster.
     *
     * `enable=roster` is not optional: without it the feed answers 200 with an empty `athletes` list, which is a
     * different statement from "this club has no players". The parameter is part of the request, not a caller choice.
     *
     * The path is the club's own, not `/roster`. Asking for `/teams/buf/roster` also answers 200, and it is not this
     * payload: that one carries a `coach`, a season block and a grouped athlete list of six entries where the club
     * payload carries the seventy-two players the captured fixtures hold. A roster a tenth of the size would look
     * like a thin roster rather than a wrong request.
     */
    suspend fun teamRoster(abbreviation: String): ApiResult =
        get("/apis/site/v2/sports/football/nfl/teams/${abbreviation.lowercase()}?enable=roster")

    /**
     * One club's season statistics.
     *
     * The captured payload is about 88 KB and carries eleven categories with 167 stat entries in total, in the same
     * shape for every club. Each entry's `displayValue` is a non-blank string; its numeric `value` is absent on eleven
     * compound entries (`CMP-ATT`, `SYL`, `F-L`, `G-ATT`, …), and `perGameDisplayValue` is present on 97 of the 167.
     * The adapter renders `displayValue` and keeps the other two optional.
     *
     * `results.opponent` repeats the categories as opponent-allowed values and is not part of this call's reading.
     */
    suspend fun teamStatistics(abbreviation: String): ApiResult =
        get("/apis/site/v2/sports/football/nfl/teams/${abbreviation.lowercase()}/statistics")

    /**
     * One football game's summary.
     *
     * The event id is the only identity the detail route carries, and it is validated rather than interpolated blindly
     * so a malformed route cannot build a different request. The query parameter is part of the request, not a caller
     * choice: this endpoint names its game as `?event=`.
     */
    suspend fun gameSummary(eventId: String): ApiResult {
        require(EVENT_ID.matches(eventId)) { "ESPN event ids are non-empty tokens, got '$eventId'" }
        return get("/apis/site/v2/sports/football/nfl/summary?event=$eventId")
    }

    /**
     * One football player's profile.
     *
     * This is the common v3 athlete path, not the site v2 one: `/apis/site/v2/.../athletes/{id}` answers 404. The host
     * is the same authorized data host, and the athlete id is validated so a malformed route cannot request another
     * path.
     */
    suspend fun playerProfile(playerId: String): ApiResult {
        require(EVENT_ID.matches(playerId)) { "ESPN athlete ids are non-empty tokens, got '$playerId'" }
        return get("/apis/common/v3/sports/football/nfl/athletes/$playerId")
    }

    /** One football player's game log, under the same player path and the same validation as [playerProfile]. */
    suspend fun playerGameLog(playerId: String): ApiResult {
        require(EVENT_ID.matches(playerId)) { "ESPN athlete ids are non-empty tokens, got '$playerId'" }
        return get("/apis/common/v3/sports/football/nfl/athletes/$playerId/gamelog")
    }

    private suspend fun get(path: String): ApiResult =
        try {
            // prepareGet/execute rather than client.get: client.get buffers the whole body and
            // releases the connection before returning, so a large 5xx payload would be held in
            // memory twice for nothing. The streaming form lets a non-2xx body be discarded without
            // ever being materialised.
            client.prepareGet("${baseUrl.trimEnd('/')}$path").execute { response ->
                if (response.status.value in 200..299) {
                    ApiResult.Success(response.readRawBytes())
                } else {
                    // A failure while discarding must not change the outcome: the status is the
                    // answer, and letting it reach the outer handler would report a server error as
                    // a dead network.
                    try {
                        response.discardRemaining()
                    } catch (_: IOException) {
                        // The status still stands.
                    }
                    ApiResult.HttpError(response.status.value)
                }
            }
            // EspnHostNotAllowedException must propagate: a bug or attack must not become an
            // offline result hidden behind an endless network retry loop.
            // RateLimited must propagate: its retry delay is needed by the poller and
            // would be lost if collapsed into HttpError(429).
        } catch (_: IOException) {
            // Okio's JVM alias is java.io.IOException, including Ktor connect/socket failures.
            ApiResult.NetworkError
        }

    private companion object {
        val ISO_DATE = Regex("""\d{4}-\d{2}-\d{2}""")
        val EVENT_ID = Regex("[A-Za-z0-9._-]{1,64}")
    }
}
