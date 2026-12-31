package com.xpander.launcher

import android.Manifest
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.PI
import kotlin.math.sin

private const val TRAVEL_DUA_TEXT =
    "الله أكبر، الله أكبر، الله أكبر، سبحان الذي سخر لنا هذا وما كنا له مقرنين، وإنا إلى ربنا لمنقلبون"

private val DiamondAccent = Color(0xFF5CF2FF)
private const val APPWIDGET_HOST_ID = 1024

enum class ThemeMode { AUTO, DAY, NIGHT }

enum class PickerTarget(val prefKey: String, val title: String) {
    NONE("", "كل التطبيقات"),
    MAPS("maps_pkg", "اختر برنامج الخرائط"),
    PHONE("phone_pkg", "اختر برنامج مكالمات / BT Music"),
    MUSIC("music_pkg", "اختر مشغل الموسيقى"),
    ANDROID_AUTO("android_auto_pkg", "اختر برنامج Android Auto")
}

data class AppInfo(
    val label: String,
    val packageName: String,
    val className: String = "",
    val iconBitmap: androidx.compose.ui.graphics.ImageBitmap?
)

@Composable
private fun rememberUiScale(): Float {
    val cfg = LocalConfiguration.current
    return remember(cfg.screenWidthDp, cfg.screenHeightDp) {
        if (cfg.screenWidthDp >= 900 || cfg.screenHeightDp < 600) 1.75f else 1.35f
    }
}

private fun Dp.s(scale: Float): Dp = this * scale
private fun TextUnit.s(scale: Float): TextUnit = this * scale

class MainActivity : ComponentActivity() {

    private lateinit var oilTracker: OilTracker
    private lateinit var audioManager: AudioManager
    private lateinit var appWidgetManager: AppWidgetManager
    private lateinit var appWidgetHost: AppWidgetHost

    private var focusRequest: AudioFocusRequest? = null
    private var duaPlayer: MediaPlayer? = null
    private var gongPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingDuaPlay = false
    private var wasOverspeed = false

    private val speedKmh = mutableIntStateOf(0)
    private val isBraking = mutableStateOf(false)
    private val currentOdometerKm = mutableDoubleStateOf(45500.0)
    private val remainingOilKm = mutableDoubleStateOf(10000.0)
    private val remainingOilPercent = mutableFloatStateOf(1f)
    private var speedManager: LocationSpeedManager? = null

    private val trackTitle = mutableStateOf("Music / Media")
    private val trackArtist = mutableStateOf("Tap + to add widget")
    private val isPlayingMusic = mutableStateOf(false)
    private val trackDurationMs = mutableLongStateOf(240_000L)
    private val trackPositionMs = mutableLongStateOf(0L)

    private val volumePercent = mutableFloatStateOf(0.6f)
    private val isMuted = mutableStateOf(false)
    private val wifiEnabled = mutableStateOf(false)
    private val bluetoothEnabled = mutableStateOf(false)
    private val systemNightSignal = mutableStateOf(false)

