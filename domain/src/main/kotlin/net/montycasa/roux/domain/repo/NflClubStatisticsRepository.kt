package net.montycasa.roux.domain.repo

import net.montycasa.roux.domain.Loadable
import net.montycasa.roux.domain.model.NflTeamStatistics
import net.montycasa.roux.domain.model.TeamKey

/**
 * Reads one football club's season statistics.
 *
 * The statistics are one payload, so there is one call and one cache entry per league, club and season. That entry is
 * separate from the club's season and its roster: a statistics refresh must never evict or overwrite what the other
 * tabs are reading.
 */
interface NflClubStatisticsRepository {
    suspend fun statistics(club: TeamKey): Loadable<NflTeamStatistics?>
}
