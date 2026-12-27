package blur.compose

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

// Keep the position while the home page is covered, but never carry a drag or fling
// across a page change, a system gesture or a window focus change.
@Composable
internal fun HomeList(
    state: LazyListState,
    insets: PaddingValues,
    active: Boolean,
    content: LazyListScope.() -> Unit
) {
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(state, active, focused) {
        if (!active || !focused) state.stopScroll(MutatePriority.PreventUserInput)
    }
    BlurPageList(
        insets = insets,
        state = state,
        scrollEnabled = active,
        topGap = BlurLayout.homeTitleTravel + 10.dp,
        bottomGap = 10.dp,
        content = content
    )
}
