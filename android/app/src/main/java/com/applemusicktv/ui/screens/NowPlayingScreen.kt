package com.applemusicktv.ui.screens

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode as AnimRepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.palette.graphics.Palette
import androidx.tv.material3.*
import androidx.tv.material3.Border
import coil.Coil
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.applemusicktv.data.GuestLevel
import com.applemusicktv.data.network.LyricLine
import com.applemusicktv.data.network.LyricWord
import com.applemusicktv.ui.components.AmClickBox
import com.applemusicktv.ui.components.Glyph
import com.applemusicktv.ui.viewmodel.NavigationViewModel
import com.applemusicktv.ui.viewmodel.NowPlayingBackground
import com.applemusicktv.ui.viewmodel.PlayerViewModel
import com.applemusicktv.ui.viewmodel.RepeatMode
import com.applemusicktv.util.QrCode
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** DIAGNOSTIC: off = don't spin up the motion-artwork video decoder (CPU test). */
private const val MOTION_ENABLED = true

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    playerVm: PlayerViewModel,
    navVm: NavigationViewModel,
    onArtistClick: (String) -> Unit = {},
    onAlbumClick: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by playerVm.state.collectAsState()
    val song = state.currentSong

    // Persisted visual style synced with Settings (PlayerViewModel): true = Tablet (Difuso), false = Clássico (Quadrado).
    val tabletDiffuseMode = state.tabletDiffuseMode

    val toggleCount by navVm.toggleQueue.collectAsState()
    val showQueue = toggleCount % 2 == 1

    // While a track is still being fetched/decrypted (isLoading), freeze the clock: the seek bar
    // and lyrics must not advance before there's actually audio. Resumes when playback really starts.
    val smoothProgress = rememberSmoothProgressMs(state.progressMs, state.isPlaying && !state.isLoading)

    DisposableEffect(Unit) {
        playerVm.nowPlayingVisible = true
        onDispose { playerVm.nowPlayingVisible = false }
    }

    // Screensaver state is declared here so the backdrop can react to it.
    var screensaverOn by remember { mutableStateOf(false) }
    var lastInteractionMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Auto-hide chrome (clock, controls, queue) after a short idle.
    var chromeVisible by remember { mutableStateOf(true) }
    var lastNavMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var parkSuppressWakeUntilMs by remember { mutableLongStateOf(0L) }

    Box(
        modifier = modifier.fillMaxSize()
            .onFocusChanged {
                if (it.hasFocus && System.currentTimeMillis() > parkSuppressWakeUntilMs) {
                    val now = System.currentTimeMillis()
                    lastNavMs = now
                    chromeVisible = true
                }
            },
    ) {
        LaunchedEffect(chromeVisible, lastNavMs) {
            if (!chromeVisible) return@LaunchedEffect
            while (isActive) {
                kotlinx.coroutines.delay(500)
                if (System.currentTimeMillis() - lastNavMs > CHROME_HIDE_MS) {
                    chromeVisible = false
                    break
                }
            }
        }

        val idle by animateFloatAsState(
            if (chromeVisible) 0f else 1f,
            animationSpec = if (chromeVisible)
                tween(240, easing = FastOutSlowInEasing)
            else
                tween(1600, easing = FastOutSlowInEasing),
            label = "idle",
        )
        val coverGrow by animateFloatAsState(
            if (chromeVisible) 0f else 1f,
            animationSpec = tween(1000, easing = CubicBezierEasing(0.45f, 0f, 0.55f, 1f)),
            label = "coverGrow",
        )
        val chromeAlpha = 1f - idle
        val backgroundMode = if (screensaverOn && !state.screensaverKeepBackground)
            NowPlayingBackground.BLACK else state.nowPlayingBackground
        DynamicBackground(
            artworkUrlTemplate = song?.artworkUrl,
            songKey = song?.id ?: "",
            appleBgColor = song?.artworkBgColor,
            beatAnalyzer = playerVm.beatAnalyzer,
            beatMultiplier = state.beatIntensity,
            mode = backgroundMode,
            playing = state.isPlaying,
            orbSpeed = state.orbSpeed,
            reduceMotion = state.reduceMotion,
            lowPower = state.lowPowerMode,
        )

        if (song == null) {
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_nothing_playing), color = Color(0xFF666666), fontSize = 18.sp)
            }
            return@Box
        }

        // System clock — top-right
        var clockText by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
            while (isActive) {
                clockText = fmt.format(Date())
                kotlinx.coroutines.delay(1_000)
            }
        }
        val sleepLabel = when {
            state.sleepAfterSong -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_sleep_end_of_song)
            state.sleepTimerEndsAt != null -> {
                val remaining = (state.sleepTimerEndsAt!! - System.currentTimeMillis()).coerceAtLeast(0)
                val mins = remaining / 60_000
                val secs = (remaining % 60_000) / 1_000
                androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_sleep_remaining_fmt, mins.toInt(), secs.toString().padStart(2, '0'))
            }
            else -> null
        }

        // Guest Queue (S6)
        val guestEnabled by playerVm.guestQueuePrefs.enabled.collectAsState()
        val guestLevel by playerVm.guestQueuePrefs.level.collectAsState()
        val guestCornerQr by playerVm.guestQueuePrefs.cornerQr.collectAsState()
        val guestBaseUrl by playerVm.guestServerUrlFlow.collectAsState()
        val guestOn = guestEnabled && guestLevel != GuestLevel.OFF && guestCornerQr
        if (guestOn) {
            LaunchedEffect(Unit) {
                playerVm.guestQueuePrefs.ensureToken()
                playerVm.ensureGuestServerRunning()
            }
        }
        val guestToken by playerVm.guestQueuePrefs.token.collectAsState()
        var qrShown by remember { mutableStateOf(false) }
        LaunchedEffect(guestOn) { if (guestOn) qrShown = true }
        val qrAlpha by animateFloatAsState(
            targetValue = if (!guestOn || screensaverOn || !qrShown) 0f else 1f,
            animationSpec = tween(600),
            label = "guestQrAlpha",
        )

        val playFocus = remember { FocusRequester() }
        val lyricsFocus = remember { FocusRequester() }
        val nextBtnFocus = remember { FocusRequester() }
        val moreFocus = remember { FocusRequester() }
        val switchStyleFocus = remember { FocusRequester() }
        val switchLyricsFocus = remember { FocusRequester() }
        val singFocus = remember { FocusRequester() }
        val switchQueueFocus = remember { FocusRequester() }

        LaunchedEffect(chromeVisible) {
            if (!chromeVisible) {
                kotlinx.coroutines.delay(1700)
                if (!chromeVisible) {
                    parkSuppressWakeUntilMs = System.currentTimeMillis() + 1500
                    runCatching { playFocus.requestFocus() }
                }
            }
        }
        var fullScreenLyrics by remember { mutableStateOf(false) }
        var showAddTo by remember { mutableStateOf(false) }
        var showGetInfo by remember { mutableStateOf(false) }
        androidx.activity.compose.BackHandler(enabled = fullScreenLyrics) { fullScreenLyrics = false }

        LaunchedEffect(screensaverOn, state.currentSong?.id) {
            if (screensaverOn) playerVm.ensureMotionLoaded()
            if (state.motionUrl == null && state.motionUrlTall == null) playerVm.ensureMotionLoaded()
        }
        LaunchedEffect(state.screensaverTimeoutMin, state.isPlaying) {
            if (state.screensaverTimeoutMin <= 0) {
                screensaverOn = false
                return@LaunchedEffect
            }
            val thresholdMs = state.screensaverTimeoutMin * 60_000L
            while (isActive) {
                kotlinx.coroutines.delay(15_000)
                if (state.isPlaying && !screensaverOn &&
                    System.currentTimeMillis() - lastInteractionMs > thresholdMs
                ) screensaverOn = true
            }
        }

        val npMode = when {
            screensaverOn -> 2
            fullScreenLyrics && state.lyrics.isNotEmpty() -> 1
            else -> 0
        }

        androidx.compose.animation.Crossfade(
            targetState = npMode,
            animationSpec = tween(450),
            modifier = Modifier.fillMaxSize(),
            label = "npMode",
        ) { mode ->
            when (mode) {
                2 -> AmbientScreensaver(
                    song = song,
                ) { screensaverOn = false; lastInteractionMs = System.currentTimeMillis() }

                1 -> FullScreenLyrics(
                    lyrics = state.lyrics,
                    progressState = smoothProgress,
                    offsetMs = state.avLyricsMs,
                    song = song,
                    isPlaying = state.isPlaying,
                    onSeek = { ms -> playerVm.seekToMs(ms) },
                    onPrev = playerVm::prev,
                    onPlayPause = playerVm::togglePlayPause,
                    onNext = playerVm::next,
                    onBack = { fullScreenLyrics = false },
                    translations = state.lyricsTranslation,
                    translationsBg = state.lyricsTranslationBg,
                    lyricsScale = state.lyricsScale,
                    richMotion = !state.lowPowerMode && !state.reduceMotion,
                    credits = state.lyricsCredits,
                    origin = state.lyricsOrigin,
                    maker = state.lyricsMaker,
                    uploader = state.lyricsUploader,
                    romanize = state.lyricsRomanize,
                    romanizeReloadKey = state.jaPackDownloading,
                    translateNonLatinOnly = state.translateNonLatinOnly,
                )

                else -> {
                    val npCfg = LocalConfiguration.current
                    val npHPad = (npCfg.screenWidthDp * 0.052f).dp.coerceIn(24.dp, 64.dp)
                    val npEndPad by animateDpAsState(
                        targetValue = if (tabletDiffuseMode)
                            (npCfg.screenWidthDp * 0.028f).dp.coerceIn(16.dp, 36.dp)
                        else
                            npHPad,
                        animationSpec = tween(420, easing = FastOutSlowInEasing),
                        label = "npEndPad",
                    )
                    val npVPad = (npCfg.screenHeightDp * 0.068f).dp.coerceIn(20.dp, 44.dp)
                    // No modo Tablet Difuso, empurra as letras mais para a direita para sair da área
                    // clara da capa difusa e equilibrar o espaço livre na borda direita da TV.
                    val npGap by animateDpAsState(
                        targetValue = if (tabletDiffuseMode)
                            (npCfg.screenWidthDp * 0.095f).dp.coerceIn(56.dp, 112.dp)
                        else
                            (npCfg.screenWidthDp * 0.045f).dp.coerceIn(28.dp, 56.dp),
                        animationSpec = tween(420, easing = FastOutSlowInEasing),
                        label = "npGap",
                    )
                    val npAspectInset = ((npCfg.screenWidthDp - npCfg.screenHeightDp * 1.9f) / 2f)
                        .coerceAtLeast(0f).dp

                    // Coordinated metadata & AutoMix-style cover Luma Dissolve choreography:
                    // - Manual skip / crossfade OFF: fast normal transition for title + cover together.
                    // - Crossfade ON: title/artist/progress update FIRST, background palette shifts in
                    //   parallel, then ~0.8s later the old static cover dissolves over ~1.8s via Screen
                    //   luma blend so bright areas linger last while the new cover emerges underneath.
                    val npContentFade = remember { androidx.compose.animation.core.Animatable(1f) }
                    var shownNpSong by remember { mutableStateOf(song) }
                    var shownArtSong by remember { mutableStateOf(song) }
                    var dissolvingOldArtUrl by remember { mutableStateOf<String?>(null) }
                    var dissolvingOldArtBitmap by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
                    val artDissolveProgress = remember { androidx.compose.animation.core.Animatable(0f) }

                    val coverUrl = if (state.isLiveRadio && !state.isPlaying && state.radioStationArt != null)
                        state.radioStationArt else shownArtSong.artworkUrl(1000)
                    // Keep the currently displayed static cover decoded in memory so crossfade freeze
                    // & Luma Dissolve start at frame 0 with no blink and zero extra video decoders.
                    val currentStaticCoverBmp = rememberCoverBitmap(coverUrl, size = 512)
                    val currentStaticCoverImg = remember(currentStaticCoverBmp) {
                        currentStaticCoverBmp?.asImageBitmap()
                    }
                    val latestStaticImg by rememberUpdatedState(currentStaticCoverImg)
                    val latestCoverUrl by rememberUpdatedState(coverUrl)
                    val latestWasCrossfade by rememberUpdatedState(state.lastTransitionWasCrossfade)

                    LaunchedEffect(song.id, song.title, song.artistName) {
                        val sameMeta = shownNpSong.id == song.id && shownNpSong.title == song.title && shownNpSong.artistName == song.artistName
                        if (sameMeta && shownArtSong.id == song.id) return@LaunchedEffect

                        val isCrossfadeChange = latestWasCrossfade && shownArtSong.id != song.id && !state.isLiveRadio
                        if (!isCrossfadeChange) {
                            // Normal fast track change (manual skip, queue tap, or crossfade disabled)
                            artDissolveProgress.snapTo(0f)
                            dissolvingOldArtUrl = null
                            dissolvingOldArtBitmap = null
                            npContentFade.animateTo(0f, tween(220))
                            shownNpSong = song
                            shownArtSong = song
                            npContentFade.animateTo(1f, tween(450))
                        } else {
                            // 1. Metadata updates first (fast & clean) while outgoing cover stays steady
                            npContentFade.animateTo(0f, tween(160))
                            shownNpSong = song
                            npContentFade.animateTo(1f, tween(280))
                            // 2. Wait until ~0.8s after metadata flip before starting the cover dissolve
                            kotlinx.coroutines.delay(360L)
                            // 3. Snapshot outgoing static cover, swap new cover underneath, dissolve over ~1.8s
                            dissolvingOldArtBitmap = latestStaticImg
                            dissolvingOldArtUrl = latestCoverUrl
                            artDissolveProgress.snapTo(1f)
                            shownArtSong = song
                            artDissolveProgress.animateTo(
                                targetValue = 0f,
                                animationSpec = tween(1800, easing = CubicBezierEasing(0.35f, 0f, 0.25f, 1f)),
                            )
                            dissolvingOldArtBitmap = null
                            dissolvingOldArtUrl = null
                        }
                    }

                    val isArtDissolving = artDissolveProgress.value > 0.005f &&
                        (dissolvingOldArtBitmap != null || dissolvingOldArtUrl != null)

                    // Smooth transition between Tablet Diffuse (1f) and Classic Square (0f).
                    val tabletAlpha by animateFloatAsState(
                        targetValue = if (tabletDiffuseMode) 1f else 0f,
                        animationSpec = tween(480, easing = FastOutSlowInEasing),
                        label = "tabletAlpha",
                    )

                    // Apple Music micro-interaction for Classic mode: square cover gently shrinks when paused.
                    val classicPlayScale by animateFloatAsState(
                        targetValue = if (state.isPlaying) 1f else 0.93f,
                        animationSpec = spring(
                            dampingRatio = 0.78f,
                            stiffness = Spring.StiffnessLow,
                        ),
                        label = "classicPlayScale",
                    )

                    // Left column widths: cohesive unit width for Classic mode, balanced left column for Tablet mode.
                    val tabletColW = (npCfg.screenWidthDp * 0.38f).dp.coerceIn(290.dp, 440.dp)
                    val classicUnitW = minOf(
                        npCfg.screenWidthDp * 0.34f,
                        npCfg.screenHeightDp * 0.48f,
                    ).coerceIn(250f, 390f).dp
                    val leftColW by animateDpAsState(
                        targetValue = if (tabletDiffuseMode) tabletColW else classicUnitW,
                        animationSpec = tween(420, easing = FastOutSlowInEasing),
                        label = "leftColW",
                    )

                    // Classic cover dimensions (real layout size drives both static cover & MotionCover SurfaceView).
                    val classicBaseCoverSz = minOf(classicUnitW.value, npCfg.screenHeightDp * 0.44f).dp
                    val classicIdleCoverSz = minOf(classicUnitW.value, npCfg.screenHeightDp * 0.50f).dp
                    val classicSlotSz = androidx.compose.ui.unit.lerp(classicBaseCoverSz, classicIdleCoverSz, coverGrow)
                    val coverSz = classicSlotSz * classicPlayScale

                    Box(modifier = Modifier.fillMaxSize()) {
                        // =========================================================================
                        // CAMADA 1: CAPA FULL-BLEED DIFUSA À ESQUERDA (MODO TABLET)
                        // A capa sangra nas bordas topo/esquerda/base e dissolve suavemente para a
                        // direita, mesclando-se ao DynamicBackground que serve de fundo às letras.
                        // =========================================================================
                        // Single-decoder protection for 1x1 animated covers (.m3u8):
                        // When crossfade starts on the outgoing song, freeze its motion cover to static
                        // immediately so the TV never holds 2 concurrent video decoders. Once shownArtSong
                        // switches to the incoming song, the new motion cover loads cleanly underneath.
                        val freezeOutgoingMotion = state.isCrossfading &&
                            (shownArtSong.id != song.id || !state.lastTransitionWasCrossfade)
                        val activeMotion1x1 = if (
                            MOTION_ENABLED &&
                            state.motionArtworkEnabled &&
                            !state.isInPip &&
                            !state.lowPowerMode &&
                            !state.reduceMotion &&
                            !freezeOutgoingMotion &&
                            shownArtSong.id == song.id
                        ) state.motionUrl else null
                        // During crossfade dissolve, keep the underlying cover at full opacity (fade is
                        // handled by the top Luma Dissolve layer, not by dimming the base cover).
                        val artContentAlpha = if (isArtDissolving || (state.isCrossfading && shownArtSong.id != song.id)) 1f else npContentFade.value

                        if (tabletAlpha > 0.01f) {
                            TabletDiffusedArtworkLayer(
                                coverUrl = coverUrl,
                                motionUrl = if (tabletDiffuseMode) activeMotion1x1 else null,
                                motionMaxSize = state.motionArtworkQuality.maxSize,
                                motionMaxBitrate = state.motionArtworkQuality.maxBitrate,
                                song = shownArtSong,
                                isLiveRadio = state.isLiveRadio,
                                isPlaying = state.isPlaying,
                                reduceMotion = state.reduceMotion || state.lowPowerMode,
                                contentFade = artContentAlpha,
                                layerAlpha = tabletAlpha,
                                dissolveOldBitmap = dissolvingOldArtBitmap,
                                dissolveOldUrl = dissolvingOldArtUrl,
                                dissolveProgress = artDissolveProgress.value,
                            )
                        }

                        // =========================================================================
                        // CAMADA 2: LAYOUT EM DUAS COLUNAS (CONTROLES À ESQUERDA | LETRAS À DIREITA)
                        // =========================================================================
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(
                                    start = npHPad + npAspectInset,
                                    end = npEndPad + npAspectInset,
                                    top = npVPad,
                                    bottom = npVPad,
                                )
                                .onPreviewKeyEvent { e ->
                                    if (e.type == KeyEventType.KeyDown && isNavKey(e.key)) {
                                        val now = System.currentTimeMillis()
                                        lastInteractionMs = now
                                        lastNavMs = now
                                        if (!chromeVisible) {
                                            chromeVisible = true
                                            return@onPreviewKeyEvent true
                                        }
                                    }
                                    false
                                },
                            horizontalArrangement = Arrangement.spacedBy(npGap),
                        ) {
                            // COLUNA ESQUERDA:
                            // - Modo Tablet (Difuso): capa fica livre acima e controles ficam ancorados
                            //   e alinhados exclusivamente à coluna esquerda (base coerente com as lyrics).
                            // - Modo Clássico (Quadrado): unidade visual coesa e elegante (capa quadrada
                            //   sem moldura + controles com exatamente a mesma largura).
                            Column(
                                modifier = Modifier
                                    .width(leftColW)
                                    .fillMaxHeight(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (tabletDiffuseMode) {
                                    // Deixa a capa full-bleed respirar nos ~55% superiores da esquerda.
                                    Spacer(Modifier.weight(1f))
                                } else {
                                    // Centralização vertical harmônica estilo Apple TV / iPadOS.
                                    Spacer(Modifier.weight(androidx.compose.ui.util.lerp(1.15f, 0.9f, coverGrow)))
                                }

                                // Live radio: broadcast-style LIVE badge
                                if (state.isLiveRadio) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 10.dp),
                                        contentAlignment = if (tabletDiffuseMode) Alignment.CenterStart else Alignment.Center,
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color(0xFF0091FF))
                                                .padding(horizontal = 9.dp, vertical = 3.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White))
                                            Text(
                                                androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_live_badge),
                                                color = Color.White,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 1.5.sp,
                                            )
                                        }
                                    }
                                }

                                // CAPA QUADRADA (MODO CLÁSSICO REFINADO — SEM MOLDURA, SOMBRA PROFUNDA)
                                if (!tabletDiffuseMode) {
                                    val cornerDp = if (state.artworkRounded) 18.dp else 0.dp
                                    val artShape = RoundedCornerShape(cornerDp)
                                    Box(
                                        modifier = Modifier.size(classicSlotSz),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box {
                                            Box(
                                                modifier = Modifier
                                                    .size(coverSz)
                                                    .shadow(
                                                        elevation = if (state.isPlaying) 28.dp else 14.dp,
                                                        shape = artShape,
                                                        ambientColor = Color.Black.copy(alpha = 0.72f),
                                                        spotColor = Color.Black.copy(alpha = 0.78f),
                                                    )
                                                    .clip(artShape)
                                                    .background(Color(0xFF1A1A2E))
                                                    // CompositingStrategy.Offscreen applied ONLY on the cover
                                                    // area and ONLY during the ~1.8s Luma Dissolve (zero cost outside).
                                                    .then(
                                                        if (isArtDissolving) Modifier.graphicsLayer {
                                                            compositingStrategy = CompositingStrategy.Offscreen
                                                        } else Modifier
                                                    ),
                                            ) {
                                                if (state.isLiveRadio) {
                                                    val letter = (shownArtSong.albumName.ifBlank { shownArtSong.artistName }.ifBlank { shownArtSong.title })
                                                        .trim().firstOrNull()?.uppercaseChar()?.toString() ?: "♪"
                                                    Box(
                                                        Modifier.fillMaxSize().background(
                                                            Brush.linearGradient(listOf(Color(0xFF2A2A3E), Color(0xFF14141F))),
                                                        ),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(letter, fontSize = 96.sp, fontWeight = FontWeight.Bold, color = Color(0x55FFFFFF))
                                                    }
                                                }
                                                if (coverUrl != null) {
                                                    AsyncImage(
                                                        model = ImageRequest.Builder(LocalContext.current)
                                                            .data(coverUrl)
                                                            .crossfade(if (isArtDissolving) 0 else 300)
                                                            .bitmapConfig(Bitmap.Config.ARGB_8888)
                                                            .allowRgb565(false)
                                                            .build(),
                                                        contentDescription = shownArtSong.title,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .graphicsLayer { alpha = artContentAlpha },
                                                    )
                                                }
                                                @Suppress("ConstantConditionIf")
                                                // SurfaceView punches through Compose overlays — mount only after the
                                                // 1.8s Luma Dissolve finishes (also guarantees <= 1 video decoder active).
                                                if (!tabletDiffuseMode && activeMotion1x1 != null && !isArtDissolving) {
                                                    MotionCover(
                                                        url = activeMotion1x1,
                                                        idle = 0f,
                                                        targetSizePx = 0f,
                                                        fixedBufferDp = classicIdleCoverSz,
                                                        cornerRadius = cornerDp,
                                                        playing = state.isPlaying,
                                                        maxVideoSize = state.motionArtworkQuality.maxSize,
                                                        maxVideoBitrate = state.motionArtworkQuality.maxBitrate,
                                                        modifier = Modifier.align(Alignment.Center).size(coverSz),
                                                    )
                                                }
                                                if (isArtDissolving) {
                                                    CrossfadeLumaDissolveOverlay(
                                                        oldBitmap = dissolvingOldArtBitmap,
                                                        oldUrl = dissolvingOldArtUrl,
                                                        progress = artDissolveProgress.value,
                                                        modifier = Modifier.fillMaxSize(),
                                                    )
                                                }
                                                // Reflexo especular ultra-sutil estilo Apple (sem moldura)
                                                Box(
                                                    Modifier
                                                        .fillMaxSize()
                                                        .border(0.5.dp, Color.White.copy(alpha = 0.14f), artShape),
                                                )
                                            }

                                            // Apple Music Sing slider (ao lado direito da capa quadrada no Modo Clássico)
                                            if (state.singEnabled) {
                                                SingAmountSlider(
                                                    singMix = state.singMix,
                                                    onChange = { playerVm.setSingMix(it) },
                                                    exitFocus = playFocus,
                                                    focusRequester = singFocus,
                                                    downFocus = moreFocus,
                                                    focusEligible = chromeAlpha > 0.05f,
                                                    modifier = Modifier
                                                        .align(Alignment.CenterEnd)
                                                        .offset(x = 46.dp)
                                                        .graphicsLayer { alpha = chromeAlpha * npContentFade.value },
                                                )
                                            }
                                        }
                                    }

                                    Spacer(Modifier.height(20.dp))
                                } else if (state.singEnabled) {
                                    // Apple Music Sing slider no Modo Tablet (posicionado de forma limpa à direita acima dos controles)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(bottom = 12.dp),
                                        contentAlignment = Alignment.CenterEnd,
                                    ) {
                                        SingAmountSlider(
                                            singMix = state.singMix,
                                            onChange = { playerVm.setSingMix(it) },
                                            exitFocus = playFocus,
                                            focusRequester = singFocus,
                                            downFocus = moreFocus,
                                            focusEligible = chromeAlpha > 0.05f,
                                            modifier = Modifier.graphicsLayer { alpha = chromeAlpha * npContentFade.value },
                                        )
                                    }
                                }

                                var showOptionsMenu by remember { mutableStateOf(false) }
                                var npRating by remember(song.id) { mutableStateOf(0) }
                                LaunchedEffect(song.id) { npRating = runCatching { playerVm.getRating(song) }.getOrDefault(0) }
                                var showSleepSubmenu by remember { mutableStateOf(false) }
                                var showGuestQueue by remember { mutableStateOf(false) }
                                if (showGetInfo) GetInfoDialog(song, playerVm) { showGetInfo = false }
                                if (showGuestQueue) GuestQueueDialog(
                                    guestPrefs = playerVm.guestQueuePrefs,
                                    serverUrl = guestBaseUrl,
                                    onEnsureServer = { playerVm.ensureGuestServerRunning() },
                                ) { showGuestQueue = false }
                                if (showAddTo) com.applemusicktv.ui.components.AddToDialog(playerVm, song, onDismiss = { showAddTo = false })

                                // 1. LINHA DE METADADOS (Título + Artista alinhados à esquerda, botão ⋯ à direita — estilo Apple Music)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .graphicsLayer { alpha = npContentFade.value },
                                    ) {
                                        MarqueeText(
                                            shownNpSong.title,
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            letterSpacing = (-0.4).sp,
                                            scroll = true,
                                            centerAlign = false,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        MarqueeText(
                                            shownNpSong.artistName,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (tabletDiffuseMode) Color.White.copy(alpha = 0.72f) else Color(0xFF0091FF),
                                            scroll = false,
                                            centerAlign = false,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }

                                    // Botão ⋯ (fade out junto com os controles no modo idle)
                                    if (chromeAlpha > 0.02f) {
                                        AmClickBox(
                                            onClick = {
                                                playerVm.logAction("MENU options open")
                                                showOptionsMenu = true
                                                showSleepSubmenu = false
                                            },
                                            shape = RoundedCornerShape(50),
                                            containerColor = Color(0x22FFFFFF),
                                            focusedColor = Color(0x40FFFFFF),
                                            modifier = Modifier
                                                .focusRequester(moreFocus)
                                                .size(34.dp)
                                                .graphicsLayer { alpha = chromeAlpha }
                                                .focusProperties { if (state.singEnabled && idle < 0.5f) up = singFocus },
                                        ) {
                                            Box(Modifier.fillMaxSize(), Alignment.Center) {
                                                Canvas(Modifier.size(18.dp)) {
                                                    val r = size.minDimension * 0.08f
                                                    val cy = size.height / 2f
                                                    listOf(0.24f, 0.5f, 0.76f).forEach { fx ->
                                                        drawCircle(Color.White, radius = r, center = Offset(size.width * fx, cy))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                LaunchedEffect(song.id) {
                                    if (!state.crossfadeActive && System.currentTimeMillis() - playerVm.lastManualNavMs > 2500) {
                                        parkSuppressWakeUntilMs = System.currentTimeMillis() + 1500
                                        try { playFocus.requestFocus() } catch (_: Exception) {}
                                    }
                                }

                                // During any crossfade (plain crossfade or AutoMix), temporarily replace
                                // AudioQualityBadge with the pulsing "Mixing" / "Mixando" badge.
                                val mixingNow = state.isCrossfading
                                val mixingFade by animateFloatAsState(
                                    targetValue = if (mixingNow) 1f else 0f,
                                    animationSpec = tween(380, easing = FastOutSlowInEasing),
                                    label = "mixingFade",
                                )
                                val audioQuality = state.audioQuality
                                val showMetaRow = audioQuality != null || mixingFade > 0.01f
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(if (showMetaRow) 30.dp else 10.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    val qualityAlpha = ((1f - mixingFade) * npContentFade.value).coerceIn(0f, 1f)
                                    if (audioQuality != null && qualityAlpha > 0.01f) {
                                        AudioQualityBadge(
                                            quality = audioQuality,
                                            modifier = Modifier.graphicsLayer { alpha = qualityAlpha },
                                        )
                                    }
                                    if (mixingFade > 0.01f) {
                                        MixingPill(reduceMotion = state.reduceMotion, fade = mixingFade)
                                    }
                                }

                                // 2. BARRA DE PROGRESSO (Scrubber — alinhada com a largura da coluna esquerda)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .layout { measurable, constraints ->
                                            val p = measurable.measure(constraints)
                                            val h = (p.height * chromeAlpha).toInt().coerceAtLeast(0)
                                            layout(p.width, h) { p.place(0, 0) }
                                        }
                                        .graphicsLayer {
                                            alpha = chromeAlpha
                                            translationY = (1f - chromeAlpha) * 14.dp.toPx()
                                        },
                                ) {
                                    PlayerProgressBar(
                                        progressState = smoothProgress,
                                        song = song,
                                        playFocus = playFocus,
                                        player = playerVm.player,
                                        tabletStyle = tabletDiffuseMode,
                                    )
                                }

                                // 3. CONTROLES DE REPRODUÇÃO (Prev / Play-Pause / Next — centralizados na coluna esquerda)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .layout { measurable, constraints ->
                                            val p = measurable.measure(constraints)
                                            val h = (p.height * chromeAlpha).toInt().coerceAtLeast(0)
                                            layout(p.width, h) { p.place(0, 0) }
                                        }
                                        .graphicsLayer {
                                            alpha = chromeAlpha
                                            translationY = (1f - chromeAlpha) * 18.dp.toPx()
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TransportButton(TransportIcon.Prev, onClick = playerVm::prev)
                                    TransportButton(
                                        if (state.isPlaying) TransportIcon.Pause else TransportIcon.Play,
                                        loading = state.isLoading,
                                        onClick = playerVm::togglePlayPause,
                                        large = true,
                                        modifier = Modifier.focusRequester(playFocus),
                                    )
                                    TransportButton(
                                        TransportIcon.Next,
                                        onClick = playerVm::next,
                                        modifier = Modifier
                                            .focusRequester(nextBtnFocus)
                                            .focusProperties { right = switchStyleFocus },
                                    )
                                }

                                // ⋯ options dialog
                                if (showOptionsMenu) {
                                    androidx.compose.ui.window.Dialog(
                                        onDismissRequest = { showOptionsMenu = false; showSleepSubmenu = false },
                                    ) {
                                        val menuFocus = remember { FocusRequester() }
                                        LaunchedEffect(showSleepSubmenu) {
                                            kotlinx.coroutines.delay(100)
                                            runCatching { menuFocus.requestFocus() }
                                        }
                                        Column(
                                            Modifier
                                                .width(300.dp)
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(Color(0xFF1C1C1E))
                                                .padding(vertical = 8.dp, horizontal = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(1.dp),
                                        ) {
                                            if (showSleepSubmenu) {
                                                NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_back), Modifier.focusRequester(menuFocus), icon = Glyph.BACK) { showSleepSubmenu = false }
                                                if (state.sleepTimerEndsAt != null || state.sleepAfterSong)
                                                    NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_cancel_timer)) { playerVm.cancelSleepTimer(); showOptionsMenu = false }
                                                NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_end_of_song), checked = state.sleepAfterSong) { playerVm.setSleepAfterSong(); showOptionsMenu = false }
                                                listOf(15, 30, 45, 60).forEach { min ->
                                                    NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_minutes_fmt, min)) { playerVm.setSleepTimer(min); showOptionsMenu = false }
                                                }
                                            } else {
                                                Row(
                                                    Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    NpToggleIcon(Glyph.SHUFFLE, active = state.isShuffled, modifier = Modifier.weight(1f).focusRequester(menuFocus)) { playerVm.toggleShuffle() }
                                                    NpToggleIcon(
                                                        if (state.repeatMode == RepeatMode.One) Glyph.REPEAT_ONE else Glyph.REPEAT,
                                                        active = state.repeatMode != RepeatMode.Off,
                                                        modifier = Modifier.weight(1f),
                                                    ) { playerVm.toggleRepeat() }
                                                    NpToggleIcon(Glyph.HEART, active = npRating == 1, modifier = Modifier.weight(1f)) {
                                                        val nv = if (npRating == 1) 0 else 1; npRating = nv; playerVm.rateSong(song, nv); showOptionsMenu = false
                                                    }
                                                    NpToggleIcon(Glyph.HEART_SLASH, active = npRating == -1, modifier = Modifier.weight(1f)) {
                                                        val nv = if (npRating == -1) 0 else -1; npRating = nv; playerVm.rateSong(song, nv); showOptionsMenu = false
                                                    }
                                                }
                                                val timerOn = state.sleepAfterSong || state.sleepTimerEndsAt != null
                                                Spacer(Modifier.height(4.dp))
                                                Row(
                                                    Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 2.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    NpToggleIcon(Glyph.WAND_RAYS, active = state.autoMixEnabled, modifier = Modifier.weight(1f)) { playerVm.toggleAutoMix() }
                                                    NpToggleIcon(Glyph.INFINITY, active = state.autoplayEnabled, modifier = Modifier.weight(1f)) { playerVm.toggleAutoplay() }
                                                    NpToggleIcon(Glyph.MIC_SING, active = state.singEnabled, modifier = Modifier.weight(1f)) { playerVm.toggleSing() }
                                                    NpToggleIcon(Glyph.MOON, active = timerOn, modifier = Modifier.weight(1f)) { showSleepSubmenu = true }
                                                }
                                                // ── Visual Style ──
                                                NpMenuDivider()
                                                NpMenuItem(
                                                    label = androidx.compose.ui.res.stringResource(if (tabletDiffuseMode) com.applemusicktv.R.string.np_visual_tablet else com.applemusicktv.R.string.np_visual_classic),
                                                    icon = Glyph.MUSIC_NOTE_TV,
                                                    checked = tabletDiffuseMode,
                                                ) {
                                                    playerVm.toggleTabletDiffuseMode()
                                                    showOptionsMenu = false
                                                }
                                                if (state.lyrics.isNotEmpty()) {
                                                    NpMenuDivider()
                                                    NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_fullscreen_lyrics), icon = Glyph.LYRICS) { fullScreenLyrics = true; showOptionsMenu = false }
                                                    NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_romanized_lyrics), icon = Glyph.LYRICS, checked = state.lyricsRomanize) { playerVm.toggleLyricsRomanize() }
                                                    NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_translate_lyrics), icon = Glyph.TRANSLATE, checked = state.translateLyrics) { playerVm.toggleTranslateLyrics() }
                                                }
                                                NpMenuDivider()
                                                NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_add_to_playlist), icon = Glyph.ADD_TO) { showAddTo = true; showOptionsMenu = false }
                                                NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_get_info), icon = Glyph.INFO) { playerVm.logAction("MENU get-info open"); showGetInfo = true; showOptionsMenu = false }
                                                if (song.artistId != null) NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_go_to_artist), icon = Glyph.ARTIST) { onArtistClick(song.artistId); showOptionsMenu = false }
                                                if (song.albumId != null) NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_go_to_album), icon = Glyph.ALBUM) { onAlbumClick(song.albumId); showOptionsMenu = false }
                                                NpMenuDivider()
                                                if (guestEnabled) NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_guest_queue), icon = Glyph.QUEUE) { playerVm.logAction("MENU guest-queue open"); showGuestQueue = true; showOptionsMenu = false }
                                                NpMenuItem(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_start_screensaver), icon = Glyph.MUSIC_NOTE_TV) { lastInteractionMs = System.currentTimeMillis(); screensaverOn = true; showOptionsMenu = false }
                                            }
                                        }
                                    }
                                }

                                if (tabletDiffuseMode) {
                                    // Pequeno respiro inferior coerente com a base das lyrics.
                                    Spacer(Modifier.height(10.dp))
                                } else {
                                    Spacer(Modifier.weight(1f))
                                }
                            }

                            // COLUNA DIREITA: LETRAS SINCRONIZADAS OU FILA DE REPRODUÇÃO
                            var rightFocused by remember { mutableStateOf(false) }
                            val hintAlpha by animateFloatAsState(
                                if (state.showNowPlayingInfo && rightFocused) 1f else 0f,
                                tween(250),
                                label = "panelHint",
                            )
                            val showingLyrics = !showQueue && state.lyrics.isNotEmpty()
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .graphicsLayer { alpha = if (showingLyrics) 1f else chromeAlpha },
                            ) {
                                val label = when {
                                    state.isLiveRadio -> ""
                                    showQueue -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_hint_queue_menu)
                                    state.lyrics.isNotEmpty() -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_hint_lyrics_menu)
                                    else -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_hint_menu_queue)
                                }
                                Text(
                                    label,
                                    fontSize = 10.sp,
                                    color = Color(0x99FFFFFF),
                                    modifier = Modifier
                                        .align(Alignment.End)
                                        .padding(bottom = 6.dp)
                                        .graphicsLayer { alpha = hintAlpha },
                                )

                                val lyricFade = remember { androidx.compose.animation.core.Animatable(1f) }
                                var shownSongId by remember { mutableStateOf(state.currentSong?.id) }
                                var shownLyr by remember { mutableStateOf(state.lyrics) }
                                var shownCredits by remember { mutableStateOf(state.lyricsCredits) }
                                var shownOrigin by remember { mutableStateOf(state.lyricsOrigin) }
                                var shownMaker by remember { mutableStateOf(state.lyricsMaker) }
                                var shownUploader by remember { mutableStateOf(state.lyricsUploader) }
                                var shownTranslation by remember { mutableStateOf(state.lyricsTranslation) }
                                var shownTranslationBg by remember { mutableStateOf(state.lyricsTranslationBg) }
                                var frozenLyricMs by remember { mutableLongStateOf(0L) }
                                var lyricsBlankUntil by remember { mutableLongStateOf(0L) }
                                val lyricsTransitioning = shownSongId != state.currentSong?.id || state.crossfadeActive

                                LaunchedEffect(lyricsTransitioning) {
                                    if (lyricsTransitioning) return@LaunchedEffect
                                    while (true) {
                                        frozenLyricMs = smoothProgress.value
                                        kotlinx.coroutines.delay(500)
                                    }
                                }
                                val lyricProgress = remember {
                                    derivedStateOf {
                                        if (shownSongId == state.currentSong?.id && !state.crossfadeActive && !state.isLoading)
                                            smoothProgress.value else frozenLyricMs
                                    }
                                }
                                LaunchedEffect(state.currentSong?.id) {
                                    if (shownSongId == state.currentSong?.id) return@LaunchedEffect
                                    lyricFade.snapTo(0f)
                                    shownSongId = state.currentSong?.id
                                    shownLyr = emptyList(); shownTranslation = emptyList(); shownTranslationBg = emptyList()
                                    shownCredits = emptyList(); shownOrigin = null; shownMaker = null; shownUploader = null
                                    lyricsBlankUntil = android.os.SystemClock.uptimeMillis() + 500L
                                    kotlinx.coroutines.delay(500)
                                    if (state.currentSong?.id != shownSongId) return@LaunchedEffect
                                    if (state.lyrics.isNotEmpty() && state.lyricsLoaded) {
                                        shownLyr = state.lyrics; shownCredits = state.lyricsCredits
                                        shownOrigin = state.lyricsOrigin; shownMaker = state.lyricsMaker
                                        shownUploader = state.lyricsUploader; shownTranslation = state.lyricsTranslation; shownTranslationBg = state.lyricsTranslationBg
                                        lyricFade.animateTo(1f, tween(320))
                                    }
                                }
                                LaunchedEffect(state.lyrics, state.lyricsLoaded) {
                                    if (state.currentSong?.id == shownSongId && state.lyrics.isNotEmpty()) {
                                        val wait = lyricsBlankUntil - android.os.SystemClock.uptimeMillis()
                                        if (wait > 0) kotlinx.coroutines.delay(wait)
                                        if (state.currentSong?.id != shownSongId) return@LaunchedEffect
                                        shownLyr = state.lyrics; shownCredits = state.lyricsCredits
                                        shownOrigin = state.lyricsOrigin; shownMaker = state.lyricsMaker
                                        shownUploader = state.lyricsUploader; shownTranslation = state.lyricsTranslation; shownTranslationBg = state.lyricsTranslationBg
                                        if (lyricFade.value < 1f) lyricFade.animateTo(1f, tween(450))
                                    }
                                }
                                LaunchedEffect(state.lyricsCredits, state.lyricsOrigin, state.lyricsMaker, state.lyricsUploader) {
                                    if (state.currentSong?.id == shownSongId) {
                                        shownCredits = state.lyricsCredits; shownOrigin = state.lyricsOrigin
                                        shownMaker = state.lyricsMaker; shownUploader = state.lyricsUploader
                                    }
                                }
                                LaunchedEffect(state.lyricsTranslation) {
                                    if (state.currentSong?.id == shownSongId) {
                                        shownTranslation = state.lyricsTranslation
                                        shownTranslationBg = state.lyricsTranslationBg
                                    }
                                }
                                LaunchedEffect(state.crossfadeActive) {
                                    if (state.crossfadeActive) lyricFade.animateTo(0f, tween(400))
                                }

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .fillMaxHeight()
                                        .onFocusChanged { rightFocused = it.hasFocus },
                                ) {
                                    if (state.isLiveRadio) {
                                        // Live radio: no Up Next and no synced lyrics.
                                    } else if (showQueue) {
                                        QueuePanel(
                                            queue = state.queue,
                                            currentIndex = state.queueIndex,
                                            userQueue = state.userQueue,
                                            onSelect = { idx -> playerVm.playFromQueue(idx) },
                                            onSelectUserQueue = { idx -> playerVm.playFromUserQueue(idx) },
                                            onMove = { from, to -> playerVm.moveQueueItem(from, to) },
                                            leftFocus = playFocus,
                                        )
                                    } else if (shownLyr.isNotEmpty()) {
                                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = lyricFade.value }) {
                                            val creditsOn = state.showLyricsCredits
                                            SpicyLyricsPanel(
                                                lyrics = shownLyr,
                                                credits = if (creditsOn) shownCredits else emptyList(),
                                                progressState = lyricProgress,
                                                offsetMs = state.avLyricsMs,
                                                onSeek = { ms -> playerVm.seekToMs(ms) },
                                                fontScale = state.lyricsScale,
                                                isPlaying = state.isPlaying,
                                                richMotion = !state.lowPowerMode && !state.reduceMotion,
                                                origin = if (creditsOn) shownOrigin else null,
                                                maker = if (creditsOn) shownMaker else null,
                                                uploader = if (creditsOn) shownUploader else null,
                                                dpadFocus = lyricsFocus,
                                                escapeFocus = playFocus,
                                                romanize = state.lyricsRomanize,
                                                translations = shownTranslation,
                                                translationsBg = shownTranslationBg,
                                                translateNonLatinOnly = state.translateNonLatinOnly,
                                                romanizeReloadKey = state.jaPackDownloading,
                                                durationMs = state.currentSong?.durationMs ?: 0L,
                                                autoScrollUnsynced = state.autoScrollUnsynced,
                                                smoothScroll = state.smoothLyricScroll,
                                                earlyScrollMs = state.earlyScrollMs,
                                                seekFadeComp = state.seekFadeComp,
                                            )
                                        }
                                    } else if (state.lyricsLoaded) {
                                        var showNoLyrics by remember(shownSongId) { mutableStateOf(false) }
                                        val noLyrAlpha = remember(shownSongId) { androidx.compose.animation.core.Animatable(1f) }
                                        LaunchedEffect(shownSongId) {
                                            kotlinx.coroutines.delay(1_200)
                                            showNoLyrics = true
                                            kotlinx.coroutines.delay(10_000)
                                            noLyrAlpha.animateTo(0f, tween(700))
                                        }
                                        if (showNoLyrics) {
                                            Text(
                                                androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.no_lyrics_found),
                                                fontSize = 16.sp,
                                                color = Color(0xFF8E8E93),
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.align(Alignment.Center).graphicsLayer { alpha = noLyrAlpha.value },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Clock & sleep info drawn ON TOP of the diffused artwork so it's always readable.
        if (state.showNowPlayingInfo) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 28.dp, top = 10.dp)
                    .graphicsLayer { alpha = chromeAlpha },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (sleepLabel != null) {
                    Text(
                        sleepLabel,
                        style = TextStyle(
                            fontSize = 15.sp,
                            color = Color(0xCCFFFFFF),
                            shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f),
                        ),
                    )
                }
                Text(
                    clockText,
                    style = TextStyle(
                        fontSize = 15.sp,
                        color = Color(0xCCFFFFFF),
                        shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f),
                    ),
                )
            }
        }

        // Guest Corner QR drawn ON TOP of the diffused artwork layer.
        if ((guestOn || qrAlpha > 0.01f) && guestToken.isNotBlank() && guestBaseUrl.isNotBlank()) {
            val accent = rememberArtworkPalette(song.artworkUrl(256), seed = song.id).firstOrNull() ?: Color(0xFF0091FF)
            GuestCornerQr(
                url = "$guestBaseUrl/guest?t=$guestToken",
                accent = accent,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 12.dp, top = 10.dp)
                    .graphicsLayer { alpha = qrAlpha },
            )
        }

        // Bottom-right switcher: Visual Style (Tablet Difuso / Clássico Quadrado) + Lyrics + Queue.
        if (npMode == 0 && chromeAlpha > 0.02f) {
            val hasLyrics = state.lyrics.isNotEmpty()
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 18.dp)
                    .graphicsLayer { alpha = chromeAlpha },
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    NpStyleSwitchButton(
                        tabletDiffuse = tabletDiffuseMode,
                        focus = switchStyleFocus,
                        leftFocus = nextBtnFocus,
                        rightFocus = if (hasLyrics) switchLyricsFocus else switchQueueFocus,
                    ) {
                        playerVm.logAction("SWITCH visual_mode=${!tabletDiffuseMode}")
                        playerVm.toggleTabletDiffuseMode()
                    }
                    if (hasLyrics) {
                        NpSwitchButton(
                            Glyph.LYRICS,
                            active = !showQueue,
                            focus = switchLyricsFocus,
                            leftFocus = switchStyleFocus,
                            rightFocus = switchQueueFocus,
                        ) {
                            playerVm.logAction("SWITCH lyrics")
                            if (showQueue) navVm.toggleQueuePanel()
                        }
                    }
                    NpSwitchButton(
                        Glyph.QUEUE,
                        active = showQueue,
                        focus = switchQueueFocus,
                        leftFocus = if (hasLyrics) switchLyricsFocus else switchStyleFocus,
                        rightFocus = moreFocus,
                    ) {
                        playerVm.logAction("SWITCH queue")
                        if (!showQueue) navVm.toggleQueuePanel()
                    }
                }
            }
        }

        // Touch-to-wake overlay while chrome is auto-hidden.
        if (!screensaverOn && !chromeVisible) {
            Box(
                Modifier.fillMaxSize().clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                ) {
                    val now = System.currentTimeMillis()
                    lastInteractionMs = now; lastNavMs = now; chromeVisible = true
                },
            )
        }

        if (!screensaverOn) {
            NextUpToast(
                progressState = smoothProgress,
                durationMs = song.durationMs,
                nextTitle = (state.userQueue.firstOrNull() ?: state.queue.getOrNull(state.queueIndex + 1))?.title,
                songKey = song.id,
            )
        }
    }
}

