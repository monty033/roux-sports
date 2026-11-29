@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.montycasa.roux.ui.reach.primaryControl
import net.montycasa.roux.ui.theme.Roux

private val CHIP_SHAPE = RoundedCornerShape(12.dp)

/**
 * The screen's main choice, drawn as filled chips: the row a page offers when there are two or three of something.
 *
 * Hockey's conference strip is the reference — 56 dp chips with a 12 dp corner, the filled accent when chosen — and it
 * is a different control from [SubNavigationRow], which is the *second* choice on the same page and is drawn outlined.
 * Keeping them apart matters: a page that draws its main choice as the sub-nav reads as though it has no main choice
 * at all.
 */
@Composable
internal fun <T> TabChips(
    entries: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    tagPrefix: String,
    modifier: Modifier = Modifier,
    label: @Composable (T) -> String,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .heightIn(min = 56.dp)
            .selectableGroup()
            .primaryControl(tagPrefix, frequent = true)
            .testTag(tagPrefix),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        entries.forEach { entry ->
            val chosen = entry == selected
            Surface(
                color = if (chosen) Roux.accents.fill else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (chosen) Roux.accents.onFill else MaterialTheme.colorScheme.onSurfaceVariant,
                shape = CHIP_SHAPE,
                border = BorderStroke(1.dp, if (chosen) Roux.accents.fill else MaterialTheme.colorScheme.outline),
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .selectable(chosen, role = Role.Tab, onClick = { onSelect(entry) })
                        .testTag("$tagPrefix.$entry"),
            ) {
                Column(
                    Modifier.padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        label(entry),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
