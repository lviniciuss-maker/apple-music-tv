package com.applemusicktv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import com.applemusicktv.ui.components.AmClickBox
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.*
import com.applemusicktv.BuildConfig
import com.applemusicktv.ui.viewmodel.DevMenuViewModel
import com.applemusicktv.ui.viewmodel.PlayerViewModel
import com.applemusicktv.util.UpdateChecker
import com.applemusicktv.util.UpdateInfo
import kotlinx.coroutines.launch

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun DevMenuScreen(
    playerVm: PlayerViewModel,
    onDataRefresh: () -> Unit = {},
    initialUpdate: UpdateInfo? = null,
    modifier: Modifier = Modifier,
) {
    val vm: DevMenuViewModel = hiltViewModel()
    val state by vm.state.collectAsState()
    val pstate by playerVm.state.collectAsState()
    var pcIpDraft by remember(state.pcServerIp) { mutableStateOf(state.pcServerIp) }
    var confirmReset by remember { mutableStateOf(false) }
    var showSignIn by remember { mutableStateOf(false) }
    // Phone page (:8080) asked for the sign-in to open on the TV — honor it here too.
    LaunchedEffect(state.openSignIn) {
        if (state.openSignIn) { showSignIn = true; vm.consumeSignInRequest() }
    }
    // PC IP is a press-to-edit button, not a live field: a focused BasicTextField pops the
    // Fire TV IME by itself the moment D-pad focus lands on it.
    var pcIpEditing by remember { mutableStateOf(false) }
    val pcIpFocus = remember { FocusRequester() }
    val ctx = LocalContext.current
    val rootView = androidx.compose.ui.platform.LocalView.current
    fun hideIme() = runCatching {
        ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(rootView.windowToken, 0)
    }

    // Live network activity — polled from the shared NetworkLog buffer while Settings is open.
    var netLogs by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(Unit) {
        while (true) { netLogs = vm.networkLogs(); kotlinx.coroutines.delay(1000) }
    }

    // tvOS-style split view: a persistent category sidebar on the left, the selected category's
    // settings in a scrolling pane on the right. Categories are focus-to-select (moving the remote
    // onto one shows its pane), like Apple TV Settings.
    val categoryIds = listOf("Playback", "Lyrics", "Now Playing", "Audio & Sync", "System", "Developer", "Logs")
    val categoryLabels = listOf(
        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_playback),
        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_lyrics),
        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_now_playing),
        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_audio_sync),
        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_system),
        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_developer),
        androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_logs),
    )
    var selectedCat by rememberSaveable { mutableStateOf(0) }
    if (selectedCat > categoryIds.lastIndex) selectedCat = categoryIds.lastIndex

    Box(modifier.fillMaxSize().background(Color(0xFF0A0A0A))) {
      Row(Modifier.fillMaxSize()) {
        // ── Sidebar ────────────────────────────────────────────────────────
        Column(
            Modifier.width(300.dp).fillMaxHeight().background(Color(0xFF0E0E10))
                .padding(horizontal = 18.dp, vertical = 40.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.settings_title), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.padding(start = 10.dp, bottom = 18.dp))
            categoryLabels.forEachIndexed { i, label ->
                SidebarItem(label, selected = selectedCat == i) { selectedCat = i }
            }
        }

        // ── Content pane ────────────────────────────────────────────────────
        Column(
            modifier = Modifier.weight(1f).fillMaxHeight()
                .padding(horizontal = 40.dp, vertical = 40.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          val cat = categoryIds.getOrElse(selectedCat) { "Playback" }
          val catTitle = categoryLabels.getOrElse(selectedCat) { categoryLabels.first() }
          Text(catTitle, fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White,
              modifier = Modifier.padding(bottom = 6.dp))

          // One shared pref, its ONE switch lives in System only. Hiding only — never disables
          // a feature or its saved value; every if (advanced) gate below still reads this pref.
          if (cat == "System") {
            var appLang by remember { mutableStateOf(com.applemusicktv.util.AppLocale.getLanguage(ctx)) }
            Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_language),
                value = com.applemusicktv.util.AppLocale.languageLabel(appLang),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_language_sub),
                onDec = {
                    appLang = com.applemusicktv.util.AppLocale.stepLanguage(ctx, -1)
                    onDataRefresh()
                    (ctx as? android.app.Activity)?.recreate()
                },
                onInc = {
                    appLang = com.applemusicktv.util.AppLocale.stepLanguage(ctx, 1)
                    onDataRefresh()
                    (ctx as? android.app.Activity)?.recreate()
                },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_advanced), on = state.advanced,
                sub = androidx.compose.ui.res.stringResource(if (state.advanced) com.applemusicktv.R.string.set_advanced_on else com.applemusicktv.R.string.set_advanced_off),
                onToggle = { vm.setAdvanced(!state.advanced) },
            )
          }

          if (cat == "System") {
            UpdatesSection(initialUpdate)
            PhoneServerRow(state.webServerUrl, playerVm)
          }

          if (cat == "Playback") {
            SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_transitions))
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix), on = pstate.autoMixEnabled,
                sub = androidx.compose.ui.res.stringResource(if (pstate.autoMixEnabled) com.applemusicktv.R.string.set_automix_on else com.applemusicktv.R.string.set_automix_off),
                onToggle = { playerVm.toggleAutoMix() },
            )
            if (pstate.autoMixEnabled) {
                Stepper(
                    label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix_point), value = pstate.autoMixPoint.localizedLabel(),
                    sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix_point_sub),
                    onDec = { if (state.advanced) playerVm.cycleAutoMixPointAll() else playerVm.cycleAutoMixPoint() },
                    onInc = { if (state.advanced) playerVm.cycleAutoMixPointAll() else playerVm.cycleAutoMixPoint() },
                )
            }
            Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_crossfade), value = "%.1fs".format(state.crossfadeMs / 1000f),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_crossfade_sub),
                onDec = { vm.setCrossfade(state.crossfadeMs - 500) },
                onInc = { vm.setCrossfade(state.crossfadeMs + 500) },
            )
            SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_vocals_audio))
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_sing), on = pstate.singEnabled,
                sub = androidx.compose.ui.res.stringResource(if (pstate.singEnabled) com.applemusicktv.R.string.set_sing_on else com.applemusicktv.R.string.set_sing_off),
                onToggle = { playerVm.toggleSing() },
            )
            if (pstate.singEnabled) Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_sing_gated), on = pstate.singLyricGated,
                sub = androidx.compose.ui.res.stringResource(if (pstate.singLyricGated) com.applemusicktv.R.string.set_sing_gated_on else com.applemusicktv.R.string.set_sing_gated_off),
                onToggle = { playerVm.toggleSingLyricGated() },
            )
            SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.cat_playback))
            var playReporting by remember { mutableStateOf(playerVm.playReportingEnabled()) }
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_report_plays),
                on = playReporting,
                sub = androidx.compose.ui.res.stringResource(if (playReporting) com.applemusicktv.R.string.set_report_plays_on else com.applemusicktv.R.string.set_report_plays_off),
                onToggle = { playReporting = !playReporting; playerVm.setPlayReporting(playReporting) },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_volume_leveling), on = pstate.volumeLeveling,
                sub = androidx.compose.ui.res.stringResource(if (pstate.volumeLeveling) com.applemusicktv.R.string.set_volume_leveling_on else com.applemusicktv.R.string.set_volume_leveling_off),
                onToggle = { playerVm.toggleVolumeLeveling() },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_prefetch), on = pstate.prefetchEnabled,
                sub = androidx.compose.ui.res.stringResource(if (pstate.prefetchEnabled) com.applemusicktv.R.string.set_prefetch_on else com.applemusicktv.R.string.set_prefetch_off),
                onToggle = { playerVm.togglePrefetch() },
            )
            SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_guest))
            val guestEnabled by vm.guestPrefs.enabled.collectAsState()
            val guestCornerQr by vm.guestPrefs.cornerQr.collectAsState()
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.np_guest_queue), on = guestEnabled,
                sub = androidx.compose.ui.res.stringResource(if (guestEnabled) com.applemusicktv.R.string.set_guest_queue_on else com.applemusicktv.R.string.set_guest_queue_off),
                onToggle = { vm.guestPrefs.setEnabled(!guestEnabled) },
            )
            if (guestEnabled) Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_guest_qr), on = guestCornerQr,
                sub = androidx.compose.ui.res.stringResource(if (guestCornerQr) com.applemusicktv.R.string.set_guest_qr_on else com.applemusicktv.R.string.set_guest_qr_off),
                onToggle = { vm.guestPrefs.setCornerQr(!guestCornerQr) },
            )
            if (state.advanced) {
            if (pstate.autoMixEnabled) {
                SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_advanced_mixing))
                Stepper(
                    label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix_intensity), value = "±${(pstate.autoMixMaxStretch * 100).toInt()}%",
                    sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix_intensity_sub),
                    onDec = { playerVm.cycleAutoMixStretch() },
                    onInc = { playerVm.cycleAutoMixStretch() },
                )
                Toggle(
                    label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix_tempolock), on = pstate.autoMixTempoLock,
                    sub = androidx.compose.ui.res.stringResource(if (pstate.autoMixTempoLock) com.applemusicktv.R.string.set_automix_tempolock_on else com.applemusicktv.R.string.set_automix_tempolock_off),
                    onToggle = { playerVm.toggleAutoMixTempoLock() },
                )
                Stepper(
                    label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix_length), value = "${pstate.autoMixTransitionMs / 1000}s",
                    sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_automix_length_sub),
                    onDec = { playerVm.cycleAutoMixTransition(up = false) },
                    onInc = { playerVm.cycleAutoMixTransition(up = true) },
                )
            }
            SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_power))
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_bg_play), on = pstate.backgroundPlayEnabled,
                sub = androidx.compose.ui.res.stringResource(if (pstate.quitOnExit) com.applemusicktv.R.string.set_bg_play_quit_off else if (pstate.backgroundPlayEnabled) com.applemusicktv.R.string.set_bg_play_on else com.applemusicktv.R.string.set_bg_play_off),
                enabled = !pstate.quitOnExit,
                onToggle = { playerVm.toggleBackgroundPlay() },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_quit_on_exit), on = pstate.quitOnExit,
                sub = androidx.compose.ui.res.stringResource(if (pstate.quitOnExit) com.applemusicktv.R.string.set_quit_on_exit_on else com.applemusicktv.R.string.set_quit_on_exit_off),
                onToggle = { playerVm.toggleQuitOnExit() },
            )
            }
          }

          if (cat == "Lyrics") {
            Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_lyrics_size),
                value = lyricsScaleLabel(pstate.lyricsScale),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_lyrics_size_sub),
                onDec = { playerVm.stepLyricsScale(-1) },
                onInc = { playerVm.stepLyricsScale(1) },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_lyrics_pron), on = pstate.lyricsRomanize,
                sub = when {
                    pstate.jaPackDownloading -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_lyrics_pron_dl)
                    pstate.lyricsRomanize -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_lyrics_pron_on)
                    else -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_lyrics_pron_off)
                },
                onToggle = { playerVm.toggleLyricsRomanize() },
            )
            if (state.advanced) {
            SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_scrolling))
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_smooth_scroll), on = pstate.smoothLyricScroll,
                sub = androidx.compose.ui.res.stringResource(if (pstate.smoothLyricScroll) com.applemusicktv.R.string.set_smooth_scroll_on else com.applemusicktv.R.string.set_smooth_scroll_off),
                onToggle = { playerVm.setSmoothLyricScroll(!pstate.smoothLyricScroll) },
            )
            Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_early_scroll),
                value = if (pstate.earlyScrollMs <= 0) androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.state_off) else "${pstate.earlyScrollMs} ms",
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_early_scroll_sub),
                onDec = { playerVm.setEarlyScrollMs(pstate.earlyScrollMs - 50) },
                onInc = { playerVm.setEarlyScrollMs(pstate.earlyScrollMs + 50) },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_seek_fade_comp), on = pstate.seekFadeComp,
                sub = androidx.compose.ui.res.stringResource(if (pstate.seekFadeComp) com.applemusicktv.R.string.set_seek_fade_comp_on else com.applemusicktv.R.string.set_seek_fade_comp_off),
                onToggle = { playerVm.setSeekFadeComp(!pstate.seekFadeComp) },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_auto_scroll_unsynced), on = pstate.autoScrollUnsynced,
                sub = androidx.compose.ui.res.stringResource(if (pstate.autoScrollUnsynced) com.applemusicktv.R.string.set_auto_scroll_unsynced_on else com.applemusicktv.R.string.set_auto_scroll_unsynced_off),
                onToggle = { playerVm.setAutoScrollUnsynced(!pstate.autoScrollUnsynced) },
            )
            }
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_translate_lyrics), on = pstate.translateLyrics,
                sub = androidx.compose.ui.res.stringResource(if (pstate.translateLyrics) com.applemusicktv.R.string.set_translate_lyrics_on else com.applemusicktv.R.string.set_translate_lyrics_off),
                onToggle = { playerVm.toggleTranslateLyrics() },
            )
            if (state.advanced && pstate.translateLyrics) Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_translate_lang),
                value = com.applemusicktv.util.AppLocale.translateLangName(pstate.translateLang),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_translate_lang_sub),
                onDec = { playerVm.stepTranslateLang(-1) },
                onInc = { playerVm.stepTranslateLang(1) },
            )
            if (state.advanced && pstate.translateLyrics) Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_translate_nonlatin), on = pstate.translateNonLatinOnly,
                sub = androidx.compose.ui.res.stringResource(if (pstate.translateNonLatinOnly) com.applemusicktv.R.string.set_translate_nonlatin_on else com.applemusicktv.R.string.set_translate_nonlatin_off),
                onToggle = { playerVm.toggleTranslateNonLatin() },
            )
          }

          if (cat == "Now Playing") {
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_tablet_diffuse),
                on = pstate.tabletDiffuseMode,
                sub = androidx.compose.ui.res.stringResource(if (pstate.tabletDiffuseMode) com.applemusicktv.R.string.set_tablet_diffuse_on else com.applemusicktv.R.string.set_tablet_diffuse_off),
                onToggle = { playerVm.toggleTabletDiffuseMode() },
            )
            Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_background),
                value = pstate.nowPlayingBackground.localizedLabel(),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_background_sub),
                onDec = { playerVm.stepNowPlayingBackground(-1) },
                onInc = { playerVm.stepNowPlayingBackground(1) },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_art),
                on = pstate.motionArtworkEnabled && !pstate.lowPowerMode,
                sub = when {
                    pstate.lowPowerMode -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_art_lowpower)
                    pstate.motionArtworkEnabled -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_art_on_fmt, pstate.motionArtworkQuality.label)
                    else -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_art_off)
                },
                enabled = !pstate.lowPowerMode,
                onToggle = { playerVm.toggleMotionArtwork() },
            )
            if (pstate.motionArtworkEnabled && !pstate.lowPowerMode) Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_quality),
                value = pstate.motionArtworkQuality.label,
                sub = when (pstate.motionArtworkQuality.maxSize) {
                    540 -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_q540)
                    1080 -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_q1080)
                    else -> androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_motion_q720)
                },
                onDec = { playerVm.stepMotionArtworkQuality(-1) },
                onInc = { playerVm.stepMotionArtworkQuality(1) },
            )
            if (state.advanced) Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_show_info), on = pstate.showNowPlayingInfo,
                sub = androidx.compose.ui.res.stringResource(if (pstate.showNowPlayingInfo) com.applemusicktv.R.string.set_show_info_on else com.applemusicktv.R.string.set_show_info_off),
                onToggle = { playerVm.toggleNowPlayingInfo() },
            )
            if (state.advanced) Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_media_notif), on = pstate.mediaNotification,
                sub = androidx.compose.ui.res.stringResource(if (pstate.mediaNotification) com.applemusicktv.R.string.set_media_notif_on else com.applemusicktv.R.string.set_media_notif_off),
                onToggle = { playerVm.toggleMediaNotification() },
            )
            if (state.advanced && pstate.nowPlayingBackground != com.applemusicktv.ui.viewmodel.NowPlayingBackground.BLACK) Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_intensity),
                value = intensityLabel(pstate.beatIntensity),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_intensity_sub),
                onDec = { playerVm.stepBeatIntensity(-1) },
                onInc = { playerVm.stepBeatIntensity(1) },
            )
            if (state.advanced && pstate.nowPlayingBackground == com.applemusicktv.ui.viewmodel.NowPlayingBackground.PROJECTOR) Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_orb_speed),
                value = orbSpeedLabel(pstate.orbSpeed),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_orb_speed_sub),
                onDec = { playerVm.stepOrbSpeed(-1) },
                onInc = { playerVm.stepOrbSpeed(1) },
            )
            if (state.advanced) Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_reduce_motion), on = pstate.reduceMotion,
                sub = androidx.compose.ui.res.stringResource(if (pstate.reduceMotion) com.applemusicktv.R.string.set_reduce_motion_on else com.applemusicktv.R.string.set_reduce_motion_off),
                onToggle = { playerVm.toggleReduceMotion() },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_low_power), on = pstate.lowPowerMode,
                sub = androidx.compose.ui.res.stringResource(if (pstate.lowPowerMode) com.applemusicktv.R.string.set_low_power_on else com.applemusicktv.R.string.set_low_power_off),
                onToggle = { playerVm.toggleLowPowerMode() },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_screensaver),
                on = pstate.screensaverTimeoutMin > 0,
                sub = if (pstate.screensaverTimeoutMin > 0) androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_screensaver_on_fmt, screensaverLabel(pstate.screensaverTimeoutMin))
                      else androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_screensaver_off),
                onToggle = { playerVm.toggleScreensaver() },
            )
            if (pstate.screensaverTimeoutMin > 0) Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_screensaver_timeout),
                value = screensaverLabel(pstate.screensaverTimeoutMin),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_screensaver_timeout_sub),
                onDec = { playerVm.stepScreensaverTimeout(-1) },
                onInc = { playerVm.stepScreensaverTimeout(1) },
            )
            if (state.advanced && pstate.screensaverTimeoutMin > 0) Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_ambient_screensaver), on = pstate.screensaverKeepBackground,
                sub = androidx.compose.ui.res.stringResource(if (pstate.screensaverKeepBackground) com.applemusicktv.R.string.set_ambient_screensaver_on else com.applemusicktv.R.string.set_ambient_screensaver_off),
                onToggle = { playerVm.toggleScreensaverKeepBackground() },
            )
          }

          if (cat == "Playback") {
            val cacheCap by playerVm.cacheCapBytes.collectAsState()
            if (state.advanced) Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_media_cache),
                value = cacheLabel(cacheCap),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_media_cache_sub),
                onDec = { playerVm.stepCacheCap(-1) },
                onInc = { playerVm.stepCacheCap(1) },
            )
          }

          if (cat == "System") {
            var remote by remember { mutableStateOf(playerVm.remoteOverride()) }
            val remoteOrder = listOf(
                com.applemusicktv.data.OnboardingPreferences.REMOTE_AUTO,
                com.applemusicktv.data.OnboardingPreferences.REMOTE_FIRE,
                com.applemusicktv.data.OnboardingPreferences.REMOTE_GOOGLE,
            )
            fun remoteLabel(v: String) = when (v) {
                com.applemusicktv.data.OnboardingPreferences.REMOTE_FIRE -> "Fire TV"
                com.applemusicktv.data.OnboardingPreferences.REMOTE_GOOGLE -> "Google TV"
                else -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.state_auto)
            }
            fun stepRemote(dir: Int) {
                val i = (remoteOrder.indexOf(remote).coerceAtLeast(0) + dir + remoteOrder.size) % remoteOrder.size
                remote = remoteOrder[i]; playerVm.setRemoteOverride(remote)
            }
            Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_remote_type),
                value = remoteLabel(remote),
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_remote_type_sub),
                onDec = { stepRemote(-1) },
                onInc = { stepRemote(1) },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_standalone), on = state.standaloneOn,
                sub = androidx.compose.ui.res.stringResource(if (state.standaloneOn) com.applemusicktv.R.string.set_standalone_on else com.applemusicktv.R.string.set_standalone_off),
                onToggle = { vm.toggleStandalone() },
            )
          }

          if (cat == "Audio & Sync") {
            // One delay drives both the beat visuals and the lyric clock. A ~200 ms display baseline is
            // built in (so this normally reads 0); Automatic adds a Bluetooth estimate on top when a BT
            // output is live. "Extra" is your own nudge on top of all that.
            Text(
                androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.av_output_fmt, pstate.avOutputLabel),
                fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium,
            )
            Text(
                androidx.compose.ui.res.stringResource(if (pstate.avSyncAuto && pstate.avOnBluetooth) com.applemusicktv.R.string.av_bt_applied else com.applemusicktv.R.string.av_standard),
                fontSize = 10.sp, color = Color(0xFF999999), modifier = Modifier.padding(bottom = 4.dp),
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_av_auto),
                on = pstate.avSyncAuto,
                sub = androidx.compose.ui.res.stringResource(if (pstate.avSyncAuto) com.applemusicktv.R.string.set_av_auto_on else com.applemusicktv.R.string.set_av_auto_off),
                onToggle = { playerVm.setAvSyncAuto(!pstate.avSyncAuto) },
            )
            Toggle(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_haptics), on = pstate.rumbleEnabled,
                sub = androidx.compose.ui.res.stringResource(if (pstate.rumbleEnabled) com.applemusicktv.R.string.set_haptics_on else com.applemusicktv.R.string.set_haptics_off),
                onToggle = { playerVm.toggleRumble() },
            )
            if (state.advanced && pstate.rumbleEnabled) {
                Stepper(
                    label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_haptics_follow),
                    value = androidx.compose.ui.res.stringResource(if (pstate.hapticFollow == "drums") com.applemusicktv.R.string.set_haptics_drums else com.applemusicktv.R.string.set_haptics_beat),
                    sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_haptics_follow_sub),
                    onDec = { playerVm.setHapticFollow(if (pstate.hapticFollow == "drums") "beat" else "drums") },
                    onInc = { playerVm.setHapticFollow(if (pstate.hapticFollow == "drums") "beat" else "drums") },
                )
                Stepper(
                    label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_haptics_strength),
                    value = "${pstate.hapticStrength} %",
                    sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_haptics_strength_sub),
                    onDec = { playerVm.setHapticStrength(pstate.hapticStrength - 10) },
                    onInc = { playerVm.setHapticStrength(pstate.hapticStrength + 10) },
                )
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_haptics_try), fontSize = 12.sp, color = Color.White,
                    fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp))
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_haptics_try_sub), fontSize = 10.sp, color = Color(0xFF999999),
                    modifier = Modifier.padding(bottom = 8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.haptic_kick),  Color(0xFF3A3A3C), small = true) { playerVm.testHaptic("kick") }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.haptic_snare), Color(0xFF3A3A3C), small = true) { playerVm.testHaptic("snare") }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.haptic_note),  Color(0xFF3A3A3C), small = true) { playerVm.testHaptic("note") }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.haptic_drop),  Color(0xFF3A3A3C), small = true) { playerVm.testHaptic("drop") }
                }
            }
            if (state.advanced) Stepper(
                label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_extra_offset), value = "${state.lyricsOffsetMs}ms",
                sub = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.set_extra_offset_sub),
                onDec = { vm.setLyricsOffset(state.lyricsOffsetMs - 10) },
                onInc = { vm.setLyricsOffset(state.lyricsOffsetMs + 10) },
            )
          }

          if (cat == "Developer") {
                SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_account))
                StatusChip(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_bearer_token), state.hasBearer, androidx.compose.ui.res.stringResource(if (!state.hasBearer) com.applemusicktv.R.string.dev_bearer_missing else com.applemusicktv.R.string.state_active))
                StatusChip("Music-User-Token", state.hasMUT, state.mutSetAt?.let { androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_mut_set_fmt, it) } ?: androidx.compose.ui.res.stringResource(if (!state.hasMUT) com.applemusicktv.R.string.dev_mut_missing else com.applemusicktv.R.string.state_active))
                StatusChip(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_server), state.serverOk, androidx.compose.ui.res.stringResource(if (state.serverOk) com.applemusicktv.R.string.dev_server_ok else com.applemusicktv.R.string.dev_server_down))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_sign_in), Color(0xFF1A2233), small = true) { showSignIn = true }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_recheck_server), Color(0xFF1A2A1A), small = true) { vm.recheckServer(playerVm, onDone = onDataRefresh) }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_refresh), Color(0xFF2A2A2A), small = true) { vm.refresh(onDone = onDataRefresh) }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_replay_setup), Color(0xFF2A2A1A), small = true) { playerVm.resetOnboarding() }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_clear_token), Color(0xFF3A1A1A), small = true) { vm.clearMUT() }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_force_quit), Color(0xFF3A1A1A), small = true) {
                        playerVm.stopPlayback()
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                }
                // In-app Apple Music sign-in: full-screen WebView that captures the media-user-token.
                if (showSignIn) {
                    androidx.compose.ui.window.Dialog(
                        onDismissRequest = { showSignIn = false },
                        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
                    ) {
                        AppleSignInScreen(
                            onToken = { token -> vm.setMUT(token); showSignIn = false; onDataRefresh() },
                            onClose = { showSignIn = false },
                            webServer = vm.signInWebServer,
                            fetchDevToken = { vm.developerToken() },
                        )
                    }
                }

                SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_connection))
                if (state.webServerUrl.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().background(Color(0xFF0D1F0D), RoundedCornerShape(10.dp)).padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_phone_server_caps), fontSize = 9.sp, color = Color(0xFF6BCB77), fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                        Text(state.webServerUrl, fontSize = 15.sp, color = Color.White, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
                        Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_phone_server_hint), fontSize = 11.sp, color = Color(0xFF557755))
                    }
                }
                Column(
                    Modifier.fillMaxWidth().background(Color(0xFF1A1A1A), RoundedCornerShape(10.dp)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_pc_server_caps), fontSize = 9.sp, color = Color(0xFF888888), fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (pcIpEditing) {
                            // Editing: OK opened this, so the field may hold focus + IME. Done/Back closes.
                            LaunchedEffect(Unit) { runCatching { pcIpFocus.requestFocus() } }
                            androidx.activity.compose.BackHandler(enabled = true) { pcIpEditing = false; hideIme() }
                            Box(
                                Modifier.weight(1f).background(Color(0xFF0D0D0D), RoundedCornerShape(6.dp)).padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                BasicTextField(
                                    value = pcIpDraft, onValueChange = { pcIpDraft = it }, singleLine = true,
                                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp, fontFamily = FontFamily.Monospace),
                                    cursorBrush = SolidColor(Color(0xFF0091FF)),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { vm.setPcServerIp(pcIpDraft); pcIpEditing = false; hideIme(); vm.recheckServer(playerVm, onDone = onDataRefresh) }),
                                    modifier = Modifier.fillMaxWidth().focusRequester(pcIpFocus),
                                    decorationBox = { inner ->
                                        if (pcIpDraft.isEmpty()) Text("192.168.x.x", fontSize = 13.sp, color = Color(0xFF444444), fontFamily = FontFamily.Monospace)
                                        inner()
                                    },
                                )
                            }
                            ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_done), Color(0xFF2A2A2A), small = true) { vm.setPcServerIp(pcIpDraft); pcIpEditing = false; hideIme(); vm.recheckServer(playerVm, onDone = onDataRefresh) }
                        } else {
                            // Idle: a plain button. Focus can land here with no IME. OK opens the editor.
                            AmClickBox(
                                onClick = { pcIpEditing = true },
                                shape = RoundedCornerShape(6.dp),
                                containerColor = Color(0xFF0D0D0D), focusedColor = Color(0xFF1E1E1E),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    pcIpDraft.ifEmpty { androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_pc_ip_placeholder) },
                                    fontSize = 13.sp, color = if (pcIpDraft.isEmpty()) Color(0xFF666666) else Color.White,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                )
                            }
                        }
                        if (pcIpDraft.isNotEmpty()) ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_clear), Color(0xFF3A1A1A), small = true) { pcIpDraft = ""; vm.setPcServerIp(""); vm.recheckServer(playerVm, onDone = onDataRefresh) }
                    }
                    if (state.pcServerIp.isNotEmpty())
                        Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_pc_ip_active_fmt, state.pcServerIp), fontSize = 10.sp, color = Color(0xFF6BCB77), fontFamily = FontFamily.Monospace)
                }

                SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_danger_zone))
                ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_reset_app), Color(0xFF4A1414)) { confirmReset = true }
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_reset_sub), fontSize = 10.sp, color = Color(0xFF775555))
                Spacer(Modifier.height(20.dp))
          }

          if (cat == "Logs") {
                // Dedicated Logs pane — the full app + network log, remote-friendly (one scroll area).
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_clear), Color(0xFF2A2A2A), small = true) { vm.clearLogs() }
                    Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.logs_legend), fontSize = 11.sp, color = Color(0xFF777777))
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(560.dp)
                        .background(Color(0xFF0D0D0D), RoundedCornerShape(8.dp)).padding(12.dp),
                    reverseLayout = true,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    items(netLogs.reversed()) { line ->
                        Text(line, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF6C8CD5), lineHeight = 13.sp)
                    }
                    items(state.logs.reversed()) { log ->
                        Text(log.message, fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                            color = when (log.level) {
                                "ERROR" -> Color(0xFFFF6B6B); "WARN" -> Color(0xFFFFD93D)
                                "OK"    -> Color(0xFF6BCB77); else  -> Color(0xFFAAAAAA)
                            }, lineHeight = 13.sp)
                    }
                }
                SectionLabel(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.sec_bug_report))
                BugReportRow(state.webServerUrl)
                Spacer(Modifier.height(20.dp))
          }
        }
      }
    }

    if (confirmReset) {
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(360.dp).background(Color(0xFF1C1C1E), RoundedCornerShape(14.dp)).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_reset_confirm_title), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.dev_reset_confirm_body), fontSize = 12.sp, color = Color(0xFF999999))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_cancel), Color(0xFF2A2A2A)) { confirmReset = false }
                    ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.action_reset), Color(0xFFB22222)) {
                        val am = ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                        am.clearApplicationUserData()
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneServerRow(webServerUrl: String, playerVm: PlayerViewModel) {
    var enabled by remember { mutableStateOf(playerVm.webServerEnabled()) }
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF161618), RoundedCornerShape(10.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.phone_srv_title), fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Text(androidx.compose.ui.res.stringResource(if (enabled) com.applemusicktv.R.string.phone_srv_on else com.applemusicktv.R.string.state_off), fontSize = 10.sp, color = Color(0xFF777777))
            }
            // Toggle to turn the :8080 page on/off (it's on by default).
            AmClickBox(
                onClick = { enabled = !enabled; playerVm.setWebServerEnabled(enabled) },
                shape = RoundedCornerShape(50),
                containerColor = if (enabled) Color(0xFF34C759) else Color(0xFF3A3A3C),
                focusedColor = if (enabled) Color(0xFF4AD866) else Color(0xFF5A5A5C),
            ) {
                Text(androidx.compose.ui.res.stringResource(if (enabled) com.applemusicktv.R.string.state_on else com.applemusicktv.R.string.state_off), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }
        }
        if (enabled && webServerUrl.isNotEmpty()) {
            Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.phone_srv_open_hint), fontSize = 10.sp, color = Color(0xFF777777))
            Text(webServerUrl, fontSize = 15.sp, color = Color(0xFF6BCB77),
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
        } else if (enabled) {
            Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.phone_srv_wifi), fontSize = 10.sp, color = Color(0xFF777777))
        }
    }
}

