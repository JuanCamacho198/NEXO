package com.nexo.ui.components.atoms

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

const val SKELETON_DELAY_MILLIS = 400L

fun skeletonVisibility(
    loading: Boolean,
    delayMillis: Long = SKELETON_DELAY_MILLIS,
): Flow<Boolean> =
    flow {
        emit(false)
        if (loading) {
            delay(delayMillis)
            emit(true)
        }
    }

/**
 * Reserves [placeholderHeight] of empty space for the first [SKELETON_DELAY_MILLIS] and only
 * then swaps in [skeleton], so data that is already local never flashes a placeholder.
 * TalkBack hears a single [loadingDescription] for the whole region instead of the blocks.
 */
@Composable
fun DelayedSkeleton(
    placeholderHeight: Dp,
    loadingDescription: String,
    modifier: Modifier = Modifier,
    skeleton: @Composable () -> Unit,
) {
    val visible by remember { skeletonVisibility(loading = true) }.collectAsState(initial = false)
    if (visible) {
        Box(modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = loadingDescription }) {
            skeleton()
        }
    } else {
        Spacer(modifier = modifier.fillMaxWidth().height(placeholderHeight))
    }
}