    private val musicWidgetId = mutableIntStateOf(AppWidgetManager.INVALID_APPWIDGET_ID)
    private var pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private val pickWidgetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val id = result.data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId) ?: pendingWidgetId
            val info = appWidgetManager.getAppWidgetInfo(id)
            if (info?.configure != null) {
                val cfgIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                    component = info.configure
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                }
                configureWidgetLauncher.launch(cfgIntent)
            } else {
                saveMusicWidgetId(id)
            }
        } else if (pendingWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            appWidgetHost.deleteAppWidgetId(pendingWidgetId)
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    private val configureWidgetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val id = result.data?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId) ?: pendingWidgetId
            saveMusicWidgetId(id)
        } else if (pendingWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            appWidgetHost.deleteAppWidgetId(pendingWidgetId)
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    private fun saveMusicWidgetId(id: Int) {
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val old = musicWidgetId.intValue
        if (old != AppWidgetManager.INVALID_APPWIDGET_ID && old != id) {
            appWidgetHost.deleteAppWidgetId(old)
        }
        musicWidgetId.intValue = id
        getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putInt("music_widget_id", id).apply()
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    }

    private fun launchWidgetPicker() {
        val newId = appWidgetHost.allocateAppWidgetId()
        pendingWidgetId = newId
        val pickIntent = Intent(AppWidgetManager.ACTION_APPWIDGET_PICK).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, newId)
        }
        try {
            pickWidgetLauncher.launch(pickIntent)
        } catch (_: Exception) {
            appWidgetHost.deleteAppWidgetId(newId)
            pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        }
    }

    private val mediaReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val artist = intent.getStringExtra("artist")
            val track = intent.getStringExtra("track")
            if (!track.isNullOrBlank()) trackTitle.value = track
            if (!artist.isNullOrBlank()) trackArtist.value = artist
            if (intent.hasExtra("playing")) {
                val playing = intent.getBooleanExtra("playing", false)
                isPlayingMusic.value = playing
                if (playing) stopTravelDua()
            }
            val dur = intent.getLongExtra("duration", intent.getIntExtra("duration", 0).toLong())
            if (dur > 0) trackDurationMs.longValue = dur
            val pos = intent.getLongExtra("position", intent.getIntExtra("position", 0).toLong())
            if (pos >= 0 && intent.hasExtra("position")) trackPositionMs.longValue = pos
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            speedManager?.start()
        }
        refreshConnectivityState()
    }

    override fun onStart() {
        super.onStart()
        appWidgetHost.startListening()
    }

    override fun onStop() {
        super.onStop()
        appWidgetHost.stopListening()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshHeadlightsNightState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        appWidgetManager = AppWidgetManager.getInstance(this)
        appWidgetHost = AppWidgetHost(this, APPWIDGET_HOST_ID)
        musicWidgetId.intValue = getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getInt("music_widget_id", AppWidgetManager.INVALID_APPWIDGET_ID)

        syncVolumeFromSystem()
        refreshConnectivityState()
        refreshHeadlightsNightState()

        oilTracker = OilTracker(this)
        refreshOilStats()
        initTtsAndPlayDua()
        registerMediaReceivers()
        tryReadActiveMediaSession()

        speedManager = LocationSpeedManager(this) { speed, _, distKm ->
            speedKmh.intValue = speed
            oilTracker.addDistanceKm(distKm)
            refreshOilStats()
        }

        permissionLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )

        setContent {
            val prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
            var showSplash by remember { mutableStateOf(true) }
            var speedLimit by remember { mutableIntStateOf(prefs.getInt("speed_limit", 120)) }

            var mapsPkg by remember { mutableStateOf(prefs.getString(PickerTarget.MAPS.prefKey, "") ?: "") }
            var phonePkg by remember { mutableStateOf(prefs.getString(PickerTarget.PHONE.prefKey, "") ?: "") }
            var musicPkg by remember { mutableStateOf(prefs.getString(PickerTarget.MUSIC.prefKey, "") ?: "") }
            var androidAutoPkg by remember { mutableStateOf(prefs.getString(PickerTarget.ANDROID_AUTO.prefKey, "") ?: "") }

            var showSettingsDialog by remember { mutableStateOf(false) }
            var showAppsDialog by remember { mutableStateOf(false) }
            var showVolumeDialog by remember { mutableStateOf(false) }
            var pickerTarget by remember { mutableStateOf(PickerTarget.NONE) }

            var themeMode by remember {
                mutableStateOf(
                    try {
                        ThemeMode.valueOf(prefs.getString("theme_mode", ThemeMode.AUTO.name) ?: ThemeMode.AUTO.name)
                    } catch (_: Exception) {
                        ThemeMode.AUTO
                    }
                )
            }

            val lightsOn = when (themeMode) {
                ThemeMode.AUTO -> systemNightSignal.value
                ThemeMode.DAY -> false
                ThemeMode.NIGHT -> true
            }

            // فحص الفرامل كل ثانية: لو السرعة نقصت 5 كم/س أو أكتر
            var lastSpeedSample by remember { mutableIntStateOf(speedKmh.intValue) }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(1000)
                    val cur = speedKmh.intValue
                    if (lastSpeedSample - cur >= 5 && cur >= 0) {
                        isBraking.value = true
                    } else {
                        isBraking.value = false
                    }
                    lastSpeedSample = cur
                }
            }

            LaunchedEffect(Unit) {
                while (true) {
                    refreshConnectivityState()
                    refreshHeadlightsNightState()
                    delay(2000)
                }
            }

            LaunchedEffect(isPlayingMusic.value, trackDurationMs.longValue) {
                while (isPlayingMusic.value) {
                    delay(1000)
                    tryReadActiveMediaSession()
                    val next = trackPositionMs.longValue + 1000L
                    trackPositionMs.longValue = if (trackDurationMs.longValue > 0 && next >= trackDurationMs.longValue) 0L else next
                }
            }

            val isOverspeed = speedKmh.intValue > speedLimit
            LaunchedEffect(isOverspeed) {
                if (isOverspeed && !wasOverspeed) {
                    playBmwGong()
                }
                wasOverspeed = isOverspeed
            }

            fun openOrBind(target: PickerTarget, savedPkg: String, fallback: () -> Unit) {
                if (savedPkg.isNotBlank()) {
                    if (!launchAppSafely(this@MainActivity, savedPkg)) {
                        pickerTarget = target
                        showAppsDialog = true
                    }
                } else {
                    fallback()
                }
            }

            AnimatedContent(
                targetState = showSplash,
                transitionSpec = { fadeIn(tween(450)) togetherWith fadeOut(tween(450)) },
                label = "splash"
            ) { splashVisible ->
                if (splashVisible) {
                    WelcomeSplashScreen(
                        durationSeconds = 35,
                        onReplayDua = { playTravelDua() },
                        onFinished = { showSplash = false }
                    )
                } else {
                    XpanderPremiumDashboard(
                        speed = speedKmh.intValue,
                        isBraking = isBraking.value,
                        isOverspeed = isOverspeed,
                        speedLimit = speedLimit,
                        odometerKm = currentOdometerKm.doubleValue.toInt(),
                        remainingOilKm = remainingOilKm.doubleValue.toInt(),
                        remainingOilPercent = remainingOilPercent.floatValue,
                        remainingMonths = oilTracker.getRemainingMonths(),
                        lightsOn = lightsOn,
                        themeMode = themeMode,
                        wifiEnabled = wifiEnabled.value,
                        bluetoothEnabled = bluetoothEnabled.value,
                        volumePercent = volumePercent.floatValue,
                        isMuted = isMuted.value,
                        musicWidgetId = musicWidgetId.intValue,
                        appWidgetHost = appWidgetHost,
                        appWidgetManager = appWidgetManager,
                        trackTitle = trackTitle.value,
                        trackArtist = trackArtist.value,
                        isPlayingMusic = isPlayingMusic.value,
                        trackProgress = if (trackDurationMs.longValue > 0) {
                            (trackPositionMs.longValue.toFloat() / trackDurationMs.longValue.toFloat()).coerceIn(0f, 1f)
                        } else 0f,
                        onAddMusicWidget = { launchWidgetPicker() },
                        onOpenWifiSettings = { openWifiSettings(this@MainActivity) },
                        onOpenBluetoothSettings = { openBluetoothSettings(this@MainActivity) },
                        onAdjustVolumeDelta = { delta -> setVolumeDelta(delta) },
                        onSpeakerClick = { showVolumeDialog = true },
                        onTogglePlayPause = {
                            val nextPlaying = !isPlayingMusic.value
                            if (nextPlaying) stopTravelDua()
                            sendMediaKey(this@MainActivity, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                            isPlayingMusic.value = nextPlaying
                        },
                        onPrevTrack = {
                            stopTravelDua()
                            sendMediaKey(this@MainActivity, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                            trackPositionMs.longValue = 0L
                        },
                        onNextTrack = {
                            stopTravelDua()
                            sendMediaKey(this@MainActivity, KeyEvent.KEYCODE_MEDIA_NEXT)
                            trackPositionMs.longValue = 0L
                        },
                        onPlayDua = { playTravelDua() },
                        onCycleThemeMode = {
                            themeMode = when (themeMode) {
                                ThemeMode.AUTO -> ThemeMode.DAY
                                ThemeMode.DAY -> ThemeMode.NIGHT
                                ThemeMode.NIGHT -> ThemeMode.AUTO
                            }
                            prefs.edit().putString("theme_mode", themeMode.name).apply()
                        },
                        onOpenSettings = { showSettingsDialog = true },
                        onOpenApps = {
                            pickerTarget = PickerTarget.NONE
                            showAppsDialog = true
                        },
                        onOpenMaps = {
                            openOrBind(PickerTarget.MAPS, mapsPkg) {
                                if (!openMapsApp(this@MainActivity)) {
                                    pickerTarget = PickerTarget.MAPS
                                    showAppsDialog = true
                                }
                            }
                        },
                        onBindMaps = {
                            pickerTarget = PickerTarget.MAPS
                            showAppsDialog = true
                        },
                        onOpenPhone = {
                            openOrBind(PickerTarget.PHONE, phonePkg) {
                                pickerTarget = PickerTarget.PHONE
                                showAppsDialog = true
                            }
                        },
                        onBindPhone = {
                            pickerTarget = PickerTarget.PHONE
                            showAppsDialog = true
                        },
                        onOpenMusic = {
                            openOrBind(PickerTarget.MUSIC, musicPkg) {
                                openMusicApp(this@MainActivity) {
                                    pickerTarget = PickerTarget.MUSIC
                                    showAppsDialog = true
                                }
                            }
                        },
                        onBindMusic = {
                            pickerTarget = PickerTarget.MUSIC
                            showAppsDialog = true
                        },
                        onOpenAndroidAuto = {
                            openOrBind(PickerTarget.ANDROID_AUTO, androidAutoPkg) {
                                pickerTarget = PickerTarget.ANDROID_AUTO
                                showAppsDialog = true
                            }
                        },
                        onBindAndroidAuto = {
                            pickerTarget = PickerTarget.ANDROID_AUTO
                            showAppsDialog = true
                        }
                    )
                }
            }

            if (showVolumeDialog) {
                VolumeControlDialog(
                    volumePercent = volumePercent.floatValue,
                    isMuted = isMuted.value,
                    onVolumeChange = { setVolumePercent(it) },
                    onStepVolume = { delta -> setVolumeDelta(delta) },
                    onToggleMute = { toggleMute() },
                    onDismiss = { showVolumeDialog = false }
                )
            }

            if (showAppsDialog) {
                AppsDrawerDialog(
                    isDark = lightsOn,
                    title = pickerTarget.title,
                    onDismiss = { showAppsDialog = false },
                    onAppSelected = { app ->
                        val savedId = if (app.className.isNotBlank()) "${app.packageName}/${app.className}" else app.packageName
                        when (pickerTarget) {
                            PickerTarget.MAPS -> {
                                mapsPkg = savedId
                                prefs.edit().putString(PickerTarget.MAPS.prefKey, savedId).apply()
                            }
                            PickerTarget.PHONE -> {
                                phonePkg = savedId
                                prefs.edit().putString(PickerTarget.PHONE.prefKey, savedId).apply()
                            }
                            PickerTarget.MUSIC -> {
                                musicPkg = savedId
                                prefs.edit().putString(PickerTarget.MUSIC.prefKey, savedId).apply()
                            }
                            PickerTarget.ANDROID_AUTO -> {
                                androidAutoPkg = savedId
                                prefs.edit().putString(PickerTarget.ANDROID_AUTO.prefKey, savedId).apply()
                            }
                            PickerTarget.NONE -> Unit
                        }
                        showAppsDialog = false
                        launchAppSafely(this@MainActivity, savedId)
                    }
                )
            }

            if (showSettingsDialog) {
                FullSettingsDialog(
                    isDark = lightsOn,
                    currentSpeedLimit = speedLimit,
                    currentOdometer = currentOdometerKm.doubleValue.toInt(),
                    currentLastOilKm = oilTracker.lastOilChangeKm.toInt(),
                    currentLastOilDateMs = oilTracker.lastOilChangeDateMs,
                    currentIntervalKm = oilTracker.oilIntervalKm.toInt(),
                    currentMonths = oilTracker.targetMonths,
                    onBindTarget = { target ->
                        showSettingsDialog = false
                        pickerTarget = target
                        showAppsDialog = true
                    },
                    onPickMusicWidget = {
                        showSettingsDialog = false
                        launchWidgetPicker()
                    },
                    onOpenDefaultLauncherSettings = {
                        showSettingsDialog = false
                        openDefaultLauncherSettings(this@MainActivity)
                    },
                    onDismiss = { showSettingsDialog = false },
                    onSave = { newLimit, newOdo, newLastOilKm, newLastOilDateMs, newInterval, newMonths ->
                        speedLimit = newLimit
                        prefs.edit().putInt("speed_limit", newLimit).apply()
                        oilTracker.currentOdometerKm = newOdo.toDouble()
                        oilTracker.oilIntervalKm = newInterval.toDouble()
                        oilTracker.targetMonths = newMonths
                        oilTracker.setLastOilChange(newLastOilKm.toDouble(), newLastOilDateMs)
                        refreshOilStats()
                        showSettingsDialog = false
                    },
                    onResetOil = { newInterval, newMonths ->
                        oilTracker.resetOilChange(newInterval.toDouble(), newMonths)
                        refreshOilStats()
                        showSettingsDialog = false
                    }
                )
            }
        }
    }

    private fun refreshHeadlightsNightState() {
        val uiNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val lowBrightness = try {
            val b = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 200)
            b < 85
        } catch (_: Exception) {
            false
        }
        systemNightSignal.value = uiNight || lowBrightness
    }

    private fun refreshConnectivityState() {
        try {
            val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifiEnabled.value = wifiManager?.isWifiEnabled == true
        } catch (_: Exception) {
            wifiEnabled.value = false
        }
        try {
            val btManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothEnabled.value = btManager?.adapter?.isEnabled == true
        } catch (_: Exception) {
            bluetoothEnabled.value = false
        }
    }

    private fun syncVolumeFromSystem() {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        volumePercent.floatValue = (curVol.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
        isMuted.value = curVol == 0
    }

    private fun setVolumeDelta(delta: Float) {
        val dir = if (delta >= 0f) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        val key = if (delta >= 0f) KeyEvent.KEYCODE_VOLUME_UP else KeyEvent.KEYCODE_VOLUME_DOWN

        val before = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
        val after = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

        if (before == after) {
            audioManager.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, AudioManager.FLAG_SHOW_UI)
        }
        try {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        } catch (_: Exception) { }

        syncVolumeFromSystem()
    }

    private fun setVolumePercent(value: Float) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (value * maxVol).toInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
        volumePercent.floatValue = value.coerceIn(0f, 1f)
        isMuted.value = target == 0
    }

    private fun toggleMute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val nextMute = !isMuted.value
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (nextMute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                AudioManager.FLAG_SHOW_UI
            )
            isMuted.value = nextMute
            if (!nextMute && volumePercent.floatValue == 0f) {
                setVolumePercent(0.4f)
            }
        } else {
            if (isMuted.value) setVolumePercent(0.5f) else setVolumePercent(0f)
        }
    }

    private fun requestAudioFocusForDua() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
    }

    private fun releaseAudioFocusForDua() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }

    private fun tryReadActiveMediaSession() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
                val listenerComponent = ComponentName(this, javaClass)
                val controllers: List<MediaController> = try {
                    msm.getActiveSessions(listenerComponent)
                } catch (_: SecurityException) {
                    emptyList()
                }
                val active = controllers.firstOrNull {
                    it.playbackState?.state == PlaybackState.STATE_PLAYING
                } ?: controllers.firstOrNull()

                if (active != null) {
                    val meta = active.metadata
                    val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
                        ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                    val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                        ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                    val dur = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                    val state = active.playbackState

                    if (!title.isNullOrBlank()) trackTitle.value = title
                    if (!artist.isNullOrBlank()) trackArtist.value = artist
                    if (dur > 0L) trackDurationMs.longValue = dur
                    if (state != null) {
                        val playing = state.state == PlaybackState.STATE_PLAYING
                        isPlayingMusic.value = playing
                        if (playing) stopTravelDua()
                        if (state.position >= 0L) trackPositionMs.longValue = state.position
                    }
                }
            }
        } catch (_: Exception) { }
    }

    private fun registerMediaReceivers() {
        val filter = IntentFilter().apply {
            addAction("com.android.music.metachanged")
            addAction("com.android.music.playstatechanged")
            addAction("com.sec.android.app.music.metachanged")
            addAction("com.samsung.android.app.music.metachanged")
            addAction("com.spotify.music.metadatachanged")
            addAction("com.spotify.music.playbackstatechanged")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(mediaReceiver, filter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(mediaReceiver, filter)
        }
    }

    private fun refreshOilStats() {
        currentOdometerKm.doubleValue = oilTracker.currentOdometerKm
        remainingOilKm.doubleValue = oilTracker.getRemainingKm()
        remainingOilPercent.floatValue = oilTracker.getRemainingPercent()
    }

    private fun initTtsAndPlayDua() {
        pendingDuaPlay = true
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("ar"))
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                if (pendingDuaPlay && duaPlayer == null) {
                    playTravelDua()
                }
            }
        }
        playTravelDua()
    }

    private fun stopTravelDua() {
        pendingDuaPlay = false
        try {
            duaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) { }
        duaPlayer = null
        try { tts?.stop() } catch (_: Exception) { }
        releaseAudioFocusForDua()
    }

    private fun playTravelDua() {
        stopTravelDua()
        requestAudioFocusForDua()
        try {
            val resId = resources.getIdentifier("travel_dua", "raw", packageName)
            if (resId != 0) {
                val mp = MediaPlayer.create(this, resId)
                if (mp != null) {
                    mp.setOnCompletionListener { releaseAudioFocusForDua() }
                    mp.start()
                    duaPlayer = mp
                    return
                }
            }
        } catch (_: Exception) { }

        if (ttsReady) {
            tts?.speak(TRAVEL_DUA_TEXT, TextToSpeech.QUEUE_FLUSH, null, "travel_dua")
        } else {
            pendingDuaPlay = true
        }
    }

    private fun playBmwGong() {
        try {
            gongPlayer?.release()
            val resId = resources.getIdentifier("bmw_gong", "raw", packageName)
            if (resId != 0) {
                val mp = MediaPlayer.create(this, resId)
                if (mp != null) {
                    gongPlayer = mp
                    mp.start()
                    return
                }
            }
        } catch (_: Exception) { }

        try {
            val tg = ToneGenerator(AudioManager.STREAM_ALARM, 100)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 600)
        } catch (_: Exception) { }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(mediaReceiver) } catch (_: Exception) { }
        speedManager?.stop()
        stopTravelDua()
        gongPlayer?.release()
        tts?.shutdown()
    }
}