@Composable
private fun BugReportRow(webServerUrl: String) {
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF161618), RoundedCornerShape(10.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.bug_report_title), fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
        if (webServerUrl.isNotEmpty()) {
            Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.bug_report_open), fontSize = 10.sp, color = Color(0xFF777777))
            Text("$webServerUrl/report", fontSize = 13.sp, color = Color(0xFF6BCB77),
                fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
            Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.bug_report_sub),
                fontSize = 10.sp, color = Color(0xFF777777))
        } else {
            Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.bug_report_wifi), fontSize = 10.sp, color = Color(0xFF777777))
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun UpdatesSection(initialUpdate: UpdateInfo? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var update by remember { mutableStateOf(initialUpdate) }
    // Download state lives in UpdateChecker (process scope) so navigating to another Settings
    // section no longer cancels the download — the UI just re-observes these flows on return.
    val progress by UpdateChecker.downloadProgress.collectAsState()
    val finishedApk by UpdateChecker.downloadedApk.collectAsState()
    val dlFailed by UpdateChecker.downloadFailed.collectAsState()
    var beta by remember { mutableStateOf(com.applemusicktv.util.UpdatePreferences.betaEnabled(ctx)) }

    // Fire OS often RECREATES MainActivity when the unknown-sources settings screen returns, which
    // wipes all Compose state (the old in-memory parked file was lost, forcing a re-check + re-download).
    // Survive that: the downloaded APK already lives at cacheDir/updates/update.apk, and a persisted
    // flag records that an install is waiting on the grant. On resume we re-fire from disk, so
    // recreation costs nothing.
    fun prefs() = ctx.getSharedPreferences("update_state", android.content.Context.MODE_PRIVATE)
    fun cachedApk() = java.io.File(java.io.File(ctx.cacheDir, "updates"), "update.apk")
    fun hasGrant() = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O ||
        ctx.packageManager.canRequestPackageInstalls()

    fun installOrRequestGrant(apk: java.io.File) {
        if (hasGrant()) {
            prefs().edit().putBoolean("pending_install", false).apply()
            UpdateChecker.install(ctx, apk); return
        }
        // Park across a possible recreation: remember we owe an install, keep the APK on disk.
        prefs().edit().putBoolean("pending_install", true).apply()
        status = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.upd_allow_grant)
        val pkgUri = android.net.Uri.parse("package:${ctx.packageName}")
        // The per-app screen isn't always present on Fire OS; fall back to the generic intent rather
        // than throwing ActivityNotFoundException at someone who was only trying to update.
        val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri)
        runCatching { ctx.startActivity(intent) }.onFailure {
            runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) }
        }
    }

    // On resume (including after a full recreation), if an install is owed, the grant is now held, and
    // the downloaded APK is still cached → install it. No re-check, no re-download.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME &&
                prefs().getBoolean("pending_install", false) && hasGrant()) {
                val apk = cachedApk()
                if (apk.exists() && apk.length() > 0) {
                    prefs().edit().putBoolean("pending_install", false).apply()
                    status = null
                    UpdateChecker.install(ctx, apk)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    fun runCheck() {
        if (checking) return
        checking = true; status = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.upd_checking_gh); update = null
        scope.launch {
            val res = UpdateChecker.check(beta)
            checking = false
            res.onSuccess { info ->
                if (info == null) status = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.upd_latest)
                else { update = info; status = null }
            }.onFailure { status = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.upd_check_failed) }
        }
    }

    Column(
        Modifier.fillMaxWidth().background(Color(0xFF161618), RoundedCornerShape(10.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.upd_app_version), fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Text(
                    status ?: "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE} · ${BuildConfig.GIT_SHA})",
                    fontSize = 10.sp, color = Color(0xFF777777), modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (update == null && progress < 0f) {
                ActionBtn(androidx.compose.ui.res.stringResource(if (checking) com.applemusicktv.R.string.upd_checking else com.applemusicktv.R.string.upd_check_btn), Color(0xFF1C1C2E), small = true) { runCheck() }
            }
        }

        // Opt into prerelease builds. Re-checks immediately so the result reflects the channel.
        Toggle(
            label = androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.upd_beta), on = beta,
            sub = androidx.compose.ui.res.stringResource(if (beta) com.applemusicktv.R.string.upd_beta_on else com.applemusicktv.R.string.upd_beta_off),
            onToggle = {
                beta = !beta
                com.applemusicktv.util.UpdatePreferences.setBeta(ctx, beta)
                runCheck()
            },
        )

        // An update is available → show version, notes and a download button.
        update?.let { info ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.upd_available_fmt, info.version), fontSize = 13.sp, color = Color(0xFF6BCB77), fontWeight = FontWeight.SemiBold)
                if (info.notes.isNotEmpty())
                    Text(info.notes.take(400), fontSize = 10.sp, color = Color(0xFF999999), lineHeight = 14.sp)
                // Install when the process-scope download finishes; show an error if it failed. These
                // fire no matter which Settings section was on screen when the download completed.
                LaunchedEffect(finishedApk) {
                    UpdateChecker.consumeDownloaded()?.let { installOrRequestGrant(it) }
                }
                LaunchedEffect(dlFailed) {
                    if (dlFailed) { status = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.upd_dl_failed); update = null; UpdateChecker.downloadFailed.value = false }
                }
                if (progress < 0f) {
                    val mb = if (info.sizeBytes > 0) " · %.1f MB".format(info.sizeBytes / 1024f / 1024f) else ""
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        ActionBtn(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.upd_dl_install) + mb, Color(0xFF14351F)) {
                            UpdateChecker.startDownload(ctx, info)
                        }
                    }
                } else {
                    Text(androidx.compose.ui.res.stringResource(com.applemusicktv.R.string.upd_downloading_fmt, (progress * 100).toInt()), fontSize = 12.sp, color = Color.White)
                    Box(Modifier.fillMaxWidth().height(6.dp).background(Color(0xFF2A2A2C), RoundedCornerShape(50))) {
                        Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).height(6.dp)
                            .background(Color(0xFF0091FF), RoundedCornerShape(50)))
                    }
                }
            }
        }
    }
}

