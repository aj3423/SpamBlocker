@file:OptIn(ExperimentalMaterial3Api::class)

package spam.blocker.ui.widgets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.SwipeToDismissBoxValue.EndToStart
import androidx.compose.material3.SwipeToDismissBoxValue.StartToEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import spam.blocker.G
import spam.blocker.R
import spam.blocker.ui.M
import spam.blocker.util.Lambda
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign


const val AnimationDuration = 200
private const val QuickSwipeVelocityThreshold = 1_000f

// A swipe is only recognized as horizontal when |dx| > HorizontalDominance * |dy|
private const val HorizontalDominance = 2f

enum class Anchor { Left, Center, Right }


data class SwipeInfo(
    val onSwipe: Lambda,

    // When it gets swiped and triggers the onSwipe, whether to veto the swiping state or not.
    // It's used for history record, when right swiped, it opens the conversation in the
    //   system call/sms app without removing the record from UI.
    val veto: Boolean = false,

    val background: (@Composable () -> Unit)? = null
)


@Composable
fun SwipeWrapper(
    left: SwipeInfo? = null,
    right: SwipeInfo? = null,
    triggerDistance: Int = 110,
    minimalQuickSwipeDistance: Int = triggerDistance,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current

    val openOffsetPx = with(density) { triggerDistance.dp.toPx() }
    val minimalQuickSwipeOffsetPx = with(density) { minimalQuickSwipeDistance.dp.toPx() }

    val anchors = remember(density) {
        DraggableAnchors {
            Anchor.Center at 0f

            if (left != null)
                Anchor.Left at -openOffsetPx

            if (right != null)
                Anchor.Right at openOffsetPx
        }
    }

    val state = remember {
        AnchoredDraggableState(
            initialValue = Anchor.Center,
            anchors = anchors,
        )
    }
    val currentLeft by rememberUpdatedState(left)
    val currentRight by rememberUpdatedState(right)

    val alpha = remember {
        derivedStateOf {
            abs(state.offset.div(openOffsetPx))
        }
    }

    SideEffect {
        state.updateAnchors(anchors)
    }

    LaunchedEffect(state) {
        snapshotFlow { state.settledValue }
            .collectLatest {
                if (it == Anchor.Left) {
                    currentLeft?.onSwipe?.invoke()
                    if (currentLeft?.veto == true)
                        state.animateTo(Anchor.Center)
                }
                if (it == Anchor.Right) {
                    currentRight?.onSwipe?.invoke()
                    if (currentRight?.veto == true)
                        state.animateTo(Anchor.Center)
                }
            }
    }

    // Track the height of the foreground rule card, adjust the background to have the same height as the foreground card.
    var cardHeight by remember { mutableIntStateOf(0) }

    Box {
        // 1. Background
        Row(modifier = M
            .clip(RoundedCornerShape(6.dp))
            .height(cardHeight.dp)
        ) {
            if (state.offset > 0) { // swiping <-
                RowVCenter(modifier = M.alpha(alpha.value)) {
                    right?.background?.let { it() }
                }
            } else { // swiping ->
                RowVCenter(modifier = M.alpha(alpha.value)) {
                    left?.background?.let { it() }
                }
            }
        }

        // 2. Content
        val density = LocalDensity.current
        Box(
            modifier = Modifier
                // Synchronize the background height with this
                .onSizeChanged{ size->
                    cardHeight =  (size.height / density.density).roundToInt()
                }
                .horizontalSwipe(state, openOffsetPx, minimalQuickSwipeOffsetPx)
                .offset {
                    IntOffset(
                        x = state.requireOffset().roundToInt(),
                        y = 0
                    )
                },
        ) {
            content()
        }
        }
}

// Picks the anchor to settle at after release, based on the distance only,
//   a quick swipe just lowers the required distance.
// It's a workaround to https://issuetracker.google.com/issues/367660226,
//   where a fast-short-swipe always triggers the swipe regardless of the distance.
private fun settleTarget(
    offset: Float,
    velocity: Float,
    swipeDistance: Float,
    minimalQuickSwipeDistance: Float,
): Anchor {
    val isQuickSwipe = abs(velocity) >= QuickSwipeVelocityThreshold
    return when {
        offset <= -swipeDistance -> Anchor.Left
        offset >= swipeDistance -> Anchor.Right
        isQuickSwipe && offset <= -minimalQuickSwipeDistance && velocity < 0 -> Anchor.Left
        isQuickSwipe && offset >= minimalQuickSwipeDistance && velocity > 0 -> Anchor.Right
        else -> Anchor.Center
    }
}