/**
 * Capa full-bleed na metade esquerda (estilo iPadOS / Apple Music Tablet) com máscara de difusão
 * horizontal suave (`BlendMode.DstIn`) que derrete a borda direita diretamente no fundo dinâmico
 * das letras, acompanhada de um gradiente escuro inferior esquerdo para leitura dos controles.
 */
@Composable
private fun BoxScope.TabletDiffusedArtworkLayer(
    coverUrl: String?,
    motionUrl: String?,
    motionMaxSize: Int,
    motionMaxBitrate: Int,
    song: com.applemusicktv.data.model.Song,
    isLiveRadio: Boolean,
    isPlaying: Boolean,
    reduceMotion: Boolean,
    contentFade: Float,
    layerAlpha: Float,
    dissolveOldBitmap: androidx.compose.ui.graphics.ImageBitmap? = null,
    dissolveOldUrl: String? = null,
    dissolveProgress: Float = 0f,
) {
    // Debounce breve em `isPlaying` para não dar tranco no Ken Burns ou no vídeo ao trocar de faixa.
    var stablePlaying by remember { mutableStateOf(isPlaying) }
    LaunchedEffect(isPlaying) {
        if (isPlaying) stablePlaying = true
        else {
            kotlinx.coroutines.delay(1000)
            if (!isPlaying) stablePlaying = false
        }
    }
    var motionReady by remember(motionUrl) { mutableStateOf(false) }
    val hasActiveMotion = motionUrl != null && motionReady
    val animateArt = stablePlaying && !reduceMotion && !hasActiveMotion
    val infinite = rememberInfiniteTransition(label = "tabletKenBurns")
    val kbScaleLive by infinite.animateFloat(
        initialValue = 1.02f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(tween(22_000, easing = LinearEasing), AnimRepeatMode.Reverse),
        label = "kbScale",
    )
    val kbShiftLive by infinite.animateFloat(
        initialValue = -0.012f,
        targetValue = 0.012f,
        animationSpec = infiniteRepeatable(tween(26_000, easing = LinearEasing), AnimRepeatMode.Reverse),
        label = "kbShift",
    )
    var frozenScale by remember { mutableFloatStateOf(1.03f) }
    var frozenShift by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animateArt) {
        if (!animateArt) {
            frozenScale = kbScaleLive
            frozenShift = kbShiftLive
        }
    }
    val artScale = when {
        hasActiveMotion -> 1f
        animateArt -> kbScaleLive
        else -> frozenScale
    }
    val artShift = when {
        hasActiveMotion -> 0f
        animateArt -> kbShiftLive
        else -> frozenShift
    }

    // 1. Capa Full-Bleed à esquerda (58% da largura) com difusão progressiva para a direita
    Box(
        modifier = Modifier
            .align(Alignment.CenterStart)
            .fillMaxHeight()
            .fillMaxWidth(0.58f)
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = layerAlpha
            }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.00f to Color.Black,
                        0.46f to Color.Black,
                        0.66f to Color.Black.copy(alpha = 0.62f),
                        0.84f to Color.Black.copy(alpha = 0.18f),
                        1.00f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    ) {
        if (isLiveRadio) {
            val letter = (song.albumName.ifBlank { song.artistName }.ifBlank { song.title })
                .trim().firstOrNull()?.uppercaseChar()?.toString() ?: "♪"
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Brush.linearGradient(listOf(Color(0xFF2A2A3E), Color(0xFF14141F)))),
                contentAlignment = Alignment.Center,
            ) {
                Text(letter, fontSize = 140.sp, fontWeight = FontWeight.Bold, color = Color(0x38FFFFFF))
            }
        }
        if (coverUrl != null) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(coverUrl)
                    .crossfade(350)
                    .bitmapConfig(Bitmap.Config.ARGB_8888)
                    .allowRgb565(false)
                    .build(),
                contentDescription = song.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = contentFade
                        scaleX = artScale
                        scaleY = artScale
                        translationX = size.width * artShift
                    },
            )
        }
        if (motionUrl != null && !isLiveRadio) {
            TabletDiffusedMotionCover(
                url = motionUrl,
                maxVideoSize = motionMaxSize,
                maxVideoBitrate = motionMaxBitrate,
                isPlaying = stablePlaying,
                contentFade = contentFade,
                onReady = { motionReady = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (dissolveProgress > 0.005f && (dissolveOldBitmap != null || dissolveOldUrl != null)) {
            CrossfadeLumaDissolveOverlay(
                oldBitmap = dissolveOldBitmap,
                oldUrl = dissolveOldUrl,
                progress = dissolveProgress,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }

    // 2. Scrim suave inferior esquerdo (atrás do título, barra de progresso e botões)
    Box(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth(0.58f)
            .fillMaxHeight(0.54f)
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = layerAlpha
            }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.horizontalGradient(
                        0.00f to Color.Black,
                        0.66f to Color.Black,
                        1.00f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
            .background(
                Brush.verticalGradient(
                    0.00f to Color.Transparent,
                    0.42f to Color.Black.copy(alpha = 0.48f),
                    1.00f to Color.Black.copy(alpha = 0.84f),
                ),
            ),
    )
}

/**
 * Capa animada 1x1 otimizada para Android TV / Fire TV dentro da camada difusa do Modo Tablet.
 * Usa `TextureView` (em vez de `SurfaceView`) para participar da máscara horizontal `BlendMode.DstIn`
 * sem recorte seco na borda direita, mantendo proporção 1x1 via `Matrix` (center-crop), teto de
 * resolução configurável (540p / 720p / 1080p @ 30fps), sem decodificador de áudio e pausa automática.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun TabletDiffusedMotionCover(
    url: String,
    maxVideoSize: Int,
    maxVideoBitrate: Int,
    isPlaying: Boolean,
    contentFade: Float,
    onReady: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var ready by remember(url) { mutableStateOf(false) }
    var videoAspect by remember(url) { mutableFloatStateOf(1f) }
    val aspectHolder = remember(url) { floatArrayOf(1f) }
    var textureViewRef by remember(url) { mutableStateOf<android.view.TextureView?>(null) }

    fun applyCenterCrop(view: android.view.TextureView, aspect: Float) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 1f || vh <= 1f || aspect <= 0.1f) return
        val viewAspect = vw / vh
        val sx: Float
        val sy: Float
        if (aspect > viewAspect) {
            sx = aspect / viewAspect
            sy = 1f
        } else {
            sx = 1f
            sy = viewAspect / aspect
        }
        val matrix = android.graphics.Matrix()
        matrix.setScale(sx, sy, vw / 2f, vh / 2f)
        view.setTransform(matrix)
    }

    val selector = remember(url) {
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setMaxVideoSize(maxVideoSize, maxVideoSize)
                .setMaxVideoBitrate(maxVideoBitrate)
                .setMaxVideoFrameRate(30)
                .setForceHighestSupportedBitrate(true)
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                .build()
        }
    }

    LaunchedEffect(selector, maxVideoSize, maxVideoBitrate) {
        selector.parameters = selector.buildUponParameters()
            .setMaxVideoSize(maxVideoSize, maxVideoSize)
            .setMaxVideoBitrate(maxVideoBitrate)
            .setMaxVideoFrameRate(30)
            .setForceHighestSupportedBitrate(true)
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
            .build()
    }

    val exo = remember(url) {
        androidx.media3.exoplayer.ExoPlayer.Builder(context)
            .setTrackSelector(selector)
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1_500, 6_000, 500, 1_000)
                    .build(),
            )
            .build().apply {
                setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
                volume = 0f
                playWhenReady = isPlaying
                addListener(object : androidx.media3.common.Player.Listener {
                    override fun onRenderedFirstFrame() {
                        ready = true
                    }

                    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                        if (videoSize.height > 0) {
                            val a = (videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                                .coerceIn(0.3f, 3f)
                            aspectHolder[0] = a
                            videoAspect = a
                            textureViewRef?.let { applyCenterCrop(it, a) }
                        }
                    }
                })
                prepare()
            }
    }

    LaunchedEffect(exo, isPlaying) {
        exo.playWhenReady = isPlaying
    }

    DisposableEffect(lifecycleOwner, exo) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    ready = false
                    exo.pause()
                }
                Lifecycle.Event.ON_RESUME -> {
                    ready = false
                    exo.playWhenReady = isPlaying
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            textureViewRef?.let { runCatching { exo.clearVideoTextureView(it) } }
            exo.release()
        }
    }

    // Watchdog leve para recuperação caso o decodificador da TV entre em contenção transitória.
    LaunchedEffect(url) {
        var tries = 0
        while (!ready && tries < 2) {
            kotlinx.coroutines.delay(2500)
            if (!ready && exo.playbackState == androidx.media3.common.Player.STATE_IDLE) {
                tries++
                runCatching {
                    exo.setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                    exo.prepare()
                    exo.playWhenReady = isPlaying
                }
            }
        }
    }

    LaunchedEffect(ready) {
        if (ready) onReady()
    }

    val readyFade by animateFloatAsState(
        targetValue = if (ready) 1f else 0f,
        animationSpec = tween(500, easing = FastOutSlowInEasing),
        label = "tabletMotionFade",
    )

    key(url) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.view.TextureView(ctx).apply {
                    isOpaque = false
                    layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                        applyCenterCrop(this, aspectHolder[0])
                    }
                    textureViewRef = this
                    exo.setVideoTextureView(this)
                }
            },
            update = { view ->
                applyCenterCrop(view, videoAspect)
            },
            modifier = modifier.graphicsLayer {
                alpha = (readyFade * contentFade).coerceIn(0f, 1f)
            },
        )
    }
}

/**
 * Botão compacto no canto inferior direito para alternar ao vivo entre:
 * - Modo Tablet (Difuso): ícone de capa sangrada à esquerda + linhas de letra à direita
 * - Modo Clássico (Quadrado): ícone de card quadrado à esquerda + linhas de letra à direita
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun NpStyleSwitchButton(
    tabletDiffuse: Boolean,
    focus: FocusRequester,
    leftFocus: FocusRequester? = null,
    rightFocus: FocusRequester? = null,
    onClick: () -> Unit,
) {
    AmClickBox(
        onClick = onClick,
        modifier = Modifier
            .size(36.dp)
            .focusRequester(focus)
            .focusProperties {
                if (leftFocus != null) left = leftFocus
                if (rightFocus != null) right = rightFocus
            },
        shape = RoundedCornerShape(12.dp),
        containerColor = if (tabletDiffuse) Color(0x3DFFFFFF) else Color.Transparent,
        focusedColor = if (tabletDiffuse) Color(0x66FFFFFF) else Color(0x29FFFFFF),
        focusedScale = 1.08f,
    ) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            val tint = if (tabletDiffuse) Color.White else Color(0x99FFFFFF)
            Canvas(Modifier.size(18.dp)) {
                val w = size.width
                val h = size.height
                val stroke = 1.5.dp.toPx()
                // Moldura externa da tela de TV
                drawRoundRect(
                    color = tint.copy(alpha = 0.72f),
                    topLeft = Offset(0f, h * 0.14f),
                    size = Size(w, h * 0.72f),
                    cornerRadius = CornerRadius(3.dp.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                )
                if (tabletDiffuse) {
                    // Metade esquerda preenchida com gradiente difuso (Modo Tablet)
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            0f to tint,
                            0.65f to tint.copy(alpha = 0.65f),
                            1f to Color.Transparent,
                            startX = stroke,
                            endX = w * 0.62f,
                        ),
                        topLeft = Offset(stroke, h * 0.14f + stroke),
                        size = Size(w * 0.56f, h * 0.72f - stroke * 2f),
                        cornerRadius = CornerRadius(2.dp.toPx()),
                    )
                } else {
                    // Quadradinho limpo à esquerda (Modo Clássico)
                    drawRoundRect(
                        color = tint,
                        topLeft = Offset(w * 0.14f, h * 0.28f),
                        size = Size(w * 0.30f, w * 0.30f),
                        cornerRadius = CornerRadius(1.8.dp.toPx()),
                    )
                }
                // Linhas de lyrics à direita
                val lx = w * 0.58f
                val rx = w * 0.86f
                drawLine(tint.copy(alpha = 0.85f), Offset(lx, h * 0.38f), Offset(rx, h * 0.38f), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(tint.copy(alpha = 0.55f), Offset(lx, h * 0.54f), Offset(rx - w * 0.06f, h * 0.54f), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(tint.copy(alpha = 0.45f), Offset(lx, h * 0.68f), Offset(rx - w * 0.12f, h * 0.68f), strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
    }
}

/**
 * Small "Next: …" toast, bottom-right, that fades in ~15s before the track switches.
 */
@Composable
private fun BoxScope.NextUpToast(
    progressState: androidx.compose.runtime.State<Long>,
    durationMs: Long,
    nextTitle: String?,
    songKey: String,
) {
    val rawShow by remember(durationMs, nextTitle) {
        derivedStateOf {
            nextTitle != null && durationMs > 0L && (durationMs - progressState.value) in 1_000L..15_000L
        }
    }
    var shownTitle by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(songKey) { shownTitle = null }
    LaunchedEffect(rawShow, songKey) {
        if (!rawShow) { shownTitle = null; return@LaunchedEffect }
        kotlinx.coroutines.delay(400)
        if (rawShow) shownTitle = nextTitle
    }
    val alpha by animateFloatAsState(if (shownTitle != null) 1f else 0f, tween(300), label = "nextToast")
    val title = shownTitle
    if (alpha <= 0.01f || title == null) return
    Column(
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 30.dp, bottom = 60.dp)
            .graphicsLayer { this.alpha = alpha }
            .background(Color(0xE6161616), RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_next_toast), style = TextStyle(fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0091FF), letterSpacing = 1.5.sp))
        Text(title, maxLines = 1, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White))
    }
}

