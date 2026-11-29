package net.montycasa.roux.data.cache

import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Instant

enum class CacheKind(
    val cap: Int,
    val prefix: String,
) {
    Score(30, "score"),
    Standings(3, "standings"),
    Seasons(1, "seasons"),

    // One entry per club and season. The payload covers a whole season in one response, so a club
    // fan is unlikely to move between many of them; 32 covers every club's current season without
    // letting an old season crowd out the one being read.
    ClubSchedule(32, "club-schedule"),

    // One current roster per club. A roster is small and addressed by club alone, so 32 entries
    // covers every club without letting an old capture displace the one being read.
    ClubRoster(32, "club-roster"),

    // One club-stats entry per league, club and season, so a club's Stats tab has its own cache
    // rather than sharing (or evicting) its roster or schedule entry. Both leagues file here; the
    // league-qualified key is what keeps an NFL club from reading an NHL club's numbers.
    ClubStatistics(32, "club-stats"),

    // One entry per season and game type for the whole league. Two entries cover the season boundary:
    // the one being read and the one before it, so a new season does not evict the table still shown.
    LeagueStats(2, "league-stats"),

    // The league penalties table is its own kind, not a field of the summary: it is a second request with its own
    // freshness and failure, so a penalties refresh can never evict or overwrite the table it is joined onto.
    LeaguePenaltyTable(2, "league-penalties"),

    // One resolved opening night per season. Two entries cover the season boundary: the night being
    // walked now and the one still shown while the next schedule is being published.
    OpeningNight(2, "opening-night"),

    // One entry per player. A club's roster has at most a few dozen players, and a fan who opens several profiles in a
    // session should not evict another club's stats, so the player kind gets its own cap.
    PlayerProfile(32, "player-profile"),

    // One game log per player and season. It is its own kind, not a field of the profile, so a log that fails or is
    // refreshed can never evict or overwrite the profile the other tabs read.
    PlayerGameLog(32, "player-game-log"),

    // One kind per detail endpoint, so a burst of landing pages for a busy night cannot evict the boxscore a
    // fan is reading. The caps are per kind; a shared Detail kind would have made the busiest endpoint the
    // one that decides what survives.
    DetailLanding(20, "detail-landing"),
    DetailBoxscore(20, "detail-boxscore"),
    DetailRightRail(20, "detail-right-rail"),

    // NFL kinds get their own league-qualified prefixes so their eviction budgets never cross the
    // NHL ones. A busy NFL Sunday can evict the oldest NFL day without touching the NHL score a fan
    // is still reading. NflScore mirrors the per-day Score budget; NflWeek holds one entry per week
    // of a season, which a few dozen slots covers.
    NflScore(30, "nfl-score"),
    NflWeek(32, "nfl-week"),

    /** The football table. One entry per request shape: the conference level, and each conference's divisions. */
    NflStandings(33, "nfl-standings"),

    /** The 32 clubs. They change when a club moves, not when a game ends. */
    NflTeams(34, "nfl-teams"),

    /** One club's season, keyed by club. */
    NflSchedule(35, "nfl-schedule"),

    /** One club's current roster, keyed by club and kept separate from that club's season. */
    NflRoster(36, "nfl-roster"),

    /**
     * One football game's summary, keyed by ESPN event id. Its own kind so a game page's refresh cannot evict a
     * club's season or roster, and so the same id can never read an NHL detail entry.
     */
    NflGameDetail(20, "nfl-game-detail"),

    /**
     * One football player's profile, keyed by the league-qualified athlete id. Its own prefix, so an NFL player can
     * never read an NHL player's profile entry even when the two ids have the same digits.
     */
    NflPlayer(32, "nfl-player"),

    /** One football player's game log. Its own kind, so a log refresh cannot evict the profile beside it. */
    NflPlayerGameLog(32, "nfl-gamelog"),
}

data class CacheKey(
    val kind: CacheKind,
    val id: String,
)

// Not a data class: ByteArray equality is identity rather than byte content equality.
class CachedResponse(
    val bytes: ByteArray,
    val fetchedAt: Instant,
    /**
     * A caller-supplied label for the state the body was fetched under, or null when none was
     * recorded. The cache treats it as opaque; a caller that needs a state boundary compares it.
     */
    val state: String? = null,
)

