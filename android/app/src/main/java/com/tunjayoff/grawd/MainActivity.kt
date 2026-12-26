package com.tunjayoff.grawd

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.core.content.ContextCompat
import com.tunjayoff.grawd.data.GrawdRepository
import com.tunjayoff.grawd.data.isConversationId
import com.tunjayoff.grawd.service.GrawdBackgroundService
import com.tunjayoff.grawd.ui.components.PairingConfirmDialog
import com.tunjayoff.grawd.ui.components.ReleaseNotesSheet
import com.tunjayoff.grawd.ui.screens.ChatScreen
import com.tunjayoff.grawd.ui.screens.PairingScreen
import com.tunjayoff.grawd.ui.screens.SessionsScreen
import com.tunjayoff.grawd.ui.screens.SettingsScreen
import com.tunjayoff.grawd.ui.theme.GrawdTheme
import com.tunjayoff.grawd.ui.theme.LocalGrawdPalette
import kotlinx.coroutines.launch

private enum class Screen { SESSIONS, CHAT }

private val ScreenSaver = Saver<Screen, String>(save = { it.name }, restore = { Screen.valueOf(it) })
private val SessionIdsSaver = listSaver<List<String>, String>(save = { it }, restore = { it })

/** A layer that was on its way arrives while the screen is rebuilt. */
private val LayerProgressSaver = Saver<Animatable<Float, AnimationVector1D>, Float>(
    save = { if (it.targetValue > 0.5f) 1f else 0f },
    restore = { Animatable(it) },
)