@Composable
private fun AmbientScreensaver(
    song: com.applemusicktv.data.model.Song,
    onWake: () -> Unit,
) {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(fr)
            .focusable()
            .onKeyEvent { onWake(); true }
            .clickable { onWake() },
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.68f)))
        Row(
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 64.dp, bottom = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val coverSize = 96.dp
            Box(Modifier.size(coverSize).clip(RoundedCornerShape(12.dp))) {
                if (song.artworkUrl != null) {
                    AsyncImage(
                        model = song.artworkUrl(240),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column {
                Text(song.title, maxLines = 1, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White, shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 10f)))
                Text(song.artistName, maxLines = 1, style = TextStyle(fontSize = 14.sp, color = Color(0xCCFFFFFF), shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 10f)))
            }
        }
    }
}

@Composable
private fun FullScreenLyrics(
    lyrics: List<LyricLine>,
    progressState: androidx.compose.runtime.State<Long>,
    offsetMs: Long,
    song: com.applemusicktv.data.model.Song,
    isPlaying: Boolean,
    onSeek: (Long) -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onBack: () -> Unit,
    translations: List<String> = emptyList(),
    translationsBg: List<String> = emptyList(),
    lyricsScale: Float = 1f,
    richMotion: Boolean = true,
    credits: List<String> = emptyList(),
    origin: String? = null,
    maker: com.applemusicktv.data.network.LyricsCreditDto? = null,
    uploader: com.applemusicktv.data.network.LyricsCreditDto? = null,
    romanize: Boolean = false,
    romanizeReloadKey: Any = Unit,
    translateNonLatinOnly: Boolean = false,
) {
    val playFocus = remember { FocusRequester() }
    val lyricsFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        repeat(8) {
            if (runCatching { playFocus.requestFocus() }.isSuccess) return@LaunchedEffect
            kotlinx.coroutines.delay(50)
        }
    }

    var lastInputMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var controlsVisible by remember { mutableStateOf(true) }
    LaunchedEffect(lastInputMs) { kotlinx.coroutines.delay(5000); controlsVisible = false }
    val ctlAlpha by animateFloatAsState(if (controlsVisible) 1f else 0f, tween(400), label = "fsControls")

    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent {
            lastInputMs = System.currentTimeMillis(); controlsVisible = true; false
        },
    ) {
        Column(Modifier.fillMaxSize().padding(start = 72.dp, end = 128.dp, top = 36.dp, bottom = 120.dp)) {
            SpicyLyricsPanel(
                lyrics = lyrics,
                credits = credits,
                progressState = progressState,
                offsetMs = offsetMs,
                onSeek = onSeek,
                fontScale = 0.85f * lyricsScale,
                isPlaying = isPlaying,
                richMotion = richMotion,
                origin = origin,
                maker = maker,
                uploader = uploader,
                dpadFocus = lyricsFocus,
                escapeFocus = playFocus,
                romanize = romanize,
                romanizeReloadKey = romanizeReloadKey,
                translations = translations,
                translationsBg = translationsBg,
                translateNonLatinOnly = translateNonLatinOnly,
                durationMs = song.durationMs,
            )
        }
        Row(
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 64.dp, bottom = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (song.artworkUrl != null) {
                AsyncImage(
                    model = song.artworkUrl(160),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)),
                )
            }
            Column {
                Text(song.title, maxLines = 1, style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White, shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 10f)))
                Text(song.artistName, maxLines = 1, style = TextStyle(fontSize = 14.sp, color = Color(0xCCFFFFFF), shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 10f)))
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 56.dp, bottom = 40.dp)
                .graphicsLayer { alpha = ctlAlpha },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            AmClickBox(
                onClick = onBack,
                shape = RoundedCornerShape(10.dp),
                containerColor = Color.Transparent,
                focusedColor = Color(0x22FFFFFF),
                focusedScale = 1.10f,
                modifier = Modifier.size(40.dp),
            ) {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    com.applemusicktv.ui.components.Icon(Glyph.BACK, size = 20.dp, color = Color.White)
                }
            }
            TransportButton(TransportIcon.Prev, onClick = onPrev)
            TransportButton(if (isPlaying) TransportIcon.Pause else TransportIcon.Play, onClick = onPlayPause, modifier = Modifier.focusRequester(playFocus))
            TransportButton(TransportIcon.Next, onClick = onNext)
        }
    }
}