/**
 * A bounded disk cache of raw responses with atomic replacement of complete envelopes.
 *
 * Entries hold the server's bytes unchanged, so an adapter change never invalidates the cache.
 *
 * Eviction is least-recently-USED. Okio's FileSystem exposes no way to set modification times, so
 * recency cannot live in an entry's own mtime; each entry instead has a tiny sibling record holding
 * the clock reading of its last read or write. A read therefore costs one small write, which is
 * cheaper than rewriting the response body and is what stops a frequently viewed, never refreshed
 * entry - a final game detail - from being evicted ahead of one nobody opens.
 */
class ResponseCache(
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val directory: Path,
    private val clock: Clock = Clock.System,
) {
    suspend fun get(key: CacheKey): CachedResponse? {
        val target = pathFor(key)

        val raw =
            try {
                fileSystem.read(target) { readByteArray() }
            } catch (_: IOException) {
                // NOT corruption: the entry could not be read at all - transient I/O, permissions,
                // an unavailable volume. Deleting here would turn a recoverable read failure into
                // permanent loss of an entry that is very likely still intact.
                return null
            }

        val response = decode(raw)
        if (response == null) {
            // A positive corruption verdict: the bytes were read and are not a valid envelope.
            // Remove them so the same damage cannot poison every later read.
            deleteQuietly(target)
            deleteQuietly(accessRecordFor(target))
        } else {
            touch(target)
        }
        return response
    }

    suspend fun put(
        key: CacheKey,
        bytes: ByteArray,
        fetchedAt: Instant,
        state: String? = null,
    ) {
        val target = pathFor(key)
        fileSystem.createDirectories(directory)
        // A sibling is essential: atomicMove cannot guarantee atomicity across filesystems.
        val temp = directory / "${target.name}.${clock.now().toEpochMilliseconds()}.${Random.nextLong()}.tmp"
        try {
            val stateBytes = state?.encodeUtf8()
            fileSystem.write(temp, mustCreate = true) {
                write(MAGIC.toByteArray())
                writeUtf8(fetchedAt.toEpochMilliseconds().toString())
                writeByte('\n'.code)
                // A length prefix rather than a newline-delimited field: the state is opaque to
                // the cache and must not be able to make the envelope itself unparseable.
                writeUtf8((stateBytes?.size ?: 0).toString())
                writeByte('\n'.code)
                if (stateBytes != null) write(stateBytes)
                // Preserve the raw body without decoding or re-encoding: the whole point is
                // that an adapter change never invalidates the cache.
                write(bytes)
            }
            fileSystem.atomicMove(temp, target)
        } finally {
            deleteQuietly(temp)
        }
        touch(target)
        evict(key.kind)
    }

    suspend fun clear() {
        for (path in fileSystem.listOrNull(directory).orEmpty()) {
            fileSystem.delete(path)
        }
    }

    private fun pathFor(key: CacheKey): Path {
        require(ID.matches(key.id)) { "Invalid cache id: '${key.id}'" }
        return directory / "${key.kind.prefix}-${key.id}$ENTRY_SUFFIX"
    }

    private fun accessRecordFor(target: Path): Path = target.parent!! / "${target.name}.access"

    /**
     * Parses a complete envelope, returning null for anything malformed.
     *
     * The body is opaque: it may contain newlines, digits, even the magic string. Only the fixed
     * magic, the newline-terminated timestamp, the newline-terminated state length, and the bytes
     * that follow are interpreted.
     */
    private fun decode(raw: ByteArray): CachedResponse? {
        val magic = MAGIC.toByteArray()
        if (raw.size < magic.size) return null
        for (index in magic.indices) {
            if (raw[index] != magic[index]) return null
        }

        // A Long timestamp needs at most 20 ASCII characters including a sign; the newline must
        // fall inside that window or this is not an envelope this cache wrote.
        val magicEnd = magic.size
        val newlineLimit = minOf(magicEnd + TIMESTAMP_MAX_CHARS + 1, raw.size)
        var newline = magicEnd
        while (newline < newlineLimit && raw[newline] != NEWLINE) newline++
        if (newline >= newlineLimit) return null

        val timestamp = raw.decodeToString(magicEnd, newline)
        if (!TIMESTAMP.matches(timestamp)) return null
        val epochMillis = timestamp.toLongOrNull() ?: return null

        val stateStart = newline + 1
        val stateLengthLimit = minOf(stateStart + STATE_LENGTH_MAX_CHARS + 1, raw.size)
        var stateLengthEnd = stateStart
        while (stateLengthEnd < stateLengthLimit && raw[stateLengthEnd] != NEWLINE) stateLengthEnd++
        if (stateLengthEnd >= stateLengthLimit) return null

        val stateLengthText = raw.decodeToString(stateStart, stateLengthEnd)
        if (!STATE_LENGTH.matches(stateLengthText)) return null
        val stateLength = stateLengthText.toIntOrNull() ?: return null
        val stateStartOffset = stateLengthEnd + 1
        val stateEnd = stateStartOffset + stateLength
        if (stateEnd > raw.size) return null

        return CachedResponse(
            bytes = raw.copyOfRange(stateEnd, raw.size),
            fetchedAt = Instant.fromEpochMilliseconds(epochMillis),
            state = raw.decodeToString(stateStartOffset, stateEnd).ifEmpty { null },
        )
    }

    /**
     * Records "this entry was used now". Best effort: recency must never fail a cache hit, and a
     * failed write must not damage the evidence already there.
     *
     * The stamp is written to a sibling and moved into place, never truncated in place, so a write
     * that fails partway leaves the previous stamp intact. A stamp is also only ever moved forward:
     * a clock that steps backwards must not replace newer evidence with older.
     */
    private fun touch(target: Path) {
        val record = accessRecordFor(target)
        val stamp = clock.now().toEpochMilliseconds()
        try {
            fileSystem.createDirectories(directory)
            val existing = readStamp(record)
            if (existing != null && existing >= stamp) return
            val temp = directory / "${record.name}.$stamp.${Random.nextLong()}.tmp"
            try {
                fileSystem.write(temp, mustCreate = true) { writeUtf8(stamp.toString()) }
                fileSystem.atomicMove(temp, record)
            } finally {
                deleteQuietly(temp)
            }
        } catch (_: IOException) {
            // The previous stamp stands; it was only ever replaced by a move, not by a truncation.
        }
    }

    private fun readStamp(path: Path): Long? =
        try {
            fileSystem.read(path) { readUtf8().toLongOrNull() }
        } catch (_: IOException) {
            null
        }

    /**
     * The later of the access record and the entry's own mtime.
     *
     * Neither timestamp alone is trustworthy: the record can predate a replacement, and the mtime
     * cannot capture a hit because Okio cannot set it. Taking the newer is correct in both
     * directions - an entry is never evicted while a newer piece of evidence says it was used.
     */
    private fun lastUsedAt(target: Path): Long {
        val recorded = readStamp(accessRecordFor(target))
        val modified = fileSystem.metadataOrNull(target)?.lastModifiedAtMillis
        return when {
            recorded != null && modified != null -> maxOf(recorded, modified)
            recorded != null -> recorded
            modified != null -> modified
            else -> Long.MIN_VALUE
        }
    }

    private fun evict(kind: CacheKind) {
        val entries =
            fileSystem
                .list(directory)
                .filter { it.name.startsWith("${kind.prefix}-") && it.name.endsWith(ENTRY_SUFFIX) }
                .map { path -> path to lastUsedAt(path) }
                .sortedWith(compareBy({ it.second }, { it.first.name }))

        for ((path, _) in entries.take((entries.size - kind.cap).coerceAtLeast(0))) {
            fileSystem.delete(path)
            deleteQuietly(accessRecordFor(path))
        }
    }

    private fun deleteQuietly(path: Path) {
        try {
            fileSystem.delete(path)
        } catch (_: IOException) {
            // Cleanup must not turn a miss into a fetch failure or mask the original write error.
        }
    }

    private companion object {
        const val ENTRY_SUFFIX = ".roux"
        const val TIMESTAMP_MAX_CHARS = 20
        const val STATE_LENGTH_MAX_CHARS = 10
        const val NEWLINE = '\n'.code.toByte()
        val MAGIC = "ROUXCACHE2\n".encodeUtf8()
        val ID = Regex("[A-Za-z0-9._-]{1,64}")
        val TIMESTAMP = Regex("-?[0-9]+")
        val STATE_LENGTH = Regex("[0-9]{1,$STATE_LENGTH_MAX_CHARS}")
    }
}