/** Calm / Normal / Strong / Crazy for the beat-reaction multiplier. */
internal fun intensityLabel(f: Float): String = when {
    f < 0.8f -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.int_calm)
    f < 1.5f -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.int_normal)
    f < 2.5f -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.int_strong)
    else     -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.int_crazy)
}

internal fun orbSpeedLabel(f: Float): String = when {
    f < 0.85f -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.speed_slow)
    f < 1.3f  -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.speed_normal)
    else      -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.speed_fast)
}

internal fun cacheLabel(bytes: Long): String = when {
    bytes <= 0L -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.state_off)
    bytes >= 1000L * 1024 * 1024 -> "${bytes / (1000L * 1024 * 1024)} GB"
    else -> "${bytes / (1024 * 1024)} MB"
}

internal fun lyricsScaleLabel(f: Float): String = when {
    f < 1.1f  -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.size_small)
    f < 1.4f  -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.size_normal)
    f < 1.8f  -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.size_large)
    else      -> com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.size_huge)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Stepper(label: String, value: String, sub: String, onDec: () -> Unit, onInc: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF161618), RoundedCornerShape(10.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
            Text(sub, fontSize = 10.sp, color = Color(0xFF777777), modifier = Modifier.padding(top = 2.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StepBtn("−", onDec)
            Text(value, fontSize = 15.sp, color = Color(0xFF0091FF), fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.widthIn(min = 70.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            StepBtn("+", onInc)
        }
    }
}

@Composable
private fun StepBtn(sym: String, onClick: () -> Unit) {
    AmClickBox(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        containerColor = Color(0xFF2A2A2C),
        focusedColor = Color(0xFF0091FF),
        focusedScale = 1.12f,
        modifier = Modifier.size(38.dp),
    ) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Text(sym, fontSize = 20.sp, color = Color.White, fontWeight = FontWeight.Bold)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Toggle(label: String, on: Boolean, sub: String, enabled: Boolean = true, onToggle: () -> Unit) {
    val dim = if (enabled) 1f else 0.4f
    AmClickBox(
        onClick = { if (enabled) onToggle() },
        shape = RoundedCornerShape(10.dp),
        containerColor = Color(0xFF161618),
        focusedColor = Color(0xFF232325),
        focusedScale = 1.02f,
        modifier = Modifier.fillMaxWidth().alpha(dim),
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label, fontSize = 15.sp, color = Color.White, fontWeight = FontWeight.Medium)
                Text(sub, fontSize = 10.sp, color = Color(0xFF777777), modifier = Modifier.padding(top = 2.dp))
            }
            Box(
                Modifier.width(56.dp).height(30.dp)
                    .background(if (on) Color(0xFF0091FF) else Color(0xFF3A3A3C), RoundedCornerShape(50)),
                contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
            ) {
                Box(Modifier.padding(3.dp).size(24.dp).background(Color.White, RoundedCornerShape(50)))
            }
        }
    }
}