@Composable
private fun rememberSmoothProgressMs(reportedMs: Long, isPlaying: Boolean): androidx.compose.runtime.State<Long> {
    val anchorRealMs = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val anchorPosMs = remember { mutableLongStateOf(reportedMs) }
    val smoothMs = remember { mutableLongStateOf(reportedMs) }

    LaunchedEffect(reportedMs) {
        anchorPosMs.longValue = reportedMs
        anchorRealMs.longValue = System.currentTimeMillis()
        smoothMs.longValue = reportedMs
    }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        anchorPosMs.longValue = reportedMs
        anchorRealMs.longValue = System.currentTimeMillis()
        smoothMs.longValue = reportedMs
        while (isActive) {
            withFrameMillis {
                smoothMs.longValue = anchorPosMs.longValue + (System.currentTimeMillis() - anchorRealMs.longValue)
            }
        }
    }

    return smoothMs
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SingAmountSlider(
    singMix: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    exitFocus: FocusRequester? = null,
    focusRequester: FocusRequester? = null,
    downFocus: FocusRequester? = null,
    focusEligible: Boolean = true,
) {
    var focused by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val value = singMix.coerceIn(0f, 1f)
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    var boxH by remember { mutableStateOf(1) }
    fun confirm() {
        editing = false
        if (exitFocus != null) runCatching { exitFocus.requestFocus() } else focusManager.clearFocus()
    }
    val highlighted = focused
    Surface(
        onClick = { if (editing) confirm() else editing = true },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(18.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            focusedContainerColor = Color.Transparent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        border = ClickableSurfaceDefaults.border(
            border = Border(BorderStroke(0.dp, Color.Transparent)),
            focusedBorder = Border(BorderStroke(0.dp, Color.Transparent)),
        ),
        modifier = modifier
            .size(36.dp, 110.dp)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusProperties { canFocus = focusEligible; if (downFocus != null) down = downFocus }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionUp -> if (editing) { onChange((value + 0.1f).coerceIn(0f, 1f)); true } else false
                    Key.DirectionDown -> if (editing) { onChange((value - 0.1f).coerceIn(0f, 1f)); true } else false
                    Key.Back -> if (editing) { editing = false; true } else { confirm(); true }
                    else -> false
                }
            }
            .onFocusChanged {
                android.util.Log.d("NowPlayingFocus", "SING focused=${it.isFocused} hasFocus=${it.hasFocus}")
                focused = it.isFocused; if (!it.isFocused) editing = false
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(18.dp))
                .background(if (editing) Color(0x660091FF) else Color(0x40000000))
                .onSizeChanged { boxH = it.height.coerceAtLeast(1) }
                .pointerInput(Unit) {
                    detectTapGestures { pos -> onChange((1f - pos.y / boxH).coerceIn(0f, 1f)) }
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures { change, _ ->
                        onChange((1f - change.position.y / boxH).coerceIn(0f, 1f)); change.consume()
                    }
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight((value * 100).toInt().coerceIn(0, 100) / 100f)
                    .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomStart = 18.dp, bottomEnd = 18.dp))
                    .background(if (editing) Color(0xFF5CB8FF) else if (highlighted) Color(0xFF33A7FF) else Color(0xFF0091FF)),
            )
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                com.applemusicktv.ui.components.Icon(Glyph.MIC_SING, size = 14.dp, color = Color.White, modifier = Modifier.padding(top = 9.dp))
                Spacer(Modifier.weight(1f))
                Text("${(value * 100).toInt()}%", fontSize = 10.sp, color = Color.White, modifier = Modifier.padding(bottom = 7.dp))
            }
        }
        if (highlighted || editing) {
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (editing) Color(0x400091FF) else Color.White.copy(alpha = 0.22f))
                    .border(1.dp, if (editing) Color(0xFF0091FF) else Color.White.copy(alpha = 0.72f), RoundedCornerShape(18.dp)),
            )
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun PlayerProgressBar(
    progressState: androidx.compose.runtime.State<Long>,
    song: com.applemusicktv.data.model.Song,
    playFocus: FocusRequester,
    player: androidx.media3.common.Player,
    tabletStyle: Boolean = true,
) {
    val smoothProgressMs = progressState.value
    val duration = song.durationMs.takeIf { it > 0 } ?: 1L
    val progress = (smoothProgressMs.toFloat() / duration).coerceIn(0f, 1f)
    var seekBarFocused by remember { mutableStateOf(false) }
    var scrubMs by remember(song.id) { mutableLongStateOf(smoothProgressMs) }
    LaunchedEffect(smoothProgressMs, seekBarFocused) {
        if (!seekBarFocused) scrubMs = smoothProgressMs
    }
    val scrubProgress = (scrubMs.toFloat() / duration).coerceIn(0f, 1f)
    val noBorder = Border(BorderStroke(0.dp, Color.Transparent))
    var barWidthPx by remember { mutableIntStateOf(0) }
    val barHeight by animateDpAsState(
        targetValue = if (seekBarFocused) 7.dp else 4.5.dp,
        animationSpec = spring(
            dampingRatio = 0.5f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "seekBarPop",
    )
    // Estilo Apple Music Tablet usa barra translúcida branca; Clássico mantém o destaque vermelho/branco.
    val trackColor = if (tabletStyle) Color.White.copy(alpha = 0.24f) else Color(0x44FFFFFF)
    val fillColor = if (tabletStyle) Color.White.copy(alpha = 0.92f) else Color(0xFF0091FF)

    Surface(
        onClick = { if (seekBarFocused) { player.seekTo(scrubMs); runCatching { playFocus.requestFocus() } } },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(4.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.Transparent, focusedContainerColor = Color.Transparent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f),
        border = ClickableSurfaceDefaults.border(border = noBorder, focusedBorder = noBorder),
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { barWidthPx = it.width }
            .pointerInput(duration, barWidthPx) {
                detectTapGestures { pos ->
                    if (barWidthPx > 0) {
                        val frac = (pos.x / barWidthPx).coerceIn(0f, 1f)
                        val target = (frac * duration).toLong()
                        scrubMs = target
                        player.seekTo(target)
                    }
                }
            }
            .onFocusChanged { seekBarFocused = it.isFocused }
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.DirectionLeft -> { scrubMs = (scrubMs - 10_000).coerceAtLeast(0); true }
                        Key.DirectionRight -> { scrubMs = (scrubMs + 10_000).coerceAtMost(duration); true }
                        else -> false
                    }
                } else false
            },
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    .clip(RoundedCornerShape(50))
                    .background(trackColor),
            ) {
                Box(modifier = Modifier.fillMaxWidth(progress).fillMaxHeight().background(fillColor))
                if (seekBarFocused) {
                    Box(modifier = Modifier.fillMaxWidth(scrubProgress).fillMaxHeight().background(Color.White.copy(alpha = 0.35f)))
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        val displayedElapsed = if (seekBarFocused) scrubMs else smoothProgressMs
        val remainingMs = (duration - displayedElapsed).coerceAtLeast(0L)
        Text(
            formatMs(displayedElapsed),
            style = TextStyle(
                fontSize = 11.sp,
                color = if (seekBarFocused) Color.White else Color.White.copy(alpha = 0.60f),
                shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f),
            ),
        )
        Text(
            if (tabletStyle) "-${formatMs(remainingMs)}" else song.durationFormatted,
            style = TextStyle(
                fontSize = 11.sp,
                color = Color.White.copy(alpha = 0.60f),
                shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 8f),
            ),
        )
    }
}

