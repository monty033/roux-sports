@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.team

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.montycasa.roux.R
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.ui.detail.TeamLogo
import net.montycasa.roux.ui.reach.reachTarget
import net.montycasa.roux.ui.theme.Roux

/**
 * One club's header, for both leagues: the back row, the card, the crest, the record and the places.
 *
 * The accent marks what happens next and the standing-relevant value (points, "Next", the selected tab). A completed
 * result is not accented.
 *
 * The geometry is hockey's, because that page is the reference: a 56 dp crest, a `headlineSmall` title, the record in
 * `bodyMedium` `Medium`, and the detail that follows it in [Roux.accents.signature]. [places] is empty for a sport with
 * no standing places, and [placeholder] stands in for the record line while a caller has none to state yet.
 */
@Composable
fun ClubHeader(
    team: TeamRef,
    name: String,
    record: String,
    detail: String?,
    places: List<String>,
    onBack: () -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier,
    navTitle: String? = null,
    imageTag: String? = null,
    placeholder: (@Composable () -> Unit)? = null,
) {
    val backDescription = stringResource(R.string.nfl_team_back)
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack)
                    .testTag("$tagPrefix.back")
                    .reachTarget("$tagPrefix.back")
                    .semantics { contentDescription = backDescription },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "‹",
                    style = MaterialTheme.typography.headlineSmall,
                    // Outside a Surface the default content colour is black, which is invisible on the dark theme: the
                    // row sits on the page background, so it says so.
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
            if (navTitle != null) {
                Text(
                    navTitle,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(48.dp))
        }
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .testTag("$tagPrefix.header"),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.testTag("$tagPrefix.crest")) {
                        TeamLogo(team = team, crestSize = CREST_SIZE, imageTag = imageTag ?: "detail.logo.${team.abbrev}")
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            name,
                            modifier = Modifier.testTag("$tagPrefix.name"),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (record.isBlank() && placeholder != null) {
                            placeholder()
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (record.isNotBlank()) {
                                    Text(
                                        record,
                                        modifier = Modifier.testTag("$tagPrefix.record"),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (detail != null) {
                                    Text(
                                        detail,
                                        modifier = Modifier.testTag("$tagPrefix.points"),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Roux.accents.signature,
                                    )
                                }
                            }
                        }
                    }
                }
                if (places.any { it.isNotBlank() }) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                    ) {
                        places.forEachIndexed { index, place ->
                            // A blank entry keeps its position so an omitted place does not shift the tags of the ones
                            // that follow: division, conference and league keep their own names.
                            if (place.isNotBlank()) {
                                val suffix = PLACE_TAGS.getOrElse(index) { index.toString() }
                                Text(
                                    place,
                                    modifier = Modifier.testTag("$tagPrefix.place.$suffix"),
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private val CREST_SIZE = 56.dp

private val PLACE_TAGS = listOf("division", "conference", "league")