/** tvOS-style sidebar category row. Focus-to-select: moving the remote onto it selects it. Selected =
 *  bright white floating card (black text); focused-but-not-selected lifts to a translucent card. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SidebarItem(label: String, selected: Boolean, muted: Boolean = false, selectOnFocus: Boolean = true, onSelect: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    // Category rows select on focus (tvOS behaviour). An ACTION row (e.g. the Developer reveal) must
    // NOT — focusing it would fire its action; it only acts on an explicit OK/click.
    LaunchedEffect(focused) { if (focused && !selected && selectOnFocus) onSelect() }
    val bg = when { selected -> Color.White; focused -> Color(0xFF2A2A2E); else -> Color.Transparent }
    val fg = when { selected -> Color.Black; muted -> Color(0xFF888888); else -> Color(0xFFDDDDDD) }
    // Foundation clickable → touch tap selects; stays focusable so D-pad focus (and select-on-focus) work.
    Box(
        Modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable { onSelect() },
    ) {
        Text(label, fontSize = 15.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg, modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp))
    }
}

@Composable
private fun SectionLabel(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.width(3.dp).height(14.dp).background(Color(0xFF0091FF), RoundedCornerShape(50)))
        Text(text.uppercase(), fontSize = 11.sp, color = Color(0xFF9A9A9A),
            fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
    }
}

@Composable
private fun StatusChip(label: String, ok: Boolean, sub: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(8.dp).background(if (ok) Color(0xFF6BCB77) else Color(0xFFFF6B6B), RoundedCornerShape(50)))
        Column {
            Text(label, fontSize = 13.sp, color = Color(0xFFCCCCCC))
            if (sub != null) Text(sub, fontSize = 10.sp, color = Color(0xFF777777))
        }
    }
}

@Composable
private fun ActionBtn(label: String, color: Color, small: Boolean = false, onClick: () -> Unit) {
    AmClickBox(
        onClick = onClick, shape = RoundedCornerShape(6.dp),
        containerColor = color, focusedColor = color.copy(alpha = 0.7f),
        focusedScale = 1.05f,
        modifier = Modifier.height(if (small) 32.dp else 40.dp),
    ) {
        Box(Modifier.padding(horizontal = if (small) 12.dp else 18.dp), Alignment.Center) {
            Text(label, fontSize = if (small) 11.sp else 13.sp, color = Color.White, fontWeight = FontWeight.Medium)
        }
    }
}