/** Looping, muted motion album-art video layered over the static cover (Classic mode). */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun MotionCover(
    url: String,
    idle: Float = 0f,
    targetSizePx: Float = 0f,
    fixedBufferDp: Dp = 0.dp,
    onTop: Boolean = false,
    cornerRadius: Dp = 0.dp,
    playing: Boolean = true,
    maxVideoSize: Int = 720,
    maxVideoBitrate: Int = 3_500_000,
    onReady: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val radiusPx = with(density) { cornerRadius.toPx() }
    val lifecycleOwner = LocalLifecycleOwner.current
    var ready by remember(url) { mutableStateOf(false) }
    var measuredSize by remember(url) { mutableStateOf(IntSize.Zero) }
    var surfaceView by remember(url) { mutableStateOf<android.view.SurfaceView?>(null) }
    var videoAspect by remember(url) { mutableStateOf(1f) }

    val selector = remember(url) {
        androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setMaxVideoSize(maxVideoSize, maxVideoSize)
                .setMaxVideoBitrate(maxVideoBitrate)
                .setMaxVideoFrameRate(30)
                .setForceHighestSupportedBitrate(true)
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                .build()
        }
    }

    LaunchedEffect(selector, maxVideoSize, maxVideoBitrate) {
        selector.parameters = selector.buildUponParameters()
            .setMaxVideoSize(maxVideoSize, maxVideoSize)
            .setMaxVideoBitrate(maxVideoBitrate)
            .setMaxVideoFrameRate(30)
            .setForceHighestSupportedBitrate(true)
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
            .build()
    }

    val exo = remember(url) {
        androidx.media3.exoplayer.ExoPlayer.Builder(context).setTrackSelector(selector)
            .setLoadControl(
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1_500, 6_000, 500, 1_000).build(),
            )
            .build().apply {
                setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
                videoScalingMode = androidx.media3.common.C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                volume = 0f
                playWhenReady = playing
                addListener(object : androidx.media3.common.Player.Listener {
                    override fun onRenderedFirstFrame() {
                        android.util.Log.i("MOTION", "firstFrame url=${url.takeLast(24)}")
                        ready = true
                    }

                    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                        android.util.Log.i("MOTION", "videoSize=${videoSize.width}x${videoSize.height} prh=${videoSize.pixelWidthHeightRatio}")
                        if (videoSize.height > 0) videoAspect = (videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height).coerceIn(0.3f, 3f)
                    }
                })
                prepare()
            }
    }

    LaunchedEffect(exo, playing) {
        exo.playWhenReady = playing
    }

    DisposableEffect(lifecycleOwner, exo) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> { ready = false; exo.pause() }
                Lifecycle.Event.ON_RESUME -> { ready = false; exo.playWhenReady = playing }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            exo.release()
        }
    }

    LaunchedEffect(url) {
        var tries = 0
        while (!ready && tries < 3) {
            kotlinx.coroutines.delay(2500)
            if (!ready && exo.playbackState == androidx.media3.common.Player.STATE_IDLE) {
                tries++
                runCatching {
                    exo.setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                    exo.prepare()
                    exo.playWhenReady = true
                }
            }
        }
    }

    val readyFade by animateFloatAsState(
        if (ready) 1f else 0f,
        tween(550, easing = FastOutSlowInEasing),
        label = "motionFade",
    )
    LaunchedEffect(ready) { if (ready) onReady() }
    val breatheScale = (1f + 0.01f * idle)
    val bufPx = with(LocalDensity.current) { fixedBufferDp.roundToPx() }
    val lagState = remember(url) {
        object {
            var prev = -1f
            var tMs = 0L
            var curScale = 1f
            var logCount = 0
        }
    }

    LaunchedEffect(measuredSize, surfaceView, ready, targetSizePx) {
        val v = surfaceView ?: return@LaunchedEffect
        if (measuredSize.width <= 0 || measuredSize.height <= 0) return@LaunchedEffect
        v.pivotX = (if (v.width > 0) v.width else measuredSize.width) / 2f
        v.pivotY = (if (v.height > 0) v.height else measuredSize.height) / 2f
        val vw = if (v.width > 0) v.width else measuredSize.width
        if (vw > 0) {
            val fit = if (targetSizePx > 0f) (targetSizePx / vw) * breatheScale else breatheScale
            v.scaleX = fit; v.scaleY = fit
            lagState.curScale = fit
            if (lagState.logCount < 6) {
                lagState.logCount++
                android.util.Log.i("MOTIONFIT", "vw=$vw meas=${measuredSize.width} target=$targetSizePx fit=$fit idle=$idle")
            }
        }
        v.translationX = 0f; v.translationY = 0f
        v.invalidateOutline()
    }
    val effAlpha = readyFade.coerceIn(0f, 1f)

    Box(
        modifier = modifier.onSizeChanged { if (it != measuredSize) measuredSize = it },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.view.SurfaceView(ctx).apply {
                    surfaceView = this
                    if (onTop) setZOrderOnTop(true) else setZOrderMediaOverlay(true)
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: android.view.View, o: android.graphics.Outline) {
                            val s = lagState.curScale.coerceAtLeast(0.5f)
                            val ix = if (targetSizePx > 0f)
                                (v.width / 2f - (targetSizePx / 2f) / s).toInt().coerceIn(0, v.width / 2)
                            else (v.width * (s - 1f).coerceAtLeast(0f) / (2f * s)).toInt()
                            val iy = if (targetSizePx > 0f)
                                (v.height / 2f - (targetSizePx / 2f) / s).toInt().coerceIn(0, v.height / 2)
                            else (v.height * (s - 1f).coerceAtLeast(0f) / (2f * s)).toInt()
                            o.setRoundRect(ix, iy, v.width - ix, v.height - 1 - iy, radiusPx / s)
                        }
                    }
                    clipToOutline = true
                    scaleX = 1f; scaleY = 1f
                    if (bufPx > 0) runCatching { holder.setFixedSize(bufPx, bufPx) }
                    else if (targetSizePx == 0f) runCatching { holder.setSizeFromLayout() }
                    exo.setVideoSurfaceView(this)
                    alpha = effAlpha
                    holder.addCallback(object : android.view.SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: android.view.SurfaceHolder) {}
                        override fun surfaceChanged(holder: android.view.SurfaceHolder, format: Int, width: Int, height: Int) {
                            if (lagState.logCount < 4) {
                                lagState.logCount++
                                android.util.Log.i("MOTION", "surfaceChanged frame=${width}x${height} view=${this@apply.width}x${this@apply.height}")
                            }
                        }
                        override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {}
                    })
                }
            },
            update = { view ->
                if (onTop) view.setZOrderOnTop(true) else view.setZOrderMediaOverlay(true)
                if (view.width > 0 && view.height > 0) {
                    view.pivotX = view.width / 2f
                    view.pivotY = view.height / 2f
                }
                val fitScale = if (targetSizePx > 0f && view.width > 16)
                    (targetSizePx / view.width.toFloat()) * breatheScale else breatheScale
                view.scaleX = fitScale; view.scaleY = fitScale
                lagState.curScale = fitScale
                view.translationY = 0f
                view.alpha = effAlpha
            },
            modifier = if (videoAspect < 0.98f) Modifier.fillMaxHeight().aspectRatio(videoAspect) else Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun rememberCoverBitmap(url: String?, size: Int = 512): Bitmap? {
    val ctx = LocalContext.current
    var bmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(url, size) {
        if (url == null) { bmp = null; return@LaunchedEffect }
        val req = ImageRequest.Builder(ctx).data(url).allowHardware(false).size(size).build()
        (Coil.imageLoader(ctx).execute(req) as? SuccessResult)?.drawable?.toBitmap()?.let { bmp = it }
    }
    return bmp
}

@Composable
private fun rememberBlurredCover(url: String?): androidx.compose.ui.graphics.ImageBitmap? {
    val base = rememberCoverBitmap(url, size = 128)
    return remember(base) {
        base?.let { src ->
            runCatching {
                val w = src.width; val h = src.height
                val ints = IntArray(w * h); src.getPixels(ints, 0, w, 0, 0, w, h)
                val floats = FloatArray(w * h * 4)
                for (i in ints.indices) {
                    val p = ints[i]
                    floats[i * 4] = ((p shr 16) and 0xFF) / 255f
                    floats[i * 4 + 1] = ((p shr 8) and 0xFF) / 255f
                    floats[i * 4 + 2] = (p and 0xFF) / 255f
                    floats[i * 4 + 3] = ((p ushr 24) and 0xFF) / 255f
                }
                val n = com.applemusicktv.lyrics.spicy.canvas.kawarp.KawarpBlurCore.BLUR_SIZE
                val out = com.applemusicktv.lyrics.spicy.canvas.kawarp.KawarpBlurCore.process(
                    floats, w, h, blurPasses = 8, tintColor = floatArrayOf(0f, 0f, 0f), tintIntensity = 0f,
                )
                val outInts = IntArray(n * n)
                for (i in 0 until n * n) {
                    val r = (out[i * 4].coerceIn(0f, 1f) * 255f).toInt()
                    val g = (out[i * 4 + 1].coerceIn(0f, 1f) * 255f).toInt()
                    val b = (out[i * 4 + 2].coerceIn(0f, 1f) * 255f).toInt()
                    outInts[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
                    .apply { setPixels(outInts, 0, n, 0, 0, n, n) }.asImageBitmap()
            }.getOrNull() ?: src.asImageBitmap()
        }
    }
}

@Composable
private fun CheapLavaLampBackground(coverUrl: String?, playing: Boolean, reduceMotion: Boolean) {
    val img = rememberBlurredCover(coverUrl)
    var stablePlaying by remember { mutableStateOf(playing) }
    LaunchedEffect(playing) {
        if (playing) stablePlaying = true
        else { kotlinx.coroutines.delay(1500); if (!playing) stablePlaying = false }
    }
    val move = stablePlaying && !reduceMotion
    val infinite = rememberInfiniteTransition(label = "lava")
    val zoomT = infinite.animateFloat(
        1.18f, 1.42f,
        infiniteRepeatable(tween(19_000, easing = LinearEasing), AnimRepeatMode.Reverse), label = "z",
    )
    val dxT = infinite.animateFloat(
        -0.06f, 0.06f,
        infiniteRepeatable(tween(23_000, easing = LinearEasing), AnimRepeatMode.Reverse), label = "lx",
    )
    val dyT = infinite.animateFloat(
        0.06f, -0.06f,
        infiniteRepeatable(tween(31_000, easing = LinearEasing), AnimRepeatMode.Reverse), label = "ly",
    )
    var frozen by remember { mutableStateOf(Triple(1.3f, 0f, 0f)) }
    LaunchedEffect(move) {
        if (!move) frozen = Triple(zoomT.value, dxT.value, dyT.value)
    }
    val zoom = if (move) zoomT.value else frozen.first
    val dx = if (move) dxT.value else frozen.second
    val dy = if (move) dyT.value else frozen.third
    var shown by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var prev by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    val coverFade = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(img) {
        if (img != null && img !== shown) {
            if (shown != null) {
                prev = shown
                coverFade.snapTo(0f)
                shown = img
                coverFade.animateTo(1f, tween(600))
                prev = null
            } else shown = img
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        fun Modifier.lavaLayer(alpha: Float) = this.graphicsLayer {
            scaleX = zoom; scaleY = zoom
            translationX = size.width * dx; translationY = size.height * dy
            this.alpha = alpha
        }
        prev?.let { old ->
            androidx.compose.foundation.Image(
                bitmap = old,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                    androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(1.45f) },
                ),
                modifier = Modifier.fillMaxSize().lavaLayer(1f),
            )
        }
        shown?.let { cur ->
            androidx.compose.foundation.Image(
                bitmap = cur,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = androidx.compose.ui.graphics.ColorFilter.colorMatrix(
                    androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(1.45f) },
                ),
                modifier = Modifier.fillMaxSize().lavaLayer(coverFade.value),
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.radialGradient(listOf(Color(0x1A000000), Color(0x80000000))),
            ),
        )
        Box(Modifier.fillMaxSize().background(Color(0x38000000)))
    }
}

private fun Color.hsvHue(): Float {
    val r = red; val g = green; val b = blue
    val max = maxOf(r, g, b); val min = minOf(r, g, b)
    val delta = max - min
    if (delta < 0.001f) return 0f
    val h = when (max) {
        r -> 60f * (((g - b) / delta).mod(6f))
        g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    return if (h < 0f) h + 360f else h
}

private fun hueDist(a: Float, b: Float): Float {
    val d = kotlin.math.abs(a - b); return minOf(d, 360f - d)
}

private fun varyShade(c: Color, step: Int): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(
        android.graphics.Color.rgb((c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt()),
        hsv,
    )
    val dir = if (step % 2 == 0) 1f else -1f
    val mag = 0.18f + 0.12f * (step / 2)
    hsv[2] = (hsv[2] + dir * mag).coerceIn(0.30f, 0.98f)
    hsv[1] = (hsv[1] * (1f - dir * 0.12f)).coerceIn(0.35f, 1f)
    return Color(android.graphics.Color.HSVToColor(hsv))
}

private fun spreadByHue(colors: List<Color>, n: Int, minAngle: Float = 20f): List<Color> {
    val result = mutableListOf<Color>()
    val chosen = mutableListOf<Pair<Float, Float>>()
    for (c in colors) {
        val h = c.hsvHue()
        val v = maxOf(c.red, c.green, c.blue)
        if (chosen.all { (ch, cv) -> hueDist(h, ch) >= minAngle || kotlin.math.abs(v - cv) >= 0.16f }) {
            result.add(c); chosen.add(h to v)
            if (result.size == n) break
        }
    }
    if (result.size < n) {
        val src = result.toList().ifEmpty { colors.take(1) }.ifEmpty { listOf(Color(0xFF888888)) }
        var k = 0
        while (result.size < n) {
            result.add(varyShade(src[k % src.size], k / src.size)); k++
        }
    }
    return result
}

private fun spreadByValue(colors: List<Color>, n: Int, minGap: Float = 0.13f): List<Color> {
    val result = mutableListOf<Color>()
    val chosen = mutableListOf<Float>()
    for (c in colors) {
        val v = maxOf(c.red, c.green, c.blue)
        if (chosen.all { kotlin.math.abs(v - it) >= minGap }) {
            result.add(c); chosen.add(v)
            if (result.size == n) break
        }
    }
    if (result.size < n) {
        for (c in colors) {
            if (c !in result) { result.add(c); if (result.size == n) break }
        }
    }
    return result
}

@Composable
private fun GuestCornerQr(url: String, accent: Color, modifier: Modifier = Modifier) {
    val matrix = remember(url) { runCatching { QrCode.encode(url) }.getOrNull() } ?: return
    val module = lerp(accent, Color.Black, 0.80f)
    val tile = lerp(accent, Color.White, 0.66f)
    val panel = lerp(accent, Color.Black, 0.58f).copy(alpha = 0.92f)
    val appear = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(420)) }
    Box(
        modifier
            .graphicsLayer { alpha = appear.value; val s = 0.92f + 0.08f * appear.value; scaleX = s; scaleY = s }
            .clip(RoundedCornerShape(18.dp))
            .background(panel)
            .border(1.dp, accent.copy(alpha = 0.40f), RoundedCornerShape(18.dp))
            .padding(8.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).background(tile).padding(7.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val n = matrix.size
                    val cell = size.minDimension / n
                    fun inFinder(r: Int, c: Int): Boolean =
                        (r < 7 && c < 7) || (r < 7 && c >= n - 7) || (r >= n - 7 && c < 7)
                    for (r in 0 until n) for (c in 0 until n) {
                        if (!matrix[r][c] || inFinder(r, c)) continue
                        drawRect(
                            color = module,
                            topLeft = Offset(c * cell, r * cell),
                            size = Size(cell + 0.6f, cell + 0.6f),
                        )
                    }
                    val eyes = listOf(0 to 0, 0 to (n - 7), (n - 7) to 0)
                    for ((er, ec) in eyes) {
                        val o = Offset(ec * cell, er * cell)
                        drawRoundRect(
                            color = module, topLeft = o, size = Size(7 * cell, 7 * cell),
                            cornerRadius = CornerRadius(cell * 1.6f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = cell),
                        )
                        drawRoundRect(
                            color = module, topLeft = Offset(o.x + 2 * cell, o.y + 2 * cell),
                            size = Size(3 * cell, 3 * cell),
                            cornerRadius = CornerRadius(cell * 0.8f),
                        )
                    }
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_scan_to_add),
                fontSize = 8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                color = lerp(accent, Color.White, 0.75f),
            )
        }
    }
}

private val paletteCache = java.util.concurrent.ConcurrentHashMap<String, List<Color>>()

private fun parseHexToHsv(hex: String?): FloatArray? {
    val h = hex?.trim()?.removePrefix("#")?.takeIf { it.length == 6 } ?: return null
    return runCatching {
        val rgb = android.graphics.Color.parseColor("#$h")
        FloatArray(3).also { android.graphics.Color.colorToHSV(rgb, it) }
    }.getOrNull()
}

private const val SAT_BOOST = 1.55f
private const val SAT_FLOOR = 0.55f
private const val VALUE_CEILING = 0.84f