class MainActivity : ComponentActivity() {
    private val notifPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private var pendingDeepLinkSessionId = mutableStateOf<String?>(null)
    private var pendingReleaseNotes = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val repo = (application as GrawdApp).repository
        val releases = (application as GrawdApp).releases
        // Recreating the activity, or reopening it from Recents, delivers the original intent once more
        val isReplay = savedInstanceState != null ||
            intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (!isReplay) handleIntent(intent, repo)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        setContent {
            val pairing by repo.settings.pairing.collectAsState()
            val themeMode by repo.settings.themeMode.collectAsState()
            val language by repo.settings.language.collectAsState()
            val openFromNotif by pendingDeepLinkSessionId
            val openNotesFromNotif by pendingReleaseNotes
            val update by releases.state.collectAsState()
            val backgroundLink by repo.settings.backgroundLink.collectAsState()
            val proposedPairing by repo.proposedPairing.collectAsState()

            var currentScreen by rememberSaveable(stateSaver = ScreenSaver) { mutableStateOf(Screen.SESSIONS) }
            var parentSessionStack by rememberSaveable(stateSaver = SessionIdsSaver) { mutableStateOf(emptyList()) }
            var openSessionId by rememberSaveable { mutableStateOf<String?>(null) }
            // Which release rather than whether: the sheet must not come back by itself with a later one
            var shownNotesTag by rememberSaveable { mutableStateOf<String?>(null) }
            val settingsProgress = rememberSaveable(saver = LayerProgressSaver) { Animatable(0f) }
            val chatProgress = rememberSaveable(saver = LayerProgressSaver) { Animatable(0f) }
            val navScope = rememberCoroutineScope()
            val drawerSpring = remember {
                spring<Float>(
                    dampingRatio = 0.90f,
                    stiffness = Spring.StiffnessMediumLow,
                )
            }
            val pageTransitionSpec = remember { tween<Float>(durationMillis = 200, easing = FastOutSlowInEasing) }

            fun openSettingsAnimated() {
                navScope.launch { settingsProgress.animateTo(1f, drawerSpring) }
            }

            fun closeSettingsAnimated() {
                navScope.launch { settingsProgress.animateTo(0f, drawerSpring) }
            }

            fun openChatAnimated() {
                currentScreen = Screen.CHAT
                navScope.launch {
                    settingsProgress.snapTo(0f)
                    chatProgress.animateTo(1f, pageTransitionSpec)
                }
            }

            fun navigateBackFromChat() {
                if (parentSessionStack.isNotEmpty()) {
                    val prevId = parentSessionStack.last()
                    parentSessionStack = parentSessionStack.dropLast(1)
                    repo.openSession(prevId)
                } else {
                    currentScreen = Screen.SESSIONS
                    navScope.launch {
                        chatProgress.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
                        if (currentScreen == Screen.SESSIONS) {
                            repo.closeActiveSession()
                        }
                    }
                }
            }

            LaunchedEffect(pairing.isPaired, backgroundLink) {
                GrawdBackgroundService.setEnabled(this@MainActivity, enabled = pairing.isPaired && backgroundLink)
            }

            // The screens and the repository can outlive each other: brings them back in step
            LaunchedEffect(repo) {
                val lostSessionId = openSessionId
                if (currentScreen == Screen.SESSIONS) {
                    repo.closeActiveSession()
                } else if (repo.activeChat.value == null) {
                    if (lostSessionId != null && pairing.isPaired) {
                        repo.openSession(lostSessionId)
                    } else {
                        currentScreen = Screen.SESSIONS
                        chatProgress.snapTo(0f)
                    }
                }
                repo.activeChat.collect { openSessionId = it?.sessionId }
            }

            LaunchedEffect(pairing.isPaired) {
                if (pairing.isPaired) return@LaunchedEffect
                // The next pairing starts at Home, not in the settings where this one was removed
                currentScreen = Screen.SESSIONS
                parentSessionStack = emptyList()
                settingsProgress.snapTo(0f)
                chatProgress.snapTo(0f)
            }

            LaunchedEffect(openFromNotif, pairing.isPaired) {
                val sid = openFromNotif
                if (!sid.isNullOrBlank() && pairing.isPaired) {
                    parentSessionStack = emptyList() // Back leads home, not to the subagent that was open before
                    repo.openSession(sid)
                    openChatAnimated()
                    pendingDeepLinkSessionId.value = null
                }
            }

            fun openReleaseNotes() {
                shownNotesTag = releases.state.value.newRelease?.tagName
            }

            LaunchedEffect(openNotesFromNotif) {
                if (!openNotesFromNotif) return@LaunchedEffect
                pendingReleaseNotes.value = false
                openReleaseNotes()
                if (!repo.settings.pairing.value.isPaired) return@LaunchedEffect // No settings yet, but the notes can be read
                currentScreen = Screen.SESSIONS
                parentSessionStack = emptyList()
                repo.closeActiveSession()
                navScope.launch {
                    chatProgress.snapTo(0f)
                    settingsProgress.animateTo(1f, drawerSpring)
                }
            }

            GrawdTheme(themeMode = themeMode, language = language) {
                proposedPairing?.let { proposal ->
                    PairingConfirmDialog(
                        proposal = proposal,
                        current = pairing,
                        onConfirm = repo::confirmProposedPairing,
                        onReject = repo::rejectProposedPairing,
                    )
                }
                update.newRelease?.takeIf { it.tagName == shownNotesTag }?.let { release ->
                    ReleaseNotesSheet(
                        release = release,
                        currentVersion = update.currentVersion,
                        isSkipped = update.isSkipped,
                        onSkip = {
                            releases.skip(release.tagName)
                            shownNotesTag = null
                        },
                        onDismiss = { shownNotesTag = null },
                    )
                }
                val chromeBg = LocalGrawdPalette.current.chrome
                Crossfade(
                    targetState = pairing.isPaired,
                    animationSpec = tween(220, easing = FastOutSlowInEasing),
                    modifier = Modifier.fillMaxSize().background(chromeBg),
                    label = "pairingTransition",
                ) { isPaired ->
                    if (!isPaired) {
                        PairingScreen(repo = repo)
                    } else {
                        // Derive only coarse visibility flags so MainActivity / SessionsScreen / ChatScreen
                        // experience ZERO recompositions during the entire 120Hz GPU slide transition!
                        val showSettingsLayer by remember { derivedStateOf { settingsProgress.value > 0.001f } }
                        val showChatLayer by remember { derivedStateOf { currentScreen == Screen.CHAT || chatProgress.value > 0.001f } }
                        val showScrim by remember { derivedStateOf { settingsProgress.value > 0.002f || chatProgress.value > 0.002f } }
                        // Without a session the chat screen draws nothing, so Home shows through
                        val activeChat = repo.activeChat.collectAsState()
                        val isChatOpaque by remember { derivedStateOf { activeChat.value != null } }
                        val homeVisible by remember { derivedStateOf { chatProgress.value < 0.98f && settingsProgress.value < 0.98f } }
                        val isChatEntering by remember { derivedStateOf { currentScreen == Screen.CHAT && chatProgress.value < 1f } }
                        val settingsBackEnabled by remember {
                            derivedStateOf { currentScreen == Screen.SESSIONS && (settingsProgress.value > 0.05f || settingsProgress.targetValue > 0.5f) }
                        }

                        BackHandler(enabled = currentScreen == Screen.CHAT) {
                            navigateBackFromChat()
                        }
                        BackHandler(enabled = settingsBackEnabled) {
                            closeSettingsAnimated()
                        }

                        // Unified GPU-only layer stack:
                        // All translationX & scrim alpha reads happen inside graphicsLayer { } -> 0 recompositions per frame!
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(currentScreen) {
                                    if (currentScreen != Screen.SESSIONS) return@pointerInput
                                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                                    var dragStartProgress = 0f
                                    val tracker = VelocityTracker()
                                    detectHorizontalDragGestures(
                                        onDragStart = {
                                            dragStartProgress = settingsProgress.value
                                            tracker.resetTracking()
                                        },
                                        onHorizontalDrag = { change, dragAmount ->
                                            if (settingsProgress.value > 0f || dragAmount > 0f) {
                                                change.consume()
                                                tracker.addPosition(change.uptimeMillis, change.position)
                                                val next = (settingsProgress.value + dragAmount / widthPx).coerceIn(0f, 1f)
                                                navScope.launch { settingsProgress.snapTo(next) }
                                            }
                                        },
                                        onDragEnd = {
                                            val vx = tracker.calculateVelocity().x
                                            val target = if (dragStartProgress < 0.5f) {
                                                if (vx > 450f || settingsProgress.value > 0.25f) 1f else 0f
                                            } else {
                                                if (vx < -450f || settingsProgress.value < 0.75f) 0f else 1f
                                            }
                                            navScope.launch { settingsProgress.animateTo(target, drawerSpring) }
                                        },
                                        onDragCancel = {
                                            val target = if (settingsProgress.value >= 0.5f) 1f else 0f
                                            navScope.launch { settingsProgress.animateTo(target, drawerSpring) }
                                        },
                                    )
                                },
                        ) {
                            val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)

                            // Layer 1: Home (GPU-only parallax + scrim)
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    // Behind the opaque chat it keeps its state, but need not be drawn
                                    .drawWithContent { if (chatProgress.value < 1f || !isChatOpaque) drawContent() }
                                    .graphicsLayer {
                                        translationX = widthPx * (0.24f * settingsProgress.value - 0.20f * chatProgress.value)
                                    },
                            ) {
                                SessionsScreen(
                                    repo = repo,
                                    isVisible = homeVisible,
                                    onOpenSession = { summary ->
                                        repo.openSession(summary.id, summary)
                                        openChatAnimated()
                                    },
                                    onOpenCreatedSession = {
                                        openChatAnimated()
                                    },
                                    onOpenSettings = { openSettingsAnimated() },
                                    hasUpdate = update.showBadge,
                                )
                                if (showScrim) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                alpha = maxOf(settingsProgress.value, chatProgress.value) * 0.34f
                                            }
                                            .background(Color.Black),
                                    )
                                }
                            }

                            // Layer 2: Settings (GPU-only opaque slide from left -> right)
                            if (showSettingsLayer) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            translationX = -widthPx * (1f - settingsProgress.value)
                                        },
                                ) {
                                    SettingsScreen(
                                        repo = repo,
                                        releases = releases,
                                        onBack = { closeSettingsAnimated() },
                                        onOpenReleaseNotes = { openReleaseNotes() },
                                        onToggleKeepAlive = { enabled ->
                                            repo.settings.setKeepAlive(enabled)
                                        },
                                    )
                                }
                            }

                            // Layer 3: Chat (GPU-only opaque slide from right -> left; heavy message list deferred until slide lands)
                            if (showChatLayer) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            translationX = widthPx * (1f - chatProgress.value)
                                        },
                                ) {
                                    ChatScreen(
                                        repo = repo,
                                        deferMessageList = isChatEntering,
                                        onBack = { navigateBackFromChat() },
                                        onOpenRelated = { id ->
                                            if (parentSessionStack.lastOrNull() == id) {
                                                navigateBackFromChat() // A fork that was opened from there
                                            } else {
                                                repo.activeChat.value?.sessionId?.let { cur ->
                                                    parentSessionStack = parentSessionStack + cur
                                                }
                                                repo.openSession(id)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (application as GrawdApp).repository.onAppResumed()
        (application as GrawdApp).releases.checkInBackground()
    }

    override fun onPause() {
        (application as GrawdApp).repository.isForeground = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val repo = (application as GrawdApp).repository
        handleIntent(intent, repo)
    }

    private fun handleIntent(intent: Intent, repo: GrawdRepository) {
        val data = intent.dataString
        if (data != null) repo.proposePairing(data)
        val sid = intent.getStringExtra(GrawdBackgroundService.EXTRA_SESSION_ID)
        // The activity is exported, so other apps can put anything here
        if (sid != null && isConversationId(sid)) pendingDeepLinkSessionId.value = sid
        if (intent.getBooleanExtra(EXTRA_OPEN_RELEASE_NOTES, false)) pendingReleaseNotes.value = true
    }

    companion object {
        const val EXTRA_OPEN_RELEASE_NOTES = "open_release_notes"
    }
}