private fun launchAppSafely(context: Context, savedValue: String): Boolean {
    return try {
        val intent = if (savedValue.contains("/")) {
            val parts = savedValue.split("/")
            Intent(Intent.ACTION_MAIN).apply {
                component = ComponentName(parts[0], parts[1])
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            context.packageManager.getLaunchIntentForPackage(savedValue)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } ?: return false
        }
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

private fun openWifiSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        try { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }
}

private fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        try { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }
}

private fun openDefaultLauncherSettings(context: Context) {
    val homeIntent = Intent(Settings.ACTION_HOME_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    try {
        context.startActivity(homeIntent)
    } catch (_: Exception) {
        try { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
    }
}

private fun sendMediaKey(context: Context, keyCode: Int) {
    try {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    } catch (_: Exception) { }
}

private fun openMapsApp(context: Context): Boolean {
    return try {
        val gm = context.packageManager.getLaunchIntentForPackage("com.google.android.apps.maps")
        if (gm != null) {
            context.startActivity(gm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        }
        val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(mapIntent)
        true
    } catch (_: Exception) {
        false
    }
}

private fun openMusicApp(context: Context, onFallbackDrawer: () -> Unit) {
    val pm = context.packageManager
    val candidates = listOf(
        "com.sec.android.app.music",
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.android.music"
    )
    for (pkg in candidates) {
        if (launchAppSafely(context, pkg)) return
    }
    try {
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_MUSIC)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (intent.resolveActivity(pm) != null) {
            context.startActivity(intent)
            return
        }
    } catch (_: Exception) { }

    try {
        val mediaIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "vnd.android.cursor.dir/audio")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (mediaIntent.resolveActivity(pm) != null) {
            context.startActivity(mediaIntent)
            return
        }
    } catch (_: Exception) { }

    onFallbackDrawer()
}

@Composable
fun AndroidAutoLogoIcon(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val outer = Path().apply {
            moveTo(cx, size.height * 0.12f)
            lineTo(size.width * 0.88f, size.height * 0.84f)
            lineTo(cx, size.height * 0.66f)
            lineTo(size.width * 0.12f, size.height * 0.84f)
            close()
        }
        drawPath(outer, color = tint, style = Stroke(width = size.minDimension * 0.11f, join = StrokeJoin.Round))
        val inner = Path().apply {
            moveTo(cx, size.height * 0.34f)
            lineTo(size.width * 0.67f, size.height * 0.72f)
            lineTo(cx, size.height * 0.61f)
            lineTo(size.width * 0.33f, size.height * 0.72f)
            close()
        }
        drawPath(inner, color = tint)
    }
}