@Composable
internal fun rememberArtworkPalette(artworkUrl: String?, seed: String = "", appleBgColor: String? = null): List<Color> {
    val context = LocalContext.current
    val fallback = listOf(Color(0xFF0A0A0A), Color(0xFF0D0D0D), Color(0xFF0A0A0A), Color(0xFF111111), Color(0xFF080808), Color(0xFF0D0D0D))
    val seeded = remember(seed, appleBgColor) {
        val appleHsv = parseHexToHsv(appleBgColor)
        if (appleHsv != null) {
            val baseHue = appleHsv[0]
            val hsv = FloatArray(3)
            List(6) { i ->
                hsv[0] = (baseHue + (i - 2) * 14f + 360f) % 360f
                hsv[1] = (appleHsv[1] * SAT_BOOST).coerceIn(SAT_FLOOR, 1f)
                hsv[2] = (appleHsv[2].coerceAtMost(VALUE_CEILING) - 0.04f + (i % 3) * 0.05f).coerceIn(0.18f, VALUE_CEILING)
                Color(android.graphics.Color.HSVToColor(hsv))
            }
        } else if (seed.isEmpty()) fallback else {
            val h = (seed.hashCode() and 0x7FFFFFFF)
            val baseHue = (h % 360).toFloat()
            val hsv = FloatArray(3)
            List(6) { i ->
                hsv[0] = (baseHue + i * 47f) % 360f
                hsv[1] = 0.55f
                hsv[2] = 0.34f + (i % 3) * 0.06f
                Color(android.graphics.Color.HSVToColor(hsv))
            }
        }
    }
    var colors by remember(artworkUrl) { mutableStateOf(artworkUrl?.let { paletteCache[it] } ?: seeded) }
    LaunchedEffect(artworkUrl) {
        if (artworkUrl == null) { colors = seeded; return@LaunchedEffect }
        paletteCache[artworkUrl]?.let { colors = it; return@LaunchedEffect }
        try {
            val loader = context.applicationContext.let { Coil.imageLoader(it) }
            fun paletteRequest() = ImageRequest.Builder(context).data(artworkUrl).size(256)
                .allowHardware(false).bitmapConfig(Bitmap.Config.RGB_565).build()
            var bitmap = (loader.execute(paletteRequest()).drawable as? BitmapDrawable)?.bitmap
            if (bitmap == null) {
                kotlinx.coroutines.delay(250)
                bitmap = (loader.execute(paletteRequest()).drawable as? BitmapDrawable)?.bitmap
            }
            if (bitmap == null) { colors = seeded; return@LaunchedEffect }
            val p = Palette.from(bitmap).maximumColorCount(32).generate()
            val hsvTmp = FloatArray(3)
            val named = listOfNotNull(
                p.vibrantSwatch, p.lightVibrantSwatch, p.darkVibrantSwatch,
                p.mutedSwatch, p.lightMutedSwatch, p.darkMutedSwatch, p.dominantSwatch,
            )
            val maxPop = (p.swatches.maxOfOrNull { it.population } ?: 1).coerceAtLeast(1)
            val swatches = (named + p.swatches).distinctBy { it.rgb }
                .sortedByDescending { sw ->
                    android.graphics.Color.colorToHSV(sw.rgb, hsvTmp)
                    hsvTmp[1] * 0.62f + (sw.population.toFloat() / maxPop) * 0.38f
                }
            val hsv = FloatArray(3)
            val maxSat = swatches.maxOfOrNull { android.graphics.Color.colorToHSV(it.rgb, hsv); hsv[1] } ?: 0f
            val monochrome = maxSat < 0.18f
            val picked = swatches.map { swatch ->
                android.graphics.Color.colorToHSV(swatch.rgb, hsv)
                if (monochrome) {
                    hsv[1] = 0f
                    hsv[2] = (0.30f + hsv[2] * 0.42f).coerceIn(0.30f, 0.68f)
                } else {
                    hsv[1] = (hsv[1] * SAT_BOOST).coerceIn(SAT_FLOOR, 1f)
                    hsv[2] = hsv[2].coerceAtMost(VALUE_CEILING)
                }
                Color(android.graphics.Color.HSVToColor(hsv))
            }.distinct()
            val dom = Color(p.getDominantColor(0xFF050505.toInt()))
            val domLum = 0.2126f * dom.red + 0.7152f * dom.green + 0.0722f * dom.blue

            colors = when {
                domLum < 0.06f && !monochrome -> fallback
                picked.size >= 2 -> if (monochrome) spreadByValue(picked, 6) else spreadByHue(picked, 6)
                else -> {
                    val dark = Color(dom.red * 0.4f, dom.green * 0.4f, dom.blue * 0.4f)
                    val light = Color((dom.red + 0.3f).coerceAtMost(1f), (dom.green + 0.3f).coerceAtMost(1f), (dom.blue + 0.3f).coerceAtMost(1f))
                    listOf(dom, light, dark, dom, light, dark)
                }
            }
            paletteCache[artworkUrl] = colors
        } catch (_: Exception) {}
    }
    return colors
}

@Composable
private fun DynamicBackground(
    artworkUrlTemplate: String?,
    songKey: String,
    appleBgColor: String? = null,
    beatAnalyzer: com.applemusicktv.media.BeatAnalyzer,
    beatMultiplier: Float = 1f,
    mode: NowPlayingBackground = NowPlayingBackground.DYNAMIC,
    playing: Boolean = true,
    orbSpeed: Float = 1f,
    reduceMotion: Boolean = false,
    lowPower: Boolean = false,
) {
    if (mode == NowPlayingBackground.BLACK) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    if (mode == NowPlayingBackground.LAVALAMP) {
        val coverUrl = artworkUrlTemplate?.replace("{w}", "512")?.replace("{h}", "512")?.replace("{f}", "jpg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !lowPower) {
            val cover = rememberCoverBitmap(coverUrl)
            val energyState = beatAnalyzer.energy.collectAsState()
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                com.applemusicktv.lyrics.spicy.canvas.kawarp.KawarpBackground(
                    coverArtBitmap = cover,
                    isPlaying = playing,
                    animate = playing && !reduceMotion,
                    speed = { 1f + energyState.value.coerceIn(0f, 1f) * (beatMultiplier - 1f).coerceAtLeast(0f) },
                )
            }
        } else {
            CheapLavaLampBackground(coverUrl, playing = playing, reduceMotion = reduceMotion || lowPower)
        }
        return
    }
    val projector = mode == NowPlayingBackground.PROJECTOR
    val amp = beatMultiplier
    val rawEnergy by beatAnalyzer.energy.collectAsState()
    val energyState = animateFloatAsState(
        rawEnergy.coerceIn(0f, 1f),
        spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow),
        label = "beat",
    )

    val rawBands by beatAnalyzer.bands.collectAsState()
    val bandSpring = spring<Float>(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow)
    val band0State = animateFloatAsState(rawBands.getOrElse(0) { 0f }.coerceIn(0f, 1f), bandSpring, label = "bass")
    val band1State = animateFloatAsState(rawBands.getOrElse(1) { 0f }.coerceIn(0f, 1f), bandSpring, label = "vocal")
    val band2State = animateFloatAsState(rawBands.getOrElse(2) { 0f }.coerceIn(0f, 1f), bandSpring, label = "treble")

    val paletteUrl = artworkUrlTemplate?.replace("{w}", "300")?.replace("{h}", "300")?.replace("{f}", "jpg")
    val palette = rememberArtworkPalette(paletteUrl, seed = songKey, appleBgColor = appleBgColor)
    val animatedStates = palette.mapIndexed { i, c ->
        animateColorAsState(c, tween(1500), label = "blob$i")
    }

    val sp = orbSpeed.coerceIn(0.4f, 2.0f)
    val infinite = rememberInfiniteTransition(label = "pool")
    val t1s = infinite.animateFloat(0f, 1f, infiniteRepeatable(tween((20_000 / sp).toInt(), easing = LinearEasing), AnimRepeatMode.Reverse), label = "t1")
    val t2s = infinite.animateFloat(0f, 1f, infiniteRepeatable(tween((27_000 / sp).toInt(), easing = LinearEasing), AnimRepeatMode.Reverse), label = "t2")
    val t3s = infinite.animateFloat(0f, 1f, infiniteRepeatable(tween((34_000 / sp).toInt(), easing = LinearEasing), AnimRepeatMode.Reverse), label = "t3")
    val t4s = infinite.animateFloat(0f, 1f, infiniteRepeatable(tween((15_000 / sp).toInt(), easing = LinearEasing), AnimRepeatMode.Reverse), label = "t4")

    var stablePlaying by remember { mutableStateOf(playing) }
    LaunchedEffect(playing) {
        if (playing) stablePlaying = true
        else { kotlinx.coroutines.delay(1500); if (!playing) stablePlaying = false }
    }
    val moving = stablePlaying && !reduceMotion
    val frozen = remember { floatArrayOf(0f, 0f, 0f, 0f) }
    LaunchedEffect(moving) {
        if (!moving) { frozen[0] = t1s.value; frozen[1] = t2s.value; frozen[2] = t3s.value; frozen[3] = t4s.value }
    }

    Box(Modifier.fillMaxSize().background(if (projector) Color.Black else Color(0xFF050505))) {
        Box(
            Modifier.fillMaxSize().drawBehind {
                val w = size.width; val h = size.height
                val t1 = if (moving) t1s.value else frozen[0]
                val t2 = if (moving) t2s.value else frozen[1]
                val t3 = if (moving) t3s.value else frozen[2]
                val t4 = if (moving) t4s.value else frozen[3]
                val n = animatedStates.size
                val motionAmp = if (reduceMotion) 0f else 1f

                if (projector) {
                    val orbColors = List(3) { i ->
                        lerp(animatedStates[i % n].value, animatedStates[(i + 1) % n].value, 0.05f + 0.10f * floatArrayOf(t1, t2, t3)[i])
                    }
                    val orbLevels = floatArrayOf(band0State.value * motionAmp, band1State.value * motionAmp, band2State.value * motionAmp)
                    val anchorX = floatArrayOf(0.52f, 0.62f, 0.72f)
                    val anchorY = floatArrayOf(0.44f, 0.56f, 0.46f)
                    val phase = floatArrayOf(0f, 2.1f, 4.2f)
                    val drift = floatArrayOf(t1, t2, t3)
                    val twoPi = (2.0 * Math.PI).toFloat()
                    val bandBaseR = floatArrayOf(minOf(w, h) * 0.26f, minOf(w, h) * 0.21f, minOf(w, h) * 0.16f)
                    val sizeRide = floatArrayOf(0.75f, 0.85f, 1.05f)
                    for (i in 0 until 3) {
                        val lvl = orbLevels[i]
                        val cx = anchorX[i] * w + cos(drift[i] * twoPi + phase[i]) * 0.08f * w
                        val cy = anchorY[i] * h + sin(drift[i] * twoPi + phase[i]) * 0.045f * h
                        val c = Offset(cx, cy)
                        val col = orbColors[i]
                        val r = bandBaseR[i] * (1f + (lvl * sizeRide[i] * amp).coerceAtMost(2.2f))
                        val haloA = (0.24f + lvl * 0.42f * amp).coerceAtMost(0.9f)
                        drawCircle(
                            brush = Brush.radialGradient(listOf(col.copy(alpha = haloA), col.copy(alpha = 0f)), center = c, radius = r),
                            radius = r, center = c, blendMode = BlendMode.Screen,
                        )
                        if (!lowPower) {
                            val cr = r * 0.34f
                            val core = lerp(col, Color.White, 0.6f)
                            drawCircle(
                                brush = Brush.radialGradient(
                                    listOf(core.copy(alpha = (0.12f + lvl * 0.62f * amp).coerceAtMost(0.92f)), core.copy(alpha = 0f)),
                                    center = c, radius = cr,
                                ),
                                radius = cr, center = c, blendMode = BlendMode.Screen,
                            )
                        }
                    }
                    val ev = h * 0.10f; val eh = w * 0.10f
                    drawRect(Brush.verticalGradient(listOf(Color.Black, Color(0x00000000)), startY = 0f, endY = ev))
                    drawRect(Brush.verticalGradient(listOf(Color(0x00000000), Color.Black), startY = h - ev, endY = h))
                    drawRect(Brush.horizontalGradient(listOf(Color.Black, Color(0x00000000)), startX = 0f, endX = eh))
                    drawRect(Brush.horizontalGradient(listOf(Color(0x00000000), Color.Black), startX = w - eh, endX = w))
                    drawRect(Brush.horizontalGradient(listOf(Color(0x00000000), Color(0x9E000000)), startX = w * 0.30f, endX = w))
                    return@drawBehind
                }

                val energy = energyState.value * motionAmp
                val blobCount = if (lowPower) 2 else 3
                val colors4 = List(4) { i -> animatedStates[i % n].value }
                val eAmp = (energy * amp).coerceIn(0f, 2.2f)
                val bandRide = floatArrayOf(
                    band0State.value,
                    band2State.value,
                    band1State.value,
                    band0State.value,
                )
                val beatScale = 1f + eAmp * 0.25f
                val beatAlpha = (0.70f + eAmp * 0.20f).coerceAtMost(0.97f)
                val r = maxOf(w, h) * 0.42f * beatScale
                val nudge = eAmp * maxOf(w, h) * 0.02f
                val nudgeOffsets = listOf(
                    Offset(nudge, nudge * 0.5f),
                    Offset(-nudge, -nudge * 0.7f),
                    Offset(nudge * 0.6f, -nudge),
                    Offset(-nudge * 0.4f, nudge * 0.8f),
                )
                val centers = listOf(
                    Offset(lerp(0.02f, 0.28f, t1) * w, lerp(0.05f, 0.32f, t2) * h),
                    Offset(lerp(0.72f, 0.98f, t2) * w, lerp(0.05f, 0.35f, t3) * h),
                    Offset(lerp(0.05f, 0.30f, t3) * w, lerp(0.68f, 0.95f, t1) * h),
                    Offset(lerp(0.70f, 0.98f, t1) * w, lerp(0.65f, 0.95f, t3) * h),
                ).mapIndexed { i, c -> c + nudgeOffsets[i] }
                colors4.take(blobCount).forEachIndexed { i, color ->
                    val ride = (bandRide[i] * amp).coerceIn(0f, 1.6f)
                    val rr = r * (1f + ride * 0.30f)
                    val aa = (beatAlpha + ride * 0.18f).coerceAtMost(0.98f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(color.copy(alpha = aa), color.copy(alpha = 0f)),
                            center = centers[i], radius = rr,
                        ),
                        radius = rr, center = centers[i],
                        blendMode = BlendMode.Screen,
                    )
                }
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x77000000), Color(0x00000000)),
                        center = Offset(w * 0.5f, h * 0.5f), radius = maxOf(w, h) * 0.55f,
                    ),
                    radius = maxOf(w, h) * 0.55f, center = Offset(w * 0.5f, h * 0.5f),
                )
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color(0x00000000), Color(0x7A000000)),
                        startX = w * 0.35f, endX = w,
                    ),
                )
                drawRect(Color(0x3A000000))
            },
        )
    }
}

private const val CHROME_HIDE_MS = 7000L

private fun isNavKey(key: Key): Boolean =
    key == Key.DirectionUp || key == Key.DirectionDown ||
        key == Key.DirectionLeft || key == Key.DirectionRight ||
        key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

private const val LYRIC_LEAD_LINES = 2
private const val LYRIC_BOTTOM_MARGIN_PX = 40
private const val GAP_THRESHOLD_MS = 4000L
private const val LINE_END_GRACE_MS = 250L
private const val GAP_FADEOUT_MS = 500L

