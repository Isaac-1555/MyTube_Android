package com.example.mytube.ui

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.mytube.R
import com.example.mytube.browser.BrowserMode
import com.example.mytube.browser.FullscreenDecision
import com.example.mytube.browser.FullscreenInputs
import com.example.mytube.browser.FullscreenResolver
import com.example.mytube.browser.VideoFullscreenController
import com.example.mytube.ui.components.BrowserWebView
import com.example.mytube.util.Constants
import com.example.mytube.viewmodel.BrowserViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs

@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    onSettingsClick: () -> Unit,
    isInPipMode: Boolean,
    fullscreenController: VideoFullscreenController,
    modifier: Modifier = Modifier
) {
    val mgr = viewModel.webViewManager
    val sleepTimerRemaining by viewModel.sleepTimerRemaining.collectAsState()
    val isLocked by viewModel.isLocked.collectAsState()
    val showExitDialog by viewModel.showExitDialog.collectAsState()
    val autoHideBar by viewModel.autoHideBar.collectAsState()
    val rotateFullscreenMode by viewModel.rotateFullscreenMode.collectAsState()
    val videoState = mgr.videoState
    val showYoutubeLink by viewModel.showYoutubeLink.collectAsState()
    val showMusicLink by viewModel.showMusicLink.collectAsState()
    val showMoviesLink by viewModel.showMoviesLink.collectAsState()
    val showAnimeLink by viewModel.showAnimeLink.collectAsState()
    val activeMode = mgr.activeMode
    val showYoutube = showYoutubeLink || activeMode == BrowserMode.YOUTUBE
    val showMusic = showMusicLink || activeMode == BrowserMode.MUSIC
    val showMovies = showMoviesLink || activeMode == BrowserMode.MOVIES
    val showAnime = showAnimeLink || activeMode == BrowserMode.ANIME
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    val isFullscreen = mgr.fullscreenView != null

    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableStateOf(0) }

    val isLandscape =
        LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    val decision = FullscreenResolver.resolve(
        FullscreenInputs(
            pref = rotateFullscreenMode,
            mode = activeMode,
            video = videoState,
            isLandscape = isLandscape,
            isPip = isInPipMode,
            isLocked = isLocked,
            nativeFullscreen = isFullscreen
        )
    )

    // Keyed on the *decision*, never on the configuration. Hiding the system bars
    // changes insets, which recomposes this composable; keying on the configuration
    // would re-enter entry/exit forever.
    LaunchedEffect(decision, isLandscape) {
        fullscreenController.apply(decision, isLandscape)
    }

    DisposableEffect(Unit) {
        onDispose { fullscreenController.reset() }
    }

    val fullscreenActive = fullscreenController.isFullscreenActive

    LaunchedEffect(autoHideBar, interactionTick) {
        if (!autoHideBar || fullscreenActive) {
            controlsVisible = true
        } else {
            delay(BOTTOM_BAR_HIDE_DELAY_MS)
            controlsVisible = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    controlsVisible = true
                    interactionTick++
                }
            }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!isInPipMode && !fullscreenActive) {
                AnimatedVisibility(visible = mgr.isLoading) {
                    LinearProgressIndicator(
                        progress = { mgr.progress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                BrowserWebView(webViewManager = mgr)
                if (!isInPipMode && !fullscreenActive) {
                    SwipeEdge(
                        side = SwipeEdgeSide.Start,
                        onSwipe = {
                            if (!viewModel.goBack()) {
                                viewModel.requestExit()
                            }
                        },
                        modifier = Modifier.align(Alignment.CenterStart)
                    )
                    SwipeEdge(
                        side = SwipeEdgeSide.End,
                        onSwipe = { viewModel.goForward() },
                        modifier = Modifier.align(Alignment.CenterEnd)
                    )
                }
            }

            if (!isInPipMode && !fullscreenActive) {
                AnimatedVisibility(
                    visible = controlsVisible,
                    enter = fadeIn(tween(200)) + expandVertically(expandFrom = Alignment.Bottom),
                    exit = fadeOut(tween(200)) + shrinkVertically(shrinkTowards = Alignment.Bottom)
                ) {
                    BottomControls(
                        sleepTimerRemaining = sleepTimerRemaining,
                        isLocked = isLocked,
                        showYoutube = showYoutube,
                        showMusic = showMusic,
                        showMovies = showMovies,
                        showAnime = showAnime,
                        onReload = { viewModel.reload() },
                        onYoutube = { viewModel.switchToYoutube() },
                        onYoutubeMusic = { viewModel.switchToYoutubeMusic() },
                        onMovies = { viewModel.switchToMovies() },
                        onAnime = { viewModel.switchToAnime() },
                        onSettings = onSettingsClick,
                        onSleepTimer = { showSleepTimerSheet = true },
                        onToggleLock = { viewModel.toggleLock() }
                    )
                }
            }
        }

        mgr.fullscreenView?.let { fullView ->
            key(fullView.hashCode()) {
                AndroidView(
                    factory = { fullView },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

// Deliberately not a tap-to-exit gesture: YouTube owns single-tap (play/pause)
// and double-tap (seek), and intercepting either would break them.
//
// Only while YouTube has not taken over. Once it is in its own fullscreen it draws
// its own exit control and a second one just sits on top of it. Note this keys off
// isNativeFullscreen and not isCssFullscreen: the chrome-hiding stylesheet stays on
// for the whole of native fullscreen, so both flags are true at that point.
if (fullscreenActive && !fullscreenController.isNativeFullscreen && !isInPipMode) {
            FullscreenExitChip(
                onClick = { fullscreenController.exitByUser() },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 48.dp, end = 16.dp)
            )
        }

// YouTube's mobile-web player ships no lock control at all - not in any state, not
        // under any class name - so there is nothing of its own to show here. Ours sits
        // in the top corner and, when locked, clears YouTube's controls, which is the
        // closest equivalent to what the button does on the desktop player. Only in
        // fullscreen: the bottom bar already carries a lock toggle.
        if (fullscreenActive && !isInPipMode) {
            LockChip(
                locked = isLocked,
                onToggle = { viewModel.toggleLock() },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 48.dp, end = 16.dp)
            )
        }

        // While locked, everything below is dead, including the exit chip. Drawn
        // after the chip above so that one stays tappable.
        if (isLocked && !isInPipMode) {
            LockOverlay(modifier = Modifier.fillMaxSize())
            LockChip(
                locked = true,
                onToggle = { viewModel.toggleLock() },
                modifier = if (fullscreenActive) {
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 48.dp, end = 16.dp)
                } else {
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                }
            )
        }

        if (showExitDialog) {
            AlertDialog(
                onDismissRequest = { viewModel.dismissExitDialog() },
                title = { Text("Exit MyTube?") },
                text = { Text("You are at the beginning of your browsing history.") },
                confirmButton = {
                    TextButton(onClick = { viewModel.confirmExit() }) { Text("Exit") }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissExitDialog() }) { Text("Cancel") }
                }
            )
        }

        if (showSleepTimerSheet) {
            SleepTimerSheet(
                initialMinutes = sleepTimerRemaining?.let { ((it + 59_999) / 60_000).toInt() },
                onDismiss = { showSleepTimerSheet = false },
                onSetTimer = { viewModel.setSleepTimer(it) },
                onCancelTimer = { viewModel.setSleepTimer(0) }
            )
        }

        if (mgr.isOverlayVisible) {
            LinkOverlay(
                webViewManager = mgr,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun BottomControls(
    sleepTimerRemaining: Long?,
    isLocked: Boolean,
    showYoutube: Boolean,
    showMusic: Boolean,
    showMovies: Boolean,
    showAnime: Boolean,
    onReload: () -> Unit,
    onYoutube: () -> Unit,
    onYoutubeMusic: () -> Unit,
    onMovies: () -> Unit,
    onAnime: () -> Unit,
    onSettings: () -> Unit,
    onSleepTimer: () -> Unit,
    onToggleLock: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        val hPadding = 8.dp
        val linkCount = listOf(showYoutube, showMusic, showMovies, showAnime).count { it }
        val buttonCount = linkCount + 4
        val timerReserve = if (sleepTimerRemaining != null) 56.dp else 0.dp
        val itemSize = minOf(
            48.dp,
            ((maxWidth - hPadding * 2 - timerReserve) / buttonCount).coerceAtLeast(0.dp)
        )
        val iconSize = minOf(24.dp, itemSize * 0.62f)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = hPadding, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onReload, enabled = !isLocked, modifier = Modifier.size(itemSize)) {
                Icon(Icons.Default.Refresh, contentDescription = "Reload", modifier = Modifier.size(iconSize))
            }
            if (showYoutube) {
                IconButton(onClick = onYoutube, enabled = !isLocked, modifier = Modifier.size(itemSize)) {
                    Icon(painterResource(R.drawable.ic_youtube), contentDescription = "YouTube", modifier = Modifier.size(iconSize))
                }
            }
            if (showMusic) {
                IconButton(onClick = onYoutubeMusic, enabled = !isLocked, modifier = Modifier.size(itemSize)) {
                    Icon(painterResource(R.drawable.ic_youtube_music), contentDescription = "YouTube Music", modifier = Modifier.size(iconSize))
                }
            }
            if (showMovies) {
                IconButton(onClick = onMovies, enabled = !isLocked, modifier = Modifier.size(itemSize)) {
                    Icon(painterResource(R.drawable.ic_clapperboard), contentDescription = "Movies", modifier = Modifier.size(iconSize))
                }
            }
            if (showAnime) {
                IconButton(onClick = onAnime, enabled = !isLocked, modifier = Modifier.size(itemSize)) {
                    Icon(painterResource(R.drawable.ic_shell), contentDescription = "Anime", modifier = Modifier.size(iconSize))
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onSleepTimer, enabled = !isLocked, modifier = Modifier.size(itemSize)) {
                Icon(Icons.Default.Bedtime, contentDescription = "Sleep timer", modifier = Modifier.size(iconSize))
            }
            sleepTimerRemaining?.let { remaining ->
                Text(
                    text = formatRemaining(remaining),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 4.dp)
                )
            }
            IconButton(onClick = onSettings, enabled = !isLocked, modifier = Modifier.size(itemSize)) {
                Icon(Icons.Default.Settings, contentDescription = "Settings", modifier = Modifier.size(iconSize))
            }
            IconButton(onClick = onToggleLock, modifier = Modifier.size(itemSize)) {
                Icon(
                    imageVector = if (isLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = if (isLocked) "Unlock screen" else "Lock screen",
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}

private enum class SwipeEdgeSide { Start, End }

@Composable
private fun SwipeEdge(
    side: SwipeEdgeSide,
    onSwipe: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(Constants.SWIPE_EDGE_WIDTH_DP.dp)
            .systemGestureExclusion()
            .pointerInput(side) {
                val thresholdPx = Constants.SWIPE_THRESHOLD_DP.dp.toPx()
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var dx = 0f
                    var dy = 0f
                    var decided = false
                    var triggered = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (decided) {
                            event.changes.forEach { it.consume() }
                        }
                        val change = event.changes.firstOrNull() ?: break
                        if (!change.pressed) break
                        val delta = change.positionChange()
                        dx += delta.x
                        dy += delta.y
                        if (!decided && (abs(dx) > slop || abs(dy) > slop)) {
                            // Vertical intent: hand the gesture back to the page.
                            decided = abs(dx) > abs(dy)
                            if (!decided) break
                        }
                        if (decided && !triggered && abs(dx) >= thresholdPx) {
                            val isBackSwipe = side == SwipeEdgeSide.Start && dx > 0
                            val isForwardSwipe = side == SwipeEdgeSide.End && dx < 0
                            if (isBackSwipe || isForwardSwipe) {
                                triggered = true
                                onSwipe()
                            }
                            // Wrong direction: swallow the rest, no page reaction.
                        }
                    }
                }
            }
    )
}

@Composable
private fun LockOverlay(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.08f))
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                }
            }
    )
}