// A horizontal drag detector that only starts when the movement is clearly horizontal,
//   so that a vertical scroll that happens to begin with a slightly slanted/fast movement
//   is not mistaken as a horizontal swipe.
private fun Modifier.horizontalSwipe(
    state: AnchoredDraggableState<Anchor>,
    swipeDistance: Float,
    minimalQuickSwipeDistance: Float,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    var settleJob by remember { mutableStateOf<Job?>(null) }

    pointerInput(state, swipeDistance, minimalQuickSwipeDistance) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            settleJob?.cancel()

            var total = Offset.Zero
            var dragging = false
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)

            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                // Consumed by a child or by the parent scrolling
                if (!dragging && change.isConsumed) return@awaitEachGesture

                val delta = change.positionChange()
                total += delta
                tracker.addPosition(change.uptimeMillis, change.position)

                if (!dragging) {
                    val dx = abs(total.x)
                    val dy = abs(total.y)
                    if (dy >= viewConfiguration.touchSlop && dx <= HorizontalDominance * dy) {
                        return@awaitEachGesture // vertical
                    }
                    if (dx >= viewConfiguration.touchSlop && dx > HorizontalDominance * dy) {
                        dragging = true
                        // Don't jump by the slop distance
                        state.dispatchRawDelta(total.x - sign(total.x) * viewConfiguration.touchSlop)
                        change.consume()
                    }
                } else {
                    state.dispatchRawDelta(delta.x)
                    change.consume()
                }

                if (!change.pressed) break
            }

            if (dragging) {
                val velocity = tracker.calculateVelocity().x
                val target = settleTarget(
                    state.requireOffset(), velocity, swipeDistance, minimalQuickSwipeDistance
                )
                settleJob = scope.launch {
                    state.animateTo(target, tween())
                }
            }
        }
    }
}

// Wraps `content` with animation
@Composable
fun LeftDeleteSwipeWrapper(
    left: SwipeInfo? = null,
    right: SwipeInfo? = null,
    content: @Composable () -> Unit,
) {
    var isDeleted by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()

    // Animate content+backgrounds to the left when the deletion is confirmed
    SwipeWrapper(
        left = left?.copy(
            onSwipe = {
                isDeleted = true
                scope.launch {
                    delay(AnimationDuration.toLong())
                    left.onSwipe()
                }
            },
            background = if (left.background != null) {
                left.background
            } else {
                {
                    AnimatedVisibility(
                        visible = !isDeleted,
                        exit = shrinkHorizontally(
                            animationSpec = tween(durationMillis = AnimationDuration),
                            shrinkTowards = Alignment.Start
                        )
                    ) {
                        BgDelete(EndToStart)
                    }
                }
            }
        ),
        right = right,
        content = {
            AnimatedVisibility(
                visible = !isDeleted,
                exit = shrinkHorizontally(
                    animationSpec = tween(durationMillis = AnimationDuration),
                    shrinkTowards = Alignment.Start
                )
            ) {
                content()
            }
        }
    )
}


// Red background with a "recycle bin" icon.
@Composable
fun BgDelete(
    direction: SwipeToDismissBoxValue = EndToStart,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(6.dp))
            .background(G.palette.error)
            .padding(horizontal = 16.dp),
        contentAlignment = if (direction == StartToEnd) {
            Alignment.CenterStart
        } else {
            Alignment.CenterEnd
        }
    ) {
        ResIcon(
            iconId = R.drawable.ic_recycle_bin,
            color = Color.White
        )
    }
}

// Blue background with an "Exit" icon.
@Composable
fun BgLaunchApp(
    direction: SwipeToDismissBoxValue = StartToEnd,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(6.dp))
            .background(G.palette.infoBlue)
            .padding(horizontal = 16.dp),
        contentAlignment = if (direction == StartToEnd) {
            Alignment.CenterStart
        } else {
            Alignment.CenterEnd
        }
    ) {
        ResIcon(
            iconId = R.drawable.ic_exit,
            color = Color.White,
        )
    }
}

// Fulfilled with solid color.
@Composable
fun BgFulfilled(
    color: Color
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(6.dp))
            .background(color)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {}
}
