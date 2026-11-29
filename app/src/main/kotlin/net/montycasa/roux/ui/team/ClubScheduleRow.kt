@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.team

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.montycasa.roux.domain.model.TeamRef
import net.montycasa.roux.ui.detail.TeamLogo

/**
 * One schedule row's anatomy, shared by the two leagues.
 *
 * The accent marks what happens next and the standing-relevant value (points, "Next", the selected tab). A completed
 * result is not accented.
 *
 * The geometry is hockey's: a 72-odd dp label column, a 32 dp crest, and the matchup in `bodyLarge` `Medium`. The
 * wording and the trailing content stay the caller's, so each league still says what its feed gives it.
 */
@Composable
fun ClubScheduleRow(
    label: String,
    labelWidth: Dp,
    team: TeamRef?,
    matchup: String,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    tag: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
                .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.width(labelWidth),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (team != null) {
            Box(Modifier.then(if (tag != null) Modifier.testTag("$tag.crest") else Modifier)) {
                TeamLogo(team = team, crestSize = CREST_SIZE, imageTag = tag?.let { "$tag.logo" } ?: "detail.logo.${team.abbrev}")
            }
            Spacer(Modifier.width(12.dp))
        }
        Text(
            matchup,
            modifier =
                Modifier
                    .weight(1f)
                    .then(if (tag != null) Modifier.testTag("$tag.name") else Modifier),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        trailing()
    }
}

private val CREST_SIZE = 32.dp