@Composable
private fun FullscreenExitChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(40.dp)
            .background(Color.Black.copy(alpha = 0.45f), CircleShape)
    ) {
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Exit fullscreen",
            tint = Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun LockChip(
    locked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onToggle,
        modifier = modifier.background(
            MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
            CircleShape
        )
    ) {
        Icon(
            imageVector = if (locked) Icons.Default.Lock else Icons.Default.LockOpen,
            contentDescription = if (locked) "Unlock screen" else "Lock screen",
            tint = MaterialTheme.colorScheme.onSurface
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerSheet(
    initialMinutes: Int?,
    onDismiss: () -> Unit,
    onSetTimer: (Int) -> Unit,
    onCancelTimer: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedMinutes by remember { mutableStateOf(initialMinutes ?: 30) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text("Sleep Timer", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (initialMinutes != null) "Timer set: $initialMinutes min" else "App will close after the timer ends",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))

            MinuteWheel(
                values = (1..120).toList(),
                selected = selectedMinutes,
                onSelectedChange = { selectedMinutes = it },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            Spacer(Modifier.height(16.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                TextButton(
                    onClick = {
                        onCancelTimer()
                        onDismiss()
                    }
                ) {
                    Text("Off")
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = {
                        onSetTimer(selectedMinutes)
                        onDismiss()
                    }
                ) {
                    Text("Start")
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun MinuteWheel(
    values: List<Int>,
    selected: Int,
    onSelectedChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val itemHeight = 44.dp
    val itemHeightPx = with(LocalDensity.current) { itemHeight.roundToPx() }
    val listState = rememberLazyListState()
    val fling = rememberSnapFlingBehavior(lazyListState = listState)
    val halfVisible = 2
    val initialIndex = values.indexOf(selected).coerceAtLeast(0)

    LaunchedEffect(Unit) {
        listState.scrollToItem(initialIndex, 0)
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            val offset = listState.firstVisibleItemIndex * itemHeightPx + listState.firstVisibleItemScrollOffset
            val index = ((offset + itemHeightPx / 2) / itemHeightPx)
                .coerceIn(0, values.lastIndex)
            values[index]
        }.collectLatest { onSelectedChange(it) }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(itemHeight * (halfVisible * 2 + 1)),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(itemHeight)
                .background(
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    RoundedCornerShape(12.dp)
                )
        )
        LazyColumn(
            state = listState,
            flingBehavior = fling,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = itemHeight * halfVisible)
        ) {
            itemsIndexed(values) { index, value ->
                val isSelected = index == selected
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(itemHeight),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = value.toString(),
                        style = MaterialTheme.typography.titleLarge,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

private const val BOTTOM_BAR_HIDE_DELAY_MS = 5_000L

private fun formatRemaining(ms: Long): String {
    val totalSeconds = (ms + 999) / 1000
    val h = totalSeconds / 3600
    val m = (totalSeconds % 3600) / 60
    val s = totalSeconds % 60
    return if (h > 0) {
        "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    } else {
        "${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    }
}