@OptIn(ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun LyricsPanel(
    lyrics: List<LyricLine>,
    progressState: androidx.compose.runtime.State<Long>,
    offsetMs: Long,
    onSeek: (Long) -> Unit,
    playFocus: FocusRequester? = null,
    fontScale: Float = 1f,
    autoReturnMs: Long = 7000L,
    translations: List<String> = emptyList(),
    richMotion: Boolean = true,
    credits: List<String> = emptyList(),
) {
    val listState = rememberLazyListState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activeLineFocus = remember { FocusRequester() }

    val progressMs by remember(offsetMs) {
        derivedStateOf { ((progressState.value + offsetMs) / 200L) * 200L }
    }
    val liveProgress = { progressState.value + offsetMs }

    val passedIndex = lyrics.indexOfLast { it.startMs <= progressMs }
    val activeIndex = if (passedIndex >= 0) {
        val ln = lyrics[passedIndex]
        val activeUntil = maxOf(ln.endMs, ln.background?.endMs ?: Long.MIN_VALUE) + LINE_END_GRACE_MS
        if (progressMs <= activeUntil) passedIndex else -1
    } else -1

    val scrollAnchor = passedIndex.coerceAtLeast(0)
    val firstLoad = remember { mutableStateOf(true) }

    var userScrolled by remember { mutableStateOf(false) }
    var listFocused by remember { mutableStateOf(false) }
    var focusedLineIndex by remember { mutableStateOf(-1) }

    LaunchedEffect(userScrolled, listFocused) {
        if (playFocus == null || (!userScrolled && !listFocused)) return@LaunchedEffect
        kotlinx.coroutines.delay(autoReturnMs)
        if (!listState.isScrollInProgress) {
            runCatching { playFocus.requestFocus() }
            userScrolled = false
        }
    }
    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) userScrolled = true
                return Offset.Zero
            }
        }
    }

    LaunchedEffect(scrollAnchor, lyrics.size) {
        if (lyrics.isEmpty()) return@LaunchedEffect
        val target = (scrollAnchor - LYRIC_LEAD_LINES).coerceAtLeast(0)
        if (firstLoad.value) {
            listState.scrollToItem(target)
            withFrameNanos { }
            val info = listState.layoutInfo
            val activeItem = info.visibleItemsInfo.firstOrNull { it.index == scrollAnchor }
            if (activeItem != null) {
                val viewportH = info.viewportEndOffset - info.viewportStartOffset
                val delta = (activeItem.offset + activeItem.size / 2) - viewportH * 0.30f
                if (kotlin.math.abs(delta) > 8f) listState.scrollBy(delta)
            }
            firstLoad.value = false
            return@LaunchedEffect
        }
        if (userScrolled) {
            val backInView = listState.layoutInfo.visibleItemsInfo.any { it.index == scrollAnchor }
            if (!backInView || listState.isScrollInProgress) return@LaunchedEffect
            userScrolled = false
            listState.animateScrollToItem(target)
            return@LaunchedEffect
        }

        val info = listState.layoutInfo
        val activeItem = info.visibleItemsInfo.firstOrNull { it.index == scrollAnchor }
        if (activeItem == null) {
            listState.animateScrollToItem(target)
        } else {
            val viewportH = info.viewportEndOffset - info.viewportStartOffset
            val itemCentre = activeItem.offset + activeItem.size / 2
            val delta = (itemCentre - viewportH * 0.30f)
            if (kotlin.math.abs(delta) > 8f) listState.animateScrollBy(delta)
        }
    }

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!firstLoad.value && lyrics.isNotEmpty()) {
                val target = (passedIndex - 3).coerceAtLeast(0)
                userScrolled = false
                listState.scrollToItem(target)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .padding(end = 16.dp)
                .nestedScroll(nestedScrollConnection)
                .onFocusChanged { listFocused = it.hasFocus }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val h = size.height
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            (48f / h) to Color.Black,
                            ((h - 150f) / h).coerceIn(0f, 1f) to Color.Black,
                            1f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
                .then(
                    if (playFocus != null) Modifier.focusProperties {
                        right = playFocus
                        left = playFocus
                        enter = {
                            val activeVisible = activeIndex >= 0 &&
                                listState.layoutInfo.visibleItemsInfo.any { it.index == activeIndex }
                            if (activeVisible) activeLineFocus else FocusRequester.Default
                        }
                    } else Modifier,
                )
                .onPreviewKeyEvent { ev: androidx.compose.ui.input.key.KeyEvent ->
                    ev.key == Key.DirectionUp && ev.type == KeyEventType.KeyDown &&
                        focusedLineIndex <= 0 &&
                        listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                },
            contentPadding = PaddingValues(top = 32.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(lyrics.size, key = { "$it:${lyrics[it].startMs}" }) { idx ->
                val line = lyrics[idx]
                val unsynced = line.startMs < 0
                val overlapActive = !unsynced && line.words.isNotEmpty() &&
                    progressMs >= line.startMs && progressMs <= line.endMs &&
                    (idx + 1 >= lyrics.size || line.endMs > lyrics[idx + 1].startMs)
                val isActive = (!unsynced && idx == activeIndex) || overlapActive
                val isPast = !unsynced && (idx < passedIndex || (idx == passedIndex && activeIndex == -1))
                val staticLineProgress = if (isPast) line.endMs else line.startMs - 1L
                val progressProvider: () -> Long = if (isActive) liveProgress else ({ staticLineProgress })

                val prevEnd = if (idx > 0) lyrics[idx - 1].endMs else 0L
                val gapMs = line.startMs - prevEnd
                val inGap = progressMs in prevEnd until line.startMs

                if (gapMs >= GAP_THRESHOLD_MS && inGap && idx == passedIndex + 1) {
                    val dotsAlpha = if (line.startMs - progressMs < GAP_FADEOUT_MS)
                        ((line.startMs - progressMs).toFloat() / GAP_FADEOUT_MS).coerceIn(0f, 1f)
                    else 1f
                    MusicalDots(
                        fraction = ((progressMs - prevEnd).toFloat() / gapMs).coerceIn(0f, 1f),
                        outerAlpha = dotsAlpha,
                        modifier = Modifier.padding(start = 12.dp, bottom = 10.dp),
                    )
                }

                if (unsynced) {
                    Text(
                        line.text,
                        style = TextStyle(fontSize = (22f * fontScale).sp, lineHeight = (28f * fontScale).sp, fontWeight = FontWeight.Medium, color = Color(0x66FFFFFF)),
                        modifier = Modifier.fillMaxWidth().padding(end = 16.dp),
                    )
                } else {
                    LyricLineRow(
                        line = line,
                        isActive = isActive,
                        isPast = isPast,
                        progress = progressProvider,
                        fontScale = fontScale,
                        richMotion = richMotion,
                        focusRequester = if (isActive) activeLineFocus else null,
                        onSeek = { onSeek(line.startMs) },
                        onFocused = { focusedLineIndex = idx },
                    )
                }
                translations.getOrNull(idx)?.takeIf { it.isNotBlank() && !it.equals(line.text, ignoreCase = true) }?.let { tr ->
                    val trAlpha by animateFloatAsState(if (isActive) 0.82f else if (isPast) 0.16f else 0.24f, label = "trA")
                    Text(
                        tr,
                        style = TextStyle(
                            fontSize = ((if (isActive) 16.5f else 14f) * fontScale).sp,
                            lineHeight = ((if (isActive) 21f else 18f) * fontScale).sp,
                            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                            color = Color.White.copy(alpha = trAlpha),
                        ),
                        modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 16.dp, top = 5.dp, bottom = 6.dp),
                    )
                }
            }
            if (credits.isNotEmpty()) {
                item(key = "lyrics_credits") {
                    Column(modifier = Modifier.fillMaxWidth().padding(top = 28.dp, end = 16.dp)) {
                        Text(
                            androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.lyrics_written_by),
                            style = TextStyle(fontSize = (13f * fontScale).sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.5.sp, color = Color(0x66FFFFFF)),
                        )
                        Text(
                            credits.joinToString(", "),
                            style = TextStyle(fontSize = (15f * fontScale).sp, lineHeight = (21f * fontScale).sp, fontWeight = FontWeight.Medium, color = Color(0x99FFFFFF)),
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicalDots(fraction: Float, outerAlpha: Float = 1f, modifier: Modifier = Modifier) {
    val dotStarts = floatArrayOf(0f, 0.24f, 0.48f)
    val dotDur = 0.28f
    val shrinkStart = 0.82f

    Row(
        modifier = modifier.graphicsLayer { alpha = outerAlpha },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until 3) {
            val growFrac = ((fraction - dotStarts[i]) / dotDur).coerceIn(0f, 1f)
            val shrinkFrac = if (fraction >= shrinkStart)
                ((fraction - shrinkStart) / (1f - shrinkStart)).coerceIn(0f, 1f) else 0f
            val lit = if (fraction >= shrinkStart) 1f - shrinkFrac else growFrac
            val dotColor = lerp(Color(0xFF444444), Color.White, lit)
            Box(
                Modifier
                    .size(10.dp)
                    .graphicsLayer { val s = 0.55f + 0.65f * lit; scaleX = s; scaleY = s }
                    .clip(RoundedCornerShape(50))
                    .background(dotColor),
            )
        }
    }
}

private const val SLOW_WORD_MS = 1000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordWipeLine(
    words: List<LyricWord>,
    activeIdx: Int,
    progressMs: Long,
    live: Boolean = true,
    rich: Boolean = true,
    fontSize: androidx.compose.ui.unit.TextUnit = 26.sp,
    lineHeight: androidx.compose.ui.unit.TextUnit = 32.sp,
    weight: FontWeight = FontWeight.Bold,
    sungColor: Color = Color.White,
    unsungColor: Color = Color(0xFF76767C),
) {
    FlowRow(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        words.forEachIndexed { i, word ->
            val dur = (word.endMs - word.startMs).coerceAtLeast(1L)
            val sung = i < activeIdx
            val isCurrent = i == activeIdx && live
            val frac = when {
                sung -> 1f
                isCurrent -> ((progressMs - word.startMs).toFloat() / dur).coerceIn(0f, 1f)
                else -> 0f
            }
            val slow = dur >= SLOW_WORD_MS
            WordWipe(
                text = word.text + if (i < words.lastIndex) " " else "",
                frac = frac, sung = sung, isCurrent = isCurrent, slow = slow, rich = rich,
                fontSize = fontSize, lineHeight = lineHeight, weight = weight,
                sungColor = sungColor, unsungColor = unsungColor,
            )
        }
    }
}

@Composable
private fun WordWipe(
    text: String,
    frac: Float,
    sung: Boolean,
    isCurrent: Boolean,
    slow: Boolean,
    rich: Boolean = true,
    fontSize: androidx.compose.ui.unit.TextUnit = 26.sp,
    lineHeight: androidx.compose.ui.unit.TextUnit = 32.sp,
    weight: FontWeight = FontWeight.Bold,
    sungColor: Color = Color.White,
    unsungColor: Color = Color(0xFF76767C),
) {
    val f = frac.coerceIn(0f, 1f)
    val liftPx = with(LocalDensity.current) { 1.dp.toPx() }
    val rise = (f / 0.35f).coerceIn(0f, 1f)
    val eased = rise * rise * (3f - 2f * rise)
    val amt = when { sung -> 1f; isCurrent -> eased; else -> 0f }
    val feather = 0.24f
    val lo = (-feather + f * (1f + feather)).coerceIn(0f, 1f)
    val hi = (lo + feather).coerceIn(lo, 1f)
    val brush: Brush = when {
        f <= 0f -> SolidColor(unsungColor)
        f >= 1f -> SolidColor(sungColor)
        else -> Brush.horizontalGradient(0f to sungColor, lo to sungColor, hi to unsungColor, 1f to unsungColor)
    }
    Text(
        text,
        modifier = if (rich && amt > 0f) Modifier.graphicsLayer { translationY = -liftPx * amt } else Modifier,
        style = TextStyle(fontSize = fontSize, fontWeight = weight, lineHeight = lineHeight, letterSpacing = (-0.4).sp, brush = brush),
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LyricLineRow(
    line: LyricLine,
    isActive: Boolean,
    isPast: Boolean,
    progress: () -> Long,
    onSeek: () -> Unit,
    fontScale: Float = 1f,
    richMotion: Boolean = true,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
) {
    val progressMs = progress()
    val targetOpacity = when {
        isActive -> 1f
        isPast -> 0.18f
        else -> 0.25f
    }
    val opacity by animateFloatAsState(targetOpacity, tween(200), label = "lineOpacity")

    Box(Modifier.fillMaxWidth().graphicsLayer { alpha = opacity; clip = false }) {
        AmClickBox(
            onClick = onSeek,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .then(if (onFocused != null) Modifier.onFocusChanged { if (it.isFocused) onFocused() } else Modifier),
            shape = RoundedCornerShape(8.dp),
            containerColor = Color.Transparent,
            focusedColor = Color(0x1AFFFFFF),
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                if (isActive && line.words.isNotEmpty()) {
                    val activeIdx = line.words.indexOfLast { it.startMs <= progressMs }
                    WordWipeLine(
                        words = line.words, activeIdx = activeIdx, progressMs = progressMs,
                        rich = richMotion, fontSize = (24f * fontScale).sp, lineHeight = (30f * fontScale).sp,
                    )
                } else {
                    val style = when {
                        isActive -> TextStyle(fontSize = (24f * fontScale).sp, fontWeight = FontWeight.Bold, lineHeight = (30f * fontScale).sp, letterSpacing = (-0.4).sp, color = Color.White)
                        isPast -> TextStyle(color = Color(0xFFCCCCCC), fontSize = (18.5f * fontScale).sp, fontWeight = FontWeight.SemiBold, lineHeight = (24f * fontScale).sp, letterSpacing = (-0.2).sp)
                        else -> TextStyle(color = Color(0xFF8E8E93), fontSize = (18.5f * fontScale).sp, fontWeight = FontWeight.SemiBold, lineHeight = (24f * fontScale).sp, letterSpacing = (-0.2).sp)
                    }
                    Text(text = AnnotatedString(line.text), style = style)
                }

                val bg = line.background
                if (bg != null && bg.text.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    val bgProgress = progressMs + 300L
                    val bgLive = isActive && bgProgress in bg.startMs..(bg.endMs + 600L)
                    val bgTargetScale = if (bgLive) 1.08f else 0.93f
                    val bgScale by animateFloatAsState(bgTargetScale, tween(250), label = "bgScale")

                    Box(
                        Modifier.graphicsLayer {
                            scaleX = bgScale; scaleY = bgScale
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
                        },
                    ) {
                        if (bg.words.isNotEmpty()) {
                            val bgActiveIdx = if (bgLive) bg.words.indexOfLast { it.startMs <= bgProgress } else -1
                            WordWipeLine(
                                words = bg.words, activeIdx = bgActiveIdx, progressMs = bgProgress,
                                live = bgLive, rich = richMotion,
                                fontSize = 19.sp, lineHeight = 24.sp, weight = FontWeight.SemiBold,
                                sungColor = Color(0xFFE0E0E0), unsungColor = Color(0xFF6E6E73),
                            )
                        } else {
                            Text(
                                text = AnnotatedString(bg.text),
                                style = TextStyle(
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (bgLive) Color(0xFFE0E0E0) else Color(0xFF6E6E73),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

private val QueueTextShadow = Shadow(Color.Black.copy(alpha = 0.7f), blurRadius = 8f)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun QueuePanel(
    queue: List<com.applemusicktv.data.model.Song>,
    currentIndex: Int,
    userQueue: List<com.applemusicktv.data.model.Song> = emptyList(),
    onSelect: (Int) -> Unit,
    onSelectUserQueue: (Int) -> Unit = {},
    onMove: (from: Int, to: Int) -> Unit = { _, _ -> },
    leftFocus: FocusRequester? = null,
) {
    val listState = rememberLazyListState()
    var movingIndex by remember { mutableStateOf<Int?>(null) }
    var pickupHeld by remember { mutableStateOf(false) }
    val queueScope = rememberCoroutineScope()
    val moveFocus = remember { FocusRequester() }
    LaunchedEffect(movingIndex) { if (movingIndex != null) runCatching { moveFocus.requestFocus() } }
    LaunchedEffect(currentIndex, userQueue.size) { listState.animateScrollToItem(0) }

    Column(modifier = Modifier.fillMaxSize().offset(y = (-14).dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_up_next), style = TextStyle(fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Medium, shadow = QueueTextShadow))
            if (movingIndex != null) Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_hold_ok_drop), fontSize = 10.sp, color = Color(0xFF888888))
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (userQueue.isNotEmpty()) {
                item {
                    Text(
                        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_guest_queue),
                        fontSize = 10.sp,
                        color = Color(0xFF0091FF),
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                items(userQueue.size, key = { "uq_${userQueue[it].id}_$it" }) { idx ->
                    val song = userQueue[idx]
                    AmClickBox(
                        onClick = { onSelectUserQueue(idx) },
                        shape = RoundedCornerShape(6.dp),
                        containerColor = Color(0x150091FF), focusedColor = Color(0x250091FF),
                        focusedScale = 1.02f,
                        modifier = Modifier.fillMaxWidth().let { m ->
                            if (leftFocus != null) m.focusProperties { left = leftFocus } else m
                        },
                    ) {
                        QueueRow(song = song, trailing = song.durationFormatted, moving = false, guest = true)
                    }
                }
            }
            val visibleQueue = queue.drop(currentIndex + 1)
            items(visibleQueue.size, key = { rel -> "${queue.getOrNull(currentIndex + 1 + rel)?.id}_${currentIndex + 1 + rel}" }) { rel ->
                val idx = currentIndex + 1 + rel
                val song = visibleQueue[rel]
                val isMoving = idx == movingIndex
                var pressJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                var longFired by remember { mutableStateOf(false) }
                var dropArmed by remember { mutableStateOf(false) }
                fun centerKey(k: Key) = k == Key.Enter || k == Key.DirectionCenter
                val movingMod = if (isMoving) Modifier.focusRequester(moveFocus).onPreviewKeyEvent { event ->
                    val k = event.key
                    when {
                        k == Key.DirectionUp || k == Key.DirectionDown -> {
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            if (k == Key.DirectionUp) {
                                val target = (movingIndex!! - 1).coerceAtLeast(currentIndex + 1)
                                if (target != movingIndex) { onMove(movingIndex!!, target); movingIndex = target }
                            } else {
                                val target = (movingIndex!! + 1).coerceAtMost(queue.lastIndex)
                                if (target != movingIndex) { onMove(movingIndex!!, target); movingIndex = target }
                            }
                            true
                        }
                        centerKey(k) -> when (event.type) {
                            KeyEventType.KeyDown -> { if (!pickupHeld) dropArmed = true; true }
                            else -> when {
                                dropArmed -> { dropArmed = false; movingIndex = null; true }
                                pickupHeld -> { pickupHeld = false; longFired = false; true }
                                else -> false
                            }
                        }
                        k == Key.Back && event.type == KeyEventType.KeyDown -> { movingIndex = null; true }
                        else -> false
                    }
                } else Modifier.onPreviewKeyEvent { event ->
                    if (!centerKey(event.key)) return@onPreviewKeyEvent false
                    when (event.type) {
                        KeyEventType.KeyDown -> {
                            if (pressJob == null) {
                                pressJob = queueScope.launch {
                                    kotlinx.coroutines.delay(450)
                                    pickupHeld = true; longFired = true; movingIndex = idx
                                }
                            }
                            false
                        }
                        else -> {
                            pressJob?.cancel(); pressJob = null
                            if (longFired) { longFired = false; true } else false
                        }
                    }
                }
                AmClickBox(
                    onClick = {
                        when {
                            movingIndex == idx && pickupHeld -> pickupHeld = false
                            movingIndex == idx -> movingIndex = null
                            else -> onSelect(idx)
                        }
                    },
                    onLongClick = { pickupHeld = true; movingIndex = idx },
                    shape = RoundedCornerShape(6.dp),
                    containerColor = if (isMoving) Color(0x440091FF) else Color.Transparent,
                    focusedColor = if (isMoving) Color(0x550091FF) else Color(0x33FFFFFF),
                    focusedScale = 1.02f,
                    modifier = Modifier.fillMaxWidth().then(movingMod).let { m ->
                        if (leftFocus != null) m.focusProperties { left = leftFocus } else m
                    },
                ) {
                    QueueRow(song = song, trailing = song.durationFormatted, moving = isMoving)
                }
            }
        }
    }
}

@Composable
private fun QueueRow(song: com.applemusicktv.data.model.Song, trailing: String, moving: Boolean, guest: Boolean = false) {
    Row(
        Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(8.dp))
                .background(if (moving) Color(0x330091FF) else Color(0x1AFFFFFF)),
            contentAlignment = Alignment.Center,
        ) {
            if (moving) {
                Text("⠿", fontSize = 18.sp, color = Color(0xFF0091FF))
            } else {
                AsyncImage(
                    model = song.artworkUrl(96),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (guest) Box(
                    Modifier.align(Alignment.TopStart).padding(3.dp).size(7.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color(0xFF0091FF)),
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                song.title + if (song.isMusicVideo) " (MV)" else "",
                style = TextStyle(fontSize = 14.sp, color = Color.White, shadow = QueueTextShadow, fontWeight = FontWeight.Medium),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                song.artistName,
                style = TextStyle(fontSize = 12.sp, color = Color(0xFFB8B8B8), shadow = QueueTextShadow),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Text(trailing, style = TextStyle(fontSize = 12.sp, color = Color(0xFF9A9A9A), shadow = QueueTextShadow))
    }
}

internal fun screensaverLabel(min: Int): String = when {
    min <= 0 -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.state_off)
    min % 60 == 0 -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.np_hours_fmt, min / 60)
    else -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.np_min_fmt, min)
}

private enum class TransportIcon { Play, Pause, Prev, Next, Panel }

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TransportButton(
    icon: TransportIcon,
    onClick: () -> Unit,
    large: Boolean = false,
    loading: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val btnSize = if (large) 64.dp else 54.dp
    val canvasSize = if (large) 34.dp else 31.dp
    AmClickBox(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        containerColor = Color.Transparent,
        focusedColor = Color(0x28FFFFFF),
        focusedScale = 1.10f,
        modifier = modifier.size(btnSize),
    ) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            if (loading) {
                val spin = rememberInfiniteTransition(label = "spin")
                val angle by spin.animateFloat(
                    0f, 360f,
                    infiniteRepeatable(tween(900, easing = LinearEasing), AnimRepeatMode.Restart),
                    label = "spinAngle",
                )
                Canvas(Modifier.size(btnSize * 0.82f).graphicsLayer { rotationZ = angle }) {
                    val sw = if (large) 3f.dp.toPx() else 2.2f.dp.toPx()
                    val inset = sw / 2f
                    val arcSize = Size(size.width - sw, size.height - sw)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = Color.White.copy(alpha = 0.22f),
                        startAngle = 0f, sweepAngle = 360f, useCenter = false,
                        topLeft = topLeft, size = arcSize,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = StrokeCap.Round),
                    )
                    drawArc(
                        color = Color.White,
                        startAngle = 0f, sweepAngle = 90f, useCenter = false,
                        topLeft = topLeft, size = arcSize,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = StrokeCap.Round),
                    )
                }
            }
            val color = if (loading) Color.White.copy(alpha = 0.45f) else Color.White
            val glyph = when (icon) {
                TransportIcon.Play -> Glyph.PLAY
                TransportIcon.Pause -> Glyph.PAUSE
                TransportIcon.Prev -> Glyph.PREV
                TransportIcon.Next -> Glyph.NEXT
                TransportIcon.Panel -> Glyph.QUEUE
            }
            com.applemusicktv.ui.components.Icon(glyph, size = canvasSize, color = color)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun NpMenuItem(
    label: String,
    modifier: Modifier = Modifier,
    icon: Glyph? = null,
    checked: Boolean = false,
    onClick: () -> Unit,
) {
    AmClickBox(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        containerColor = Color.Transparent, focusedColor = Color(0xFF2E2E30),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                Box(Modifier.width(24.dp), contentAlignment = Alignment.CenterStart) {
                    com.applemusicktv.ui.components.Icon(icon, size = 16.dp, color = Color(0xFFC0C0C4))
                }
            }
            Text(label, fontSize = 13.5.sp, color = Color.White, modifier = Modifier.weight(1f))
            if (checked) com.applemusicktv.ui.components.Icon(Glyph.CHECK, size = 14.dp, color = Color(0xFF0091FF))
        }
    }
}

@Composable
private fun NpMenuDivider() {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)
            .height(1.dp).background(Color(0x14FFFFFF)),
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun GetInfoDialog(
    song: com.applemusicktv.data.model.Song,
    playerVm: PlayerViewModel,
    onDismiss: () -> Unit,
) {
    val npState = playerVm.state.collectAsState().value
    val isActiveSong = npState.currentSong?.id == song.id
    val fmt = if (isActiveSong) runCatching { playerVm.player.audioFormat }.getOrNull() else null
    val standalone = npState.standaloneActive
    val info = produceState<com.applemusicktv.data.model.SongInfo?>(initialValue = null, song.id) {
        value = runCatching { playerVm.songInfo(song.id) }.getOrNull()
    }.value
    val audioFeats = produceState<com.applemusicktv.data.network.AudioFeaturesDto?>(initialValue = null, song.id) {
        value = runCatching { playerVm.audioFeatures(song.id) }.getOrNull()
    }.value
    val writtenBy = if (isActiveSong) npState.lyricsCredits.filter { it.isNotBlank() } else emptyList()
    androidx.activity.compose.BackHandler(enabled = true) { onDismiss() }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        val scrollState = rememberScrollState()
        val scrollScope = rememberCoroutineScope()
        val scrollFocus = remember { FocusRequester() }
        val doneFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            repeat(20) {
                if (runCatching { scrollFocus.requestFocus() }.isSuccess) return@LaunchedEffect
                kotlinx.coroutines.delay(16)
            }
        }
        Column(
            Modifier
                .width(360.dp)
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF1C1C1E))
                .focusRequester(scrollFocus)
                .focusable()
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) false
                    else when (event.key) {
                        Key.DirectionDown -> {
                            if (scrollState.canScrollForward) {
                                scrollScope.launch { scrollState.animateScrollBy(260f) }; true
                            } else { runCatching { doneFocus.requestFocus() }; true }
                        }
                        Key.DirectionUp -> {
                            if (scrollState.canScrollBackward) {
                                scrollScope.launch { scrollState.animateScrollBy(-260f) }; true
                            } else false
                        }
                        else -> false
                    }
                }
                .padding(16.dp)
                .verticalScroll(scrollState),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (song.artworkUrl != null) AsyncImage(
                    model = song.artworkUrl(128), contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)),
                )
                Column(Modifier.weight(1f)) {
                    Text(song.title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(song.artistName, fontSize = 12.sp, color = Color(0xFF0091FF), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (song.albumName.isNotBlank()) Text(song.albumName, fontSize = 11.sp, color = Color(0xFF9A9A9E), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.height(12.dp))
            if (isActiveSong) {
                GetInfoSection(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_sec_now_playing))
                val codec = when {
                    fmt?.sampleMimeType?.contains("mp4a") == true || fmt?.sampleMimeType?.contains("aac") == true -> "AAC"
                    fmt?.sampleMimeType != null -> fmt.sampleMimeType!!.substringAfter('/').uppercase()
                    else -> "—"
                }
                GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_source), androidx.compose.ui.res.stringResource(if (standalone) com.applemusicktv.R.string.info_source_device else com.applemusicktv.R.string.info_source_server))
                GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_codec), codec)
                val avgBitrateKbps = npState.audioQuality?.bitrateKbps ?: 0
                if (avgBitrateKbps > 0) GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_bitrate), "$avgBitrateKbps kbps")
                if ((fmt?.sampleRate ?: -1) > 0) GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_sample_rate), "${fmt!!.sampleRate} Hz")
                if ((fmt?.channelCount ?: -1) > 0) GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_channels), if (fmt!!.channelCount == 2) androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_stereo) else "${fmt.channelCount}")
                Spacer(Modifier.height(14.dp))
            }
            GetInfoSection(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_sec_track))
            GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_duration), song.durationFormatted)
            audioFeats?.let { f ->
                val parts = listOfNotNull(
                    f.bpm?.let { "${it.toInt()} BPM" },
                    f.key?.let { com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.info_key_fmt, it) },
                    f.timeSignature?.let { "$it/4" },
                )
                if (parts.isNotEmpty()) GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_bpm_key), parts.joinToString(" · "))
            }
            if (song.genreNames.isNotEmpty()) GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_genre), song.genreNames.joinToString(", "))
            song.trackNumber?.let { GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_track), "$it") }
            info?.releaseDate?.takeIf { it.isNotBlank() }?.let { GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_released), it) }
            info?.contentRating?.takeIf { it == "explicit" }?.let { GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_rating), androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_explicit)) }
            GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_lyrics), if (song.hasLyrics) androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.state_available) else "—")
            Spacer(Modifier.height(14.dp))
            val composer = info?.composer?.takeIf { it.isNotBlank() }
            if (writtenBy.isNotEmpty() || composer != null || info?.recordLabel != null || info?.copyright != null || info?.isrc != null) {
                GetInfoSection(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_sec_credits))
                writtenBy.forEach { GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.lyrics_written_by), it) }
                if (composer != null && writtenBy.isEmpty()) GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_composer), composer)
                info?.recordLabel?.takeIf { it.isNotBlank() }?.let { GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_label), it) }
                info?.isrc?.takeIf { it.isNotBlank() }?.let { GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_isrc), it) }
                info?.copyright?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, fontSize = 11.sp, color = Color(0xFF7A7A7E), lineHeight = 15.sp)
                }
                Spacer(Modifier.height(14.dp))
            }
            GetInfoSection(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_sec_technical))
            GetInfoRow(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.info_id), song.id)
            Spacer(Modifier.height(18.dp))
            AmClickBox(
                onClick = onDismiss, shape = RoundedCornerShape(10.dp),
                containerColor = Color(0xFF2A2A2C), focusedColor = Color(0xFF3A3A3C),
                modifier = Modifier.fillMaxWidth().focusRequester(doneFocus),
            ) {
                Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), Alignment.Center) {
                    Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_done), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.White)
                }
            }
        }
    }
}