@Composable
fun ZigZagMusicProgress(
    progress: Float,
    isPlaying: Boolean,
    phase: Float,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val midY = h / 2f
        val amp = if (isPlaying) h * 0.38f else h * 0.12f
        val cycles = 7
        val trackPath = Path()
        val activePath = Path()
        val activeEndX = w * progress.coerceIn(0f, 1f)
        val steps = 80
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val x = t * w
            val wave = sin((t * cycles * 2.0 * PI) + (phase * 2.0 * PI)).toFloat()
            val y = midY + wave * amp
            if (i == 0) trackPath.moveTo(x, y) else trackPath.lineTo(x, y)
            if (x <= activeEndX) {
                if (i == 0) activePath.moveTo(x, y) else activePath.lineTo(x, y)
            }
        }
        drawPath(trackPath, color = trackColor, style = Stroke(width = 3f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(activePath, color = color, style = Stroke(width = 4.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
fun VolumeControlDialog(
    volumePercent: Float,
    isMuted: Boolean,
    onVolumeChange: (Float) -> Unit,
    onStepVolume: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onDismiss: () -> Unit
) {
    val s = rememberUiScale()
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF141D28))
                .border(1.dp, Color(0x554CE3FF), RoundedCornerShape(22.dp))
                .padding(20.dp.s(s)),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("مستوى الصوت (TM2313)", color = Color.White, fontSize = 18.sp.s(s), fontWeight = FontWeight.Bold)
                IconButton(onClick = onToggleMute, modifier = Modifier.size(58.dp.s(s))) {
                    Icon(
                        if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                        contentDescription = "Mute",
                        tint = DiamondAccent,
                        modifier = Modifier.size(34.dp.s(s))
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(onClick = { onStepVolume(-0.1f) }) { Text("-", fontSize = 20.sp.s(s)) }
                Slider(
                    value = if (isMuted) 0f else volumePercent,
                    onValueChange = onVolumeChange,
                    valueRange = 0f..1f,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(onClick = { onStepVolume(0.1f) }) { Text("+", fontSize = 20.sp.s(s)) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (isMuted) "Muted" else "${(volumePercent * 100).toInt()}%",
                    color = Color(0xFFB3E5FC),
                    fontSize = 15.sp.s(s)
                )
                TextButton(onClick = onDismiss) { Text("إغلاق", fontSize = 15.sp.s(s)) }
            }
        }
    }
}

@Composable
fun AppsDrawerDialog(
    isDark: Boolean,
    title: String,
    onDismiss: () -> Unit,
    onAppSelected: (AppInfo) -> Unit
) {
    val context = LocalContext.current
    val s = rememberUiScale()
    val apps = remember {
        val pm = context.packageManager
        val categories = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
        val resolvedMap = LinkedHashMap<String, AppInfo>()

        for (cat in categories) {
            val intent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(cat) }
            val list = try { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) } catch (_: Exception) { emptyList() }
            for (info in list) {
                val pkg = info.activityInfo.packageName
                val cls = info.activityInfo.name
                val key = "$pkg/$cls"
                if (resolvedMap.containsKey(key)) continue
                val bmp = try { info.loadIcon(pm).toBitmap(width = 128, height = 128).asImageBitmap() } catch (_: Exception) { null }
                resolvedMap[key] = AppInfo(info.loadLabel(pm).toString(), pkg, cls, bmp)
            }
        }

        // إظهار BT Music / Bluetooth / Music لو مش متسجل في LAUNCHER
        try {
            val keywords = listOf("btmusic", "bt_music", "bt music", "bluetooth", "music", "a2dp")
            for (appInfo in pm.getInstalledApplications(PackageManager.MATCH_ALL)) {
                val pkg = appInfo.packageName
                if (resolvedMap.keys.any { it.startsWith("$pkg/") || it == pkg }) continue
                val label = pm.getApplicationLabel(appInfo).toString()
                val lower = (label + " " + pkg).lowercase()
                if (keywords.any { lower.contains(it) } && pm.getLaunchIntentForPackage(pkg) != null) {
                    val bmp = try { appInfo.loadIcon(pm).toBitmap(width = 128, height = 128).asImageBitmap() } catch (_: Exception) { null }
                    resolvedMap[pkg] = AppInfo(label, pkg, "", bmp)
                }
            }
        } catch (_: Exception) { }

        resolvedMap.values.sortedBy { it.label.lowercase() }
    }

    val bg = if (isDark) Color(0xEE0B1624) else Color(0xF2F3F7FB)
    val textColor = if (isDark) Color.White else Color(0xFF0B2239)

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.88f)
                .clip(RoundedCornerShape(22.dp))
                .background(bg)
                .border(1.dp, Color(0x555CF2FF), RoundedCornerShape(22.dp))
                .padding(18.dp.s(s))
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("$title (${apps.size})", color = textColor, fontSize = 20.sp.s(s), fontWeight = FontWeight.Bold)
                IconButton(onClick = onDismiss, modifier = Modifier.size(58.dp.s(s))) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = textColor, modifier = Modifier.size(34.dp.s(s)))
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 132.dp.s(s)),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(apps, key = { "${it.packageName}/${it.className}" }) { app ->
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onAppSelected(app) }
                            .padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (app.iconBitmap != null) {
                            Image(bitmap = app.iconBitmap, contentDescription = app.label, modifier = Modifier.size(76.dp.s(s)))
                        } else {
                            Icon(Icons.Default.Apps, contentDescription = null, tint = textColor, modifier = Modifier.size(76.dp.s(s)))
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = app.label,
                            color = textColor,
                            fontSize = 15.sp.s(s),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LiveMapPreviewCard(
    accentColor: Color,
    primaryText: Color,
    secondaryText: Color,
    glassBg: Color,
    glassBorder: Color,
    odometerKm: Int,
    onOpenFullMaps: () -> Unit,
    modifier: Modifier = Modifier
) {
    val s = rememberUiScale()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(glassBg)
            .border(1.dp, glassBorder, RoundedCornerShape(18.dp))
            .clickable { onOpenFullMaps() }
            .padding(14.dp.s(s)),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier
                        .size(44.dp.s(s))
                        .background(accentColor.copy(alpha = 0.20f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Navigation, contentDescription = null, tint = accentColor, modifier = Modifier.size(26.dp.s(s)))
                }
                Column {
                    Text("Google Maps", color = primaryText, fontSize = 16.sp.s(s), fontWeight = FontWeight.Bold)
                    Text("اضغط لفتح الملاحة", color = secondaryText, fontSize = 12.sp.s(s))
                }
            }
            FilledTonalButton(
                onClick = onOpenFullMaps,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text("فتح", fontSize = 13.sp.s(s), fontWeight = FontWeight.Bold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Navigation", color = accentColor, fontSize = 12.sp.s(s), fontWeight = FontWeight.SemiBold)
            Text("ODO: $odometerKm km", color = secondaryText, fontSize = 12.sp.s(s), fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun WelcomeSplashScreen(
    durationSeconds: Int,
    onReplayDua: () -> Unit,
    onFinished: () -> Unit
) {
    val s = rememberUiScale()
    var secondsLeft by remember { mutableIntStateOf(durationSeconds) }
    val progress = ((durationSeconds - secondsLeft).toFloat() / durationSeconds.coerceAtLeast(1)).coerceIn(0f, 1f)

    LaunchedEffect(Unit) {
        while (secondsLeft > 0) {
            delay(1000)
            secondsLeft--
        }
        onFinished()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF070E16), Color(0xFF102030), Color(0xFF04080D)),
                    start = Offset(0f, 0f),
                    end = Offset(1200f, 800f)
                )
            )
            .clickable { onFinished() }
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center).offset(y = (-24).dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Canvas(modifier = Modifier.size(width = 210.dp.s(s), height = 165.dp.s(s))) {
                val cx = size.width / 2f
                val cy = size.height * 0.60f
                val h = size.height * 0.48f
                val w = size.width * 0.22f
                val topDiamond = Path().apply {
                    moveTo(cx, cy - h * 1.15f); lineTo(cx + w, cy - h * 0.55f); lineTo(cx, cy); lineTo(cx - w, cy - h * 0.55f); close()
                }
                val rightDiamond = Path().apply {
                    moveTo(cx, cy); lineTo(cx + w * 1.15f, cy); lineTo(cx + w * 2.15f, cy + h * 0.62f); lineTo(cx + w, cy + h * 0.62f); close()
                }
                val leftDiamond = Path().apply {
                    moveTo(cx, cy); lineTo(cx - w * 1.15f, cy); lineTo(cx - w * 2.15f, cy + h * 0.62f); lineTo(cx - w, cy + h * 0.62f); close()
                }
                val metal = Brush.linearGradient(listOf(Color.White, Color(0xFF9FB2C4), Color(0xFFF3F8FC)))
                drawPath(topDiamond, metal); drawPath(rightDiamond, metal); drawPath(leftDiamond, metal)
            }
            Text("MITSUBISHI MOTORS", color = Color.White, fontSize = 28.sp.s(s), fontWeight = FontWeight.ExtraBold, letterSpacing = 2.6.sp)
            Spacer(modifier = Modifier.height(10.dp))
            Text("Welcome, Dr. Ahmed", color = Color(0xFFB5F6FF), fontSize = 34.sp.s(s), fontWeight = FontWeight.Bold)
            Text("مرحباً د. أحمد", color = Color.White, fontSize = 30.sp.s(s), fontWeight = FontWeight.Bold)
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xE60A121C))
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.clickable { onReplayDua() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text("جاري تشغيل دعاء السفر...", color = Color.White, fontSize = 14.sp.s(s), fontWeight = FontWeight.SemiBold)
                        Text("Playing Travel Dua... (${secondsLeft}s)", color = Color(0xFFB3E5FC), fontSize = 12.sp.s(s))
                    }
                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = DiamondAccent, modifier = Modifier.size(34.dp.s(s)))
                }
                Text(
                    text = TRAVEL_DUA_TEXT,
                    color = Color(0xFFFFE6B8),
                    fontSize = 16.sp.s(s),
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = DiamondAccent,
                trackColor = Color(0x22FFFFFF)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun XpanderPremiumDashboard(
    speed: Int,
    isBraking: Boolean,
    isOverspeed: Boolean,
    speedLimit: Int,
    odometerKm: Int,
    remainingOilKm: Int,
    remainingOilPercent: Float,
    remainingMonths: Int,
    lightsOn: Boolean,
    themeMode: ThemeMode,
    wifiEnabled: Boolean,
    bluetoothEnabled: Boolean,
    volumePercent: Float,
    isMuted: Boolean,
    musicWidgetId: Int,
    appWidgetHost: AppWidgetHost,
    appWidgetManager: AppWidgetManager,
    trackTitle: String,
    trackArtist: String,
    isPlayingMusic: Boolean,
    trackProgress: Float,
    onAddMusicWidget: () -> Unit,
    onOpenWifiSettings: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onAdjustVolumeDelta: (Float) -> Unit,
    onSpeakerClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
    onPlayDua: () -> Unit,
    onCycleThemeMode: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenMaps: () -> Unit,
    onBindMaps: () -> Unit,
    onOpenPhone: () -> Unit,
    onBindPhone: () -> Unit,
    onOpenMusic: () -> Unit,
    onBindMusic: () -> Unit,
    onOpenAndroidAuto: () -> Unit,
    onBindAndroidAuto: () -> Unit
) {
    val s = rememberUiScale()
    var currentTime by remember { mutableStateOf("08:00 PM") }
    var currentDate by remember { mutableStateOf("SAT, 26 DEC") }
    var showVolumeBadge by remember { mutableStateOf(false) }
    var dragAccum by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(showVolumeBadge, volumePercent, isMuted) {
        if (showVolumeBadge) {
            delay(1300)
            showVolumeBadge = false
        }
    }

    LaunchedEffect(Unit) {
        val timeFmt = SimpleDateFormat("hh:mm a", Locale.ENGLISH)
        val dateFmt = SimpleDateFormat("EEE, dd MMM", Locale.ENGLISH)
        while (true) {
            val now = Date()
            currentTime = timeFmt.format(now)
            currentDate = dateFmt.format(now).uppercase()
            delay(1000)
        }
    }

    val context = LocalContext.current
    val drawableName = when {
        speed == 0 && lightsOn -> "xpander_parked_on"
        speed == 0 -> "xpander_parked_off"
        isBraking -> "xpander_drive_brake"
        lightsOn -> "xpander_drive_on"
        else -> "xpander_drive_off"
    }
    val imageResId = remember(drawableName) { context.resources.getIdentifier(drawableName, "drawable", context.packageName) }

    val isDark = lightsOn
    val bgTop = if (isDark) Color(0xFF0E2B44) else Color(0xFFEAF3FA)
    val bgBottom = if (isDark) Color(0xFF050B12) else Color(0xFFCCE0F0)
    val glassBg = if (isDark) Color(0x2E0D1F33) else Color(0xC8FFFFFF)
    val glassBorder = if (isDark) Color(0x5580D8FF) else Color(0x99FFFFFF)
    val primaryText = if (isDark) Color.White else Color(0xFF0B2239)
    val secondaryText = if (isDark) Color(0xFFB3E5FC) else Color(0xFF3A5A78)
    val accentColor = if (isDark) DiamondAccent else Color(0xFF0077B6)
    val iconMuted = if (isDark) Color(0x7790A4AE) else Color(0x77546E7A)
    val trackColor = if (isDark) Color(0x33FFFFFF) else Color(0x220B2239)

    val infiniteTransition = rememberInfiniteTransition(label = "anim")
    val zigZagPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
        label = "zigzag"
    )
    val roadOffset by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween((1600 / (1 + speed / 25f)).toInt().coerceIn(220, 1600), easing = LinearEasing), RepeatMode.Restart),
        label = "road"
    )
    val flashAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(350, easing = LinearEasing), RepeatMode.Reverse),
        label = "flash"
    )
    val speedColor = if (isOverspeed) Color(0xFFFF3B30).copy(alpha = flashAlpha) else accentColor
    val mediaPagerState = rememberPagerState(pageCount = { 2 })

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.radialGradient(listOf(bgTop, bgBottom), Offset(900f, 350f), 1050f))
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(accentColor.copy(alpha = 0.22f))
                            .border(1.dp, glassBorder, RoundedCornerShape(24.dp))
                            .clickable { onPlayDua() }
                            .padding(horizontal = 14.dp.s(s), vertical = 8.dp.s(s)),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = accentColor, modifier = Modifier.size(24.dp.s(s)))
                        Text("دعاء السفر", color = primaryText, fontSize = 14.sp.s(s), fontWeight = FontWeight.Bold)
                    }
                    IconButton(onClick = onOpenWifiSettings, modifier = Modifier.size(58.dp.s(s))) {
                        Icon(Icons.Default.Wifi, contentDescription = "Wi-Fi", tint = if (wifiEnabled) DiamondAccent else iconMuted, modifier = Modifier.size(34.dp.s(s)))
                    }
                    IconButton(onClick = onOpenBluetoothSettings, modifier = Modifier.size(58.dp.s(s))) {
                        Icon(Icons.Default.Bluetooth, contentDescription = "Bluetooth", tint = if (bluetoothEnabled) DiamondAccent else iconMuted, modifier = Modifier.size(34.dp.s(s)))
                    }
                }

                Box(
                    modifier = Modifier
                        .background(glassBg, RoundedCornerShape(20.dp))
                        .border(1.dp, glassBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 22.dp, vertical = 6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(currentTime, color = primaryText, fontSize = 24.sp.s(s), fontWeight = FontWeight.Bold)
                        Text(currentDate, color = secondaryText, fontSize = 12.sp.s(s))
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("XPANDER", color = primaryText, fontSize = 16.sp.s(s), fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                    IconButton(onClick = onSpeakerClick, modifier = Modifier.size(58.dp.s(s))) {
                        Icon(
                            if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                            contentDescription = "Speaker",
                            tint = if (isMuted) Color(0xFFFF3B30) else DiamondAccent,
                            modifier = Modifier.size(34.dp.s(s))
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(0.40f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LiveMapPreviewCard(
                        accentColor = accentColor,
                        primaryText = primaryText,
                        secondaryText = secondaryText,
                        glassBg = glassBg,
                        glassBorder = glassBorder,
                        odometerKm = odometerKm,
                        onOpenFullMaps = onOpenMaps,
                        modifier = Modifier.weight(0.75f)
                    )

                    Box(
                        modifier = Modifier
                            .weight(1.25f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(18.dp))
                    ) {
                        VerticalPager(
                            state = mediaPagerState,
                            modifier = Modifier.fillMaxSize()
                        ) { page ->
                            val isBtPage = page == 1
                            if (!isBtPage && musicWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                                val widgetInfo = remember(musicWidgetId) { appWidgetManager.getAppWidgetInfo(musicWidgetId) }
                                if (widgetInfo != null) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .combinedClickable(
                                                onClick = {},
                                                onLongClick = onAddMusicWidget
                                            )
                                    ) {
                                        AndroidView(
                                            factory = { ctx ->
                                                appWidgetHost.createView(ctx, musicWidgetId, widgetInfo).apply {
                                                    setAppWidget(musicWidgetId, widgetInfo)
                                                }
                                            },
                                            modifier = Modifier.fillMaxSize().padding(6.dp)
                                        )
                                    }
                                } else {
                                    Box(
                                        modifier = Modifier.fillMaxSize().clickable { onAddMusicWidget() },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(Icons.Default.AddCircleOutline, contentDescription = "Add Widget", tint = accentColor, modifier = Modifier.size(48.dp.s(s)))
                                            Spacer(modifier = Modifier.height(6.dp))
                                            Text("إضافة ويدجت الموسيقى (+)", color = primaryText, fontSize = 14.sp.s(s), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            } else if (!isBtPage) {
                                Box(
                                    modifier = Modifier.fillMaxSize().clickable { onAddMusicWidget() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(Icons.Default.AddCircleOutline, contentDescription = "Add Widget", tint = accentColor, modifier = Modifier.size(50.dp.s(s)))
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text("اضغط + لاختيار ويدجت برنامج", color = primaryText, fontSize = 14.sp.s(s), fontWeight = FontWeight.Bold)
                                        Text("أو اسحب لفوق لـ BT Music", color = secondaryText, fontSize = 11.sp.s(s))
                                    }
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .combinedClickable(
                                            onClick = onOpenPhone,
                                            onLongClick = onBindPhone
                                        )
                                        .padding(12.dp.s(s)),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp.s(s))
                                                .background(Color(0xFF2196F3).copy(alpha = 0.22f), RoundedCornerShape(10.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Default.BluetoothAudio,
                                                contentDescription = null,
                                                tint = Color(0xFF4FC3F7),
                                                modifier = Modifier.size(26.dp.s(s))
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("BT Music", color = primaryText, fontSize = 15.sp.s(s), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text("اضغط طويل لربط البرنامج", color = secondaryText, fontSize = 12.sp.s(s), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }

                                    ZigZagMusicProgress(
                                        progress = trackProgress,
                                        isPlaying = isPlayingMusic,
                                        phase = zigZagPhase,
                                        color = Color(0xFF4FC3F7),
                                        trackColor = trackColor,
                                        modifier = Modifier.fillMaxWidth().height(18.dp.s(s))
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(onClick = onPrevTrack, modifier = Modifier.size(50.dp.s(s))) {
                                            Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = primaryText, modifier = Modifier.size(30.dp.s(s)))
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(50.dp.s(s))
                                                .clip(CircleShape)
                                                .background(Color(0xFF4FC3F7))
                                                .clickable { onTogglePlayPause() },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                if (isPlayingMusic) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                contentDescription = "Play/Pause",
                                                tint = Color.Black,
                                                modifier = Modifier.size(30.dp.s(s))
                                            )
                                        }
                                        IconButton(onClick = onNextTrack, modifier = Modifier.size(50.dp.s(s))) {
                                            Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = primaryText, modifier = Modifier.size(30.dp.s(s)))
                                        }
                                    }
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            repeat(2) { i ->
                                Box(
                                    modifier = Modifier
                                        .size(width = 4.dp, height = if (mediaPagerState.currentPage == i) 14.dp else 6.dp)
                                        .clip(CircleShape)
                                        .background(if (mediaPagerState.currentPage == i) accentColor else secondaryText.copy(alpha = 0.4f))
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(0.60f).fillMaxHeight()) {
                    Column(modifier = Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .background(glassBg, RoundedCornerShape(16.dp))
                                .border(1.dp, if (isOverspeed) Color(0xFFFF3B30).copy(alpha = flashAlpha) else glassBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 24.dp, vertical = 4.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("$speed", color = speedColor, fontSize = 46.sp.s(s), fontWeight = FontWeight.ExtraBold)
                                Text("km/h", color = secondaryText, fontSize = 13.sp.s(s))
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (isOverspeed) Color(0xCCFF3B30) else glassBg)
                            .border(1.dp, if (isOverspeed) Color(0xFFFF3B30) else glassBorder, RoundedCornerShape(14.dp))
                            .clickable { onOpenSettings() }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text("Alert: $speedLimit km/h", color = if (isOverspeed) Color.White else primaryText, fontSize = 13.sp.s(s), fontWeight = FontWeight.SemiBold)
                    }

                    // الطريق المتحرك تحت العربية
                    Canvas(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth(0.92f)
                            .fillMaxHeight(0.38f)
                            .offset(y = (-8).dp)
                    ) {
                        val w = size.width
                        val h = size.height
                        val topLeft = Offset(w * 0.30f, 0f)
                        val topRight = Offset(w * 0.70f, 0f)
                        val botLeft = Offset(w * 0.02f, h)
                        val botRight = Offset(w * 0.98f, h)

                        val roadPath = Path().apply {
                            moveTo(topLeft.x, topLeft.y)
                            lineTo(topRight.x, topRight.y)
                            lineTo(botRight.x, botRight.y)
                            lineTo(botLeft.x, botLeft.y)
                            close()
                        }
                        drawPath(roadPath, color = if (isDark) Color(0x55122638) else Color(0x448EAEC4))

                        val laneColor = accentColor.copy(alpha = if (speed > 0) 0.75f else 0.35f)
                        drawLine(laneColor, topLeft, botLeft, strokeWidth = 5f)
                        drawLine(laneColor, topRight, botRight, strokeWidth = 5f)

                        val phase = if (speed > 0) roadOffset else 0f
                        for (i in 0..4) {
                            val t0 = ((i / 5f) + phase) % 1f
                            val t1 = (t0 + 0.11f).coerceAtMost(1f)
                            drawLine(
                                color = if (isDark) Color(0xAAFFFFFF) else Color(0xAA0B2239),
                                start = Offset(w * 0.5f, h * t0),
                                end = Offset(w * 0.5f, h * t1),
                                strokeWidth = 4f + t0 * 4f,
                                cap = StrokeCap.Round
                            )
                        }
                    }

                    if (imageResId != 0) {
                        Image(
                            painter = painterResource(id = imageResId),
                            contentDescription = "Xpander",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .fillMaxWidth(0.95f)
                                .fillMaxHeight(0.74f)
                                .offset(y = 20.dp)
                                .pointerInput(Unit) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { dragAccum = 0f; showVolumeBadge = true },
                                        onHorizontalDrag = { _, dragAmount ->
                                            dragAccum += dragAmount
                                            if (dragAccum > 26f) {
                                                onAdjustVolumeDelta(0.08f)
                                                dragAccum = 0f
                                                showVolumeBadge = true
                                            } else if (dragAccum < -26f) {
                                                onAdjustVolumeDelta(-0.08f)
                                                dragAccum = 0f
                                                showVolumeBadge = true
                                            }
                                        }
                                    )
                                }
                        )
                    }

                    if (showVolumeBadge) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .offset(y = (-68).dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xE60A1624))
                                .border(1.dp, DiamondAccent, RoundedCornerShape(14.dp))
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, contentDescription = null, tint = DiamondAccent)
                            Text(if (isMuted) "Muted" else "VOL ${(volumePercent * 100).toInt()}%", color = Color.White, fontSize = 15.sp.s(s), fontWeight = FontWeight.Bold)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .width(230.dp.s(s)),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // خانة عداد المسافة التلقائي (GPS) فوق كارت الزيت
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(glassBg)
                                .border(1.dp, glassBorder, RoundedCornerShape(12.dp))
                                .clickable { onOpenSettings() }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("ODO", color = accentColor, fontSize = 11.sp.s(s), fontWeight = FontWeight.Bold)
                            Text("$odometerKm km", color = primaryText, fontSize = 14.sp.s(s), fontWeight = FontWeight.ExtraBold)
                        }

                        // كارت OIL SERVICE كما هو بدون أي تغيير
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(glassBg)
                                .border(1.dp, glassBorder, RoundedCornerShape(16.dp))
                                .clickable { onOpenSettings() }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("OIL SERVICE", color = accentColor, fontSize = 11.sp.s(s), fontWeight = FontWeight.Bold)
                                Text("${(remainingOilPercent * 100).toInt()}%", color = primaryText, fontSize = 11.sp.s(s), fontWeight = FontWeight.Bold)
                            }
                            Text("باقي: $remainingOilKm كم | $remainingMonths شهور", color = primaryText, fontSize = 13.sp.s(s), fontWeight = FontWeight.Bold)
                            Spacer(modifier = Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { remainingOilPercent },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                                color = if (remainingOilPercent < 0.2f) Color(0xFFFF3B30) else accentColor,
                                trackColor = trackColor
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(glassBg, RoundedCornerShape(22.dp))
                    .border(1.dp, glassBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(68.dp.s(s))
                        .clip(CircleShape)
                        .combinedClickable(onClick = onOpenMaps, onLongClick = onBindMaps),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Navigation, contentDescription = "Maps", tint = accentColor, modifier = Modifier.size(40.dp.s(s)))
                }

                Box(
                    modifier = Modifier
                        .size(68.dp.s(s))
                        .clip(CircleShape)
                        .combinedClickable(onClick = onOpenPhone, onLongClick = onBindPhone),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.PhoneInTalk, contentDescription = "Bluetooth Phone", tint = Color(0xFF00C853), modifier = Modifier.size(40.dp.s(s)))
                }

                Box(
                    modifier = Modifier
                        .size(68.dp.s(s))
                        .clip(CircleShape)
                        .combinedClickable(onClick = onOpenAndroidAuto, onLongClick = onBindAndroidAuto),
                    contentAlignment = Alignment.Center
                ) {
                    AndroidAutoLogoIcon(tint = accentColor, modifier = Modifier.size(38.dp.s(s)))
                }

                FilledTonalButton(onClick = onCycleThemeMode, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    Icon(if (lightsOn) Icons.Default.DarkMode else Icons.Default.LightMode, contentDescription = null, modifier = Modifier.size(26.dp.s(s)))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        when (themeMode) {
                            ThemeMode.AUTO -> "AUTO"
                            ThemeMode.DAY -> "DAY"
                            ThemeMode.NIGHT -> "NIGHT"
                        },
                        fontSize = 13.sp.s(s),
                        fontWeight = FontWeight.Bold
                    )
                }

                IconButton(onClick = onOpenSettings, modifier = Modifier.size(68.dp.s(s))) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = primaryText, modifier = Modifier.size(40.dp.s(s)))
                }

                IconButton(onClick = onOpenApps, modifier = Modifier.size(68.dp.s(s))) {
                    Icon(Icons.Default.Apps, contentDescription = "Apps", tint = primaryText, modifier = Modifier.size(40.dp.s(s)))
                }
            }
        }
    }
}

