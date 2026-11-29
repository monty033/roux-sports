@file:Suppress("ktlint:standard:function-naming")

package net.montycasa.roux.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * One failure block: what could not be loaded, and the app's shared retry beneath it.
 *
 * [tagPrefix] names the column for a caller that wants to assert the whole block is present; [retryTag] is the
 * control's own tag, which the reach audit and the page's tests already know.
 */
@Composable
fun LoadFailure(
    message: String,
    onRetry: () -> Unit,
    retryTag: String,
    modifier: Modifier = Modifier,
    isRefreshing: Boolean = false,
    tagPrefix: String? = null,
) {
    Column(
        modifier
            .then(if (tagPrefix != null) Modifier.testTag("$tagPrefix.failure") else Modifier)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        RetryButton(onRetry = onRetry, isRefreshing = isRefreshing, retryTag = retryTag)
    }
}