@Composable
private fun GetInfoSection(title: String) {
    Text(
        title, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFF7A7A7E),
        letterSpacing = 1.2.sp, modifier = Modifier.padding(bottom = 5.dp),
    )
}

@Composable
private fun GetInfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 12.sp, color = Color(0xFF9A9A9E))
        Text(value, fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp))
    }
}

/** Discreet Apple Music-style badge showing real decoded audio metadata from ExoPlayer. */
@Composable
private fun AudioQualityBadge(
    quality: com.applemusicktv.ui.viewmodel.AudioQualityInfo,
    modifier: Modifier = Modifier,
) {
    val label = when {
        quality.isDolbyAtmos -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_quality_dolby_atmos)
        quality.isHiResLossless -> "${quality.codec} · ${androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_quality_hires_lossless)}"
        quality.isLossless -> "${quality.codec} · ${androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_quality_lossless)}"
        quality.bitrateKbps > 0 -> "${quality.codec} · ${androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_quality_kbps_fmt, quality.bitrateKbps)}"
        quality.sampleRateKhz > 0f -> {
            val khz = if (quality.sampleRateKhz % 1f == 0f) quality.sampleRateKhz.toInt().toString()
            else String.format(java.util.Locale.US, "%.1f", quality.sampleRateKhz)
            "${quality.codec} · ${androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_quality_khz_fmt, khz)}"
        }
        else -> quality.codec
    }
    val highlight = quality.isLossless || quality.isDolbyAtmos
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (highlight) Color(0x280091FF) else Color(0x22FFFFFF))
            .border(
                width = 0.5.dp,
                color = if (highlight) Color(0x665CB8FF) else Color(0x2EFFFFFF),
                shape = RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        com.applemusicktv.ui.components.Icon(
            Glyph.WAVEFORM,
            size = 11.dp,
            color = if (highlight) Color(0xFF5CB8FF) else Color.White.copy(alpha = 0.84f),
        )
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.35.sp,
            color = Color.White.copy(alpha = 0.88f),
            maxLines = 1,
        )
    }
}

/**
 * Pure-Compose AutoMix Luma-Dissolve overlay (minSdk 23, no extra OpenGL):
 * Drawn ON TOP of the incoming cover inside an Offscreen-composited cover Box during the ~1.8s
 * dissolve. As [progress] drops 1f → 0f, dark regions fade away quickly (SrcOver) while bright
 * highlights linger longest via BlendMode.Screen — zero brightness pop at start or end.
 */
@Composable
private fun CrossfadeLumaDissolveOverlay(
    oldBitmap: androidx.compose.ui.graphics.ImageBitmap?,
    oldUrl: String?,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val t = progress.coerceIn(0f, 1f)
    if (t <= 0.005f) return
    val baseAlpha = (t * t).coerceIn(0f, 1f)
    val screenAlpha = ((1f - baseAlpha) * t * 1.15f).coerceIn(0f, 0.75f)
    if (oldBitmap != null) {
        Canvas(modifier = modifier) {
            val dstW = size.width.toInt().coerceAtLeast(1)
            val dstH = size.height.toInt().coerceAtLeast(1)
            val srcW = oldBitmap.width.coerceAtLeast(1)
            val srcH = oldBitmap.height.coerceAtLeast(1)
            val srcAspect = srcW.toFloat() / srcH.toFloat()
            val dstAspect = dstW.toFloat() / dstH.toFloat()
            val cropW: Int
            val cropH: Int
            val cropX: Int
            val cropY: Int
            if (srcAspect > dstAspect) {
                cropH = srcH
                cropW = (srcH * dstAspect).toInt().coerceIn(1, srcW)
                cropX = (srcW - cropW) / 2
                cropY = 0
            } else {
                cropW = srcW
                cropH = (srcW / dstAspect).toInt().coerceIn(1, srcH)
                cropX = 0
                cropY = (srcH - cropH) / 2
            }
            val srcOff = IntOffset(cropX, cropY)
            val srcSz = IntSize(cropW, cropH)
            val dstSz = IntSize(dstW, dstH)
            if (baseAlpha > 0.005f) {
                drawImage(
                    image = oldBitmap,
                    srcOffset = srcOff,
                    srcSize = srcSz,
                    dstOffset = IntOffset.Zero,
                    dstSize = dstSz,
                    alpha = baseAlpha,
                    blendMode = BlendMode.SrcOver,
                )
            }
            if (screenAlpha > 0.005f) {
                drawImage(
                    image = oldBitmap,
                    srcOffset = srcOff,
                    srcSize = srcSz,
                    dstOffset = IntOffset.Zero,
                    dstSize = dstSz,
                    alpha = screenAlpha,
                    blendMode = BlendMode.Screen,
                )
            }
        }
    } else if (oldUrl != null) {
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(oldUrl)
                .crossfade(false)
                .bitmapConfig(Bitmap.Config.ARGB_8888)
                .allowRgb565(false)
                .build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.graphicsLayer { alpha = baseAlpha },
        )
    }
}

@Composable
private fun MixingPill(reduceMotion: Boolean, fade: Float = 1f) {
    val transition = rememberInfiniteTransition(label = "mixingPill")
    val pulse by transition.animateFloat(
        initialValue = if (reduceMotion) 1f else 0.58f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(animation = tween(950, easing = FastOutSlowInEasing), repeatMode = AnimRepeatMode.Reverse),
        label = "mixingPulse",
    )
    val alpha = (fade * (if (reduceMotion) 0.92f else pulse)).coerceIn(0f, 1f)
    Row(
        modifier = Modifier
            .graphicsLayer { this.alpha = alpha; clip = false }
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0x280091FF))
            .border(0.5.dp, Color(0x665CB8FF), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        com.applemusicktv.ui.components.Icon(Glyph.WAND_RAYS, size = 11.dp, color = Color(0xFF5CB8FF))
        Text(
            text = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_mixing),
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.35.sp,
            color = Color.White.copy(alpha = 0.92f),
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun NpSwitchButton(
    glyph: Glyph,
    active: Boolean,
    focus: FocusRequester,
    leftFocus: FocusRequester? = null,
    rightFocus: FocusRequester? = null,
    onClick: () -> Unit,
) {
    AmClickBox(
        onClick = onClick,
        modifier = Modifier
            .size(36.dp)
            .focusRequester(focus)
            .focusProperties {
                if (leftFocus != null) left = leftFocus
                if (rightFocus != null) right = rightFocus
            },
        shape = RoundedCornerShape(12.dp),
        containerColor = if (active) Color(0x4DFFFFFF) else Color.Transparent,
        focusedColor = if (active) Color(0x66FFFFFF) else Color(0x29FFFFFF),
        focusedScale = 1.08f,
    ) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            com.applemusicktv.ui.components.Icon(
                glyph, size = 17.dp,
                color = if (active) Color(0xFF17171A) else Color(0x8CFFFFFF),
            )
        }
    }
}

@Composable
private fun NpToggleIcon(
    glyph: Glyph,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    AmClickBox(
        onClick = onClick,
        modifier = modifier.height(44.dp),
        shape = RoundedCornerShape(10.dp),
        containerColor = if (active) Color(0x330091FF) else Color(0xFF2A2A2C),
        focusedColor = if (active) Color(0xA80091FF) else Color(0xFF5E5E6B),
        focusedScale = 1.06f,
    ) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            com.applemusicktv.ui.components.Icon(
                glyph, size = 18.dp,
                color = if (active) Color(0xFF0091FF) else Color.White,
            )
        }
    }
}

@Composable
private fun MarqueeText(
    text: String,
    modifier: Modifier = Modifier,
    fontSize: androidx.compose.ui.unit.TextUnit = 16.sp,
    fontWeight: FontWeight = FontWeight.Normal,
    color: Color = Color.White,
    letterSpacing: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
    scroll: Boolean = true,
    centerAlign: Boolean = true,
) {
    val scrollState = rememberScrollState()
    var overflows by remember(text) { mutableStateOf(false) }
    var measured by remember(text) { mutableStateOf(false) }
    LaunchedEffect(text, overflows) {
        if (!overflows || !scroll) return@LaunchedEffect
        val ease = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)
        scrollState.scrollTo(0)
        while (true) {
            kotlinx.coroutines.delay(1400)
            scrollState.animateScrollTo(scrollState.maxValue, tween(6000, easing = ease))
            kotlinx.coroutines.delay(1400)
            scrollState.animateScrollTo(0, tween(6000, easing = ease))
        }
    }
    Box(
        modifier = modifier.clipToBounds().then(
            if (overflows) Modifier
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val w = size.width
                    val edge = 22f
                    val leftFade = if (scrollState.value > 2) Color.Transparent else Color.Black
                    val rightFade = if (scrollState.value < scrollState.maxValue - 2) Color.Transparent else Color.Black
                    drawRect(
                        Brush.horizontalGradient(
                            0f to leftFade,
                            (edge / w).coerceIn(0f, 0.5f) to Color.Black,
                            (1f - edge / w).coerceIn(0.5f, 1f) to Color.Black,
                            1f to rightFade,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            else Modifier,
        ),
        contentAlignment = if (centerAlign && !overflows) Alignment.Center else Alignment.CenterStart,
    ) {
        Text(
            text = text,
            style = TextStyle(
                fontSize = fontSize,
                fontWeight = fontWeight,
                color = color,
                letterSpacing = letterSpacing,
                shadow = Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 0f), blurRadius = 20f),
            ),
            maxLines = 1,
            softWrap = false,
            textAlign = if (overflows || !centerAlign) androidx.compose.ui.text.style.TextAlign.Start else androidx.compose.ui.text.style.TextAlign.Center,
            overflow = if (overflows) TextOverflow.Visible else TextOverflow.Ellipsis,
            modifier = if (overflows) Modifier.horizontalScroll(scrollState, enabled = false) else Modifier.fillMaxWidth(),
            onTextLayout = { result ->
                if (!measured) {
                    measured = true
                    overflows = scroll && result.didOverflowWidth
                }
            },
        )
    }
}

private fun formatMs(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}