@Composable
fun FullSettingsDialog(
    isDark: Boolean,
    currentSpeedLimit: Int,
    currentOdometer: Int,
    currentLastOilKm: Int,
    currentLastOilDateMs: Long,
    currentIntervalKm: Int,
    currentMonths: Int,
    onBindTarget: (PickerTarget) -> Unit,
    onPickMusicWidget: () -> Unit,
    onOpenDefaultLauncherSettings: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (speedLimit: Int, odometer: Int, lastOilKm: Int, lastOilDateMs: Long, intervalKm: Int, months: Int) -> Unit,
    onResetOil: (intervalKm: Int, months: Int) -> Unit
) {
    val s = rememberUiScale()
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH) }

    val dialogBg = if (isDark) Color(0xFF101B27) else Color(0xFFF6FAFD)
    val dialogBorder = if (isDark) Color(0x665CF2FF) else Color(0x660077B6)
    val primaryText = if (isDark) Color.White else Color(0xFF0B2239)
    val secondaryText = if (isDark) Color(0xFFB3E5FC) else Color(0xFF315270)
    val accentColor = if (isDark) DiamondAccent else Color(0xFF0077B6)

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = primaryText,
        unfocusedTextColor = primaryText,
        focusedLabelColor = accentColor,
        unfocusedLabelColor = secondaryText,
        focusedBorderColor = accentColor,
        unfocusedBorderColor = secondaryText.copy(alpha = 0.6f),
        cursorColor = accentColor
    )

    var speedLimit by remember { mutableFloatStateOf(currentSpeedLimit.toFloat()) }
    var odoInput by remember { mutableStateOf(currentOdometer.toString()) }
    var lastOilKmInput by remember { mutableStateOf(currentLastOilKm.toString()) }
    var lastOilDateInput by remember { mutableStateOf(dateFmt.format(Date(currentLastOilDateMs))) }
    var intervalInput by remember { mutableStateOf(currentIntervalKm.toString()) }
    var monthsInput by remember { mutableStateOf(currentMonths.toString()) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.84f)
                .fillMaxHeight(0.90f)
                .clip(RoundedCornerShape(22.dp))
                .background(dialogBg)
                .border(1.5.dp, dialogBorder, RoundedCornerShape(22.dp))
                .padding(20.dp.s(s))
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("إعدادات الشاشة وربط الأزرار", color = primaryText, fontSize = 20.sp.s(s), fontWeight = FontWeight.Bold)
            Text("Speed Limit Alert: ${speedLimit.toInt()} km/h", color = accentColor, fontSize = 15.sp.s(s), fontWeight = FontWeight.Bold)
            Slider(value = speedLimit, onValueChange = { speedLimit = it }, valueRange = 40f..180f)

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = odoInput, onValueChange = { odoInput = it.filter { c -> c.isDigit() } }, label = { Text("العداد الحالي كم") }, colors = fieldColors, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = intervalInput, onValueChange = { intervalInput = it.filter { c -> c.isDigit() } }, label = { Text("صلاحية الزيت كم") }, colors = fieldColors, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = monthsInput, onValueChange = { monthsInput = it.filter { c -> c.isDigit() } }, label = { Text("الشهور") }, colors = fieldColors, singleLine = true, modifier = Modifier.weight(1f))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = lastOilKmInput, onValueChange = { lastOilKmInput = it.filter { c -> c.isDigit() } }, label = { Text("آخر غيار زيت (كم)") }, colors = fieldColors, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = lastOilDateInput, onValueChange = { lastOilDateInput = it }, label = { Text("تاريخ آخر غيار (yyyy-MM-dd)") }, colors = fieldColors, singleLine = true, modifier = Modifier.weight(1f))
            }

            Text("ربط الأزرار بالبرامج الأصلية في الشاشة:", color = secondaryText, fontSize = 14.sp.s(s), fontWeight = FontWeight.SemiBold)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onBindTarget(PickerTarget.PHONE) }, modifier = Modifier.weight(1f)) {
                    Text("ربط البلوتوث", color = primaryText, fontSize = 13.sp.s(s))
                }
                OutlinedButton(onClick = onPickMusicWidget, modifier = Modifier.weight(1f)) {
                    Text("اختيار ويدجت الموسيقى", color = primaryText, fontSize = 13.sp.s(s))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onBindTarget(PickerTarget.MAPS) }, modifier = Modifier.weight(1f)) {
                    Text("ربط الخرائط", color = primaryText, fontSize = 13.sp.s(s))
                }
                OutlinedButton(onClick = { onBindTarget(PickerTarget.ANDROID_AUTO) }, modifier = Modifier.weight(1f)) {
                    Text("ربط Android Auto", color = primaryText, fontSize = 13.sp.s(s))
                }
            }

            OutlinedButton(onClick = onOpenDefaultLauncherSettings, modifier = Modifier.fillMaxWidth()) {
                Text("تعيين كـ Launcher افتراضي", color = primaryText, fontSize = 14.sp.s(s))
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { onResetOil(intervalInput.toIntOrNull() ?: currentIntervalKm, monthsInput.toIntOrNull() ?: currentMonths) }) { Text("تم غيار الزيت", color = accentColor) }
                TextButton(onClick = onDismiss) { Text("إلغاء", color = secondaryText) }
                Button(onClick = {
                    val parsedDateMs = try {
                        dateFmt.parse(lastOilDateInput.trim())?.time ?: currentLastOilDateMs
                    } catch (_: Exception) {
                        currentLastOilDateMs
                    }
                    onSave(
                        speedLimit.toInt(),
                        odoInput.toIntOrNull() ?: currentOdometer,
                        lastOilKmInput.toIntOrNull() ?: currentLastOilKm,
                        parsedDateMs,
                        intervalInput.toIntOrNull() ?: currentIntervalKm,
                        monthsInput.toIntOrNull() ?: currentMonths
                    )
                }) { Text("حفظ") }
            }
        }
    }
}
