package com.xpander.launcher

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaPlayer
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

data class AppInfo(
    val label: String,
    val packageName: String,
    val iconBitmap: androidx.compose.ui.graphics.ImageBitmap?
)

class MainActivity : ComponentActivity() {

    private lateinit var oilTracker: OilTracker
    private lateinit var audioManager: AudioManager
    private var duaPlayer: MediaPlayer? = null
    private var gongPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wasOverspeed = false

    private val speedKmh = mutableIntStateOf(0)
    private val isBraking = mutableStateOf(false)
    private val currentOdometerKm = mutableDoubleStateOf(45500.0)
    private val remainingOilKm = mutableDoubleStateOf(10000.0)
    private val remainingOilPercent = mutableFloatStateOf(1f)
    private var speedManager: LocationSpeedManager? = null

    private val trackTitle = mutableStateOf("Samsung Music / Media")
    private val trackArtist = mutableStateOf("Tap to open player")
    private val isPlayingMusic = mutableStateOf(false)
    private val trackDurationMs = mutableLongStateOf(240_000L)
    private val trackPositionMs = mutableLongStateOf(0L)

    private val volumePercent = mutableFloatStateOf(0.6f)
    private val isMuted = mutableStateOf(false)
    private val wifiEnabled = mutableStateOf(false)
    private val bluetoothEnabled = mutableStateOf(false)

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        syncVolumeFromSystem()
        refreshConnectivityState()

        oilTracker = OilTracker(this)
        refreshOilStats()
        initTtsAndPlayDua()
        registerMediaReceivers()
        tryReadActiveMediaSession()

        speedManager = LocationSpeedManager(this) { speed, braking, distKm ->
            speedKmh.intValue = speed
            isBraking.value = braking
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
            var androidAutoPkg by remember { mutableStateOf(prefs.getString("android_auto_pkg", "") ?: "") }
            var showSettingsDialog by remember { mutableStateOf(false) }
            var showAppsDialog by remember { mutableStateOf(false) }
            var showVolumeDialog by remember { mutableStateOf(false) }
            var pickModeForAndroidAuto by remember { mutableStateOf(false) }

            val configuration = LocalConfiguration.current
            val systemNightMode = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            var manualLightOverride by remember { mutableStateOf<Boolean?>(null) }
            val lightsOn = manualLightOverride ?: systemNightMode

            LaunchedEffect(Unit) {
                while (true) {
                    refreshConnectivityState()
                    delay(3500)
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

            AnimatedContent(
                targetState = showSplash,
                transitionSpec = {
                    fadeIn(tween(600)) togetherWith fadeOut(tween(600))
                },
                label = "splash"
            ) { splashVisible ->
                if (splashVisible) {
                    WelcomeSplashScreen(
                        durationSeconds = 50,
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
                        wifiEnabled = wifiEnabled.value,
                        bluetoothEnabled = bluetoothEnabled.value,
                        volumePercent = volumePercent.floatValue,
                        isMuted = isMuted.value,
                        trackTitle = trackTitle.value,
                        trackArtist = trackArtist.value,
                        isPlayingMusic = isPlayingMusic.value,
                        trackProgress = if (trackDurationMs.longValue > 0) {
                            (trackPositionMs.longValue.toFloat() / trackDurationMs.longValue.toFloat()).coerceIn(0f, 1f)
                        } else 0f,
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
                        onToggleLights = { manualLightOverride = !lightsOn },
                        onOpenSettings = { showSettingsDialog = true },
                        onOpenApps = {
                            pickModeForAndroidAuto = false
                            showAppsDialog = true
                        },
                        onOpenAndroidAuto = {
                            if (androidAutoPkg.isNotBlank()) {
                                val launch = packageManager.getLaunchIntentForPackage(androidAutoPkg)
                                if (launch != null) {
                                    startActivity(launch)
                                } else {
                                    pickModeForAndroidAuto = true
                                    showAppsDialog = true
                                }
                            } else {
                                pickModeForAndroidAuto = true
                                showAppsDialog = true
                            }
                        }
                    )
                }
            }

            if (showVolumeDialog) {
                VolumeControlDialog(
                    volumePercent = volumePercent.floatValue,
                    isMuted = isMuted.value,
                    onVolumeChange = { setVolumePercent(it) },
                    onToggleMute = { toggleMute() },
                    onDismiss = { showVolumeDialog = false }
                )
            }

            if (showAppsDialog) {
                AppsDrawerDialog(
                    isDark = lightsOn,
                    title = if (pickModeForAndroidAuto) "اختر برنامج Android Auto" else "تطبيقات الشاشة",
                    onDismiss = { showAppsDialog = false },
                    onAppSelected = { app ->
                        if (pickModeForAndroidAuto) {
                            androidAutoPkg = app.packageName
                            prefs.edit().putString("android_auto_pkg", app.packageName).apply()
                        }
                        showAppsDialog = false
                        packageManager.getLaunchIntentForPackage(app.packageName)?.let { startActivity(it) }
                    }
                )
            }

            if (showSettingsDialog) {
                FullSettingsDialog(
                    currentSpeedLimit = speedLimit,
                    currentOdometer = currentOdometerKm.doubleValue.toInt(),
                    currentIntervalKm = oilTracker.oilIntervalKm.toInt(),
                    currentMonths = oilTracker.targetMonths,
                    onChangeAndroidAutoApp = {
                        showSettingsDialog = false
                        pickModeForAndroidAuto = true
                        showAppsDialog = true
                    },
                    onOpenDefaultLauncherSettings = {
                        showSettingsDialog = false
                        openDefaultLauncherSettings(this@MainActivity)
                    },
                    onDismiss = { showSettingsDialog = false },
                    onSave = { newLimit, newOdo, newInterval, newMonths ->
                        speedLimit = newLimit
                        prefs.edit().putInt("speed_limit", newLimit).apply()
                        oilTracker.currentOdometerKm = newOdo.toDouble()
                        oilTracker.oilIntervalKm = newInterval.toDouble()
                        oilTracker.targetMonths = newMonths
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
        val next = (volumePercent.floatValue + delta).coerceIn(0f, 1f)
        setVolumePercent(next)
    }

    private fun setVolumePercent(value: Float) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (value * maxVol).toInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        volumePercent.floatValue = value.coerceIn(0f, 1f)
        isMuted.value = target == 0
    }

    private fun toggleMute() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val nextMute = !isMuted.value
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (nextMute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                0
            )
            isMuted.value = nextMute
            if (!nextMute && volumePercent.floatValue == 0f) {
                setVolumePercent(0.4f)
            }
        } else {
            if (isMuted.value) setVolumePercent(0.5f) else setVolumePercent(0f)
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
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("ar"))
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                playTravelDua()
            }
        }
    }

    private fun stopTravelDua() {
        try {
            duaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) { }
        duaPlayer = null
        try {
            tts?.stop()
        } catch (_: Exception) { }
    }

    private fun playTravelDua() {
        stopTravelDua()
        try {
            val resId = resources.getIdentifier("travel_dua", "raw", packageName)
            if (resId != 0) {
                duaPlayer = MediaPlayer.create(this, resId)
                duaPlayer?.start()
                return
            }
        } catch (_: Exception) { }

        if (ttsReady) {
            tts?.speak(TRAVEL_DUA_TEXT, TextToSpeech.QUEUE_FLUSH, null, "travel_dua")
        }
    }

    private fun playBmwGong() {
        try {
            gongPlayer?.release()
            val resId = resources.getIdentifier("bmw_gong", "raw", packageName)
            if (resId != 0) {
                gongPlayer = MediaPlayer.create(this, resId)
                gongPlayer?.start()
            }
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

private fun openWifiSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        try {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
    }
}

private fun openBluetoothSettings(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        try {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) { }
    }
}

private fun openDefaultLauncherSettings(context: Context) {
    val homeIntent = Intent(Settings.ACTION_HOME_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(homeIntent)
    } catch (_: Exception) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Exception) { }
    }
}

private fun sendMediaKey(context: Context, keyCode: Int) {
    try {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    } catch (_: Exception) { }
}

private fun openMapsApp(context: Context) {
    try {
        val mapIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
        mapIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(mapIntent)
    } catch (_: Exception) {
        try {
            context.packageManager
                .getLaunchIntentForPackage("com.google.android.apps.maps")
                ?.let { context.startActivity(it) }
        } catch (_: Exception) { }
    }
}

private fun openBluetoothPhone(context: Context) {
    try {
        val dialIntent = Intent(Intent.ACTION_DIAL)
        dialIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(dialIntent)
    } catch (_: Exception) { }
}

private fun openMusicApp(context: Context) {
    try {
        val samsungMusic = context.packageManager.getLaunchIntentForPackage("com.sec.android.app.music")
        if (samsungMusic != null) {
            context.startActivity(samsungMusic)
            return
        }
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_MUSIC)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) { }
}

@Composable
fun AndroidAutoLogoIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val cx = size.width / 2f
        val outer = Path().apply {
            moveTo(cx, size.height * 0.12f)
            lineTo(size.width * 0.88f, size.height * 0.84f)
            lineTo(cx, size.height * 0.66f)
            lineTo(size.width * 0.12f, size.height * 0.84f)
            close()
        }
        drawPath(
            path = outer,
            color = tint,
            style = Stroke(width = size.minDimension * 0.11f, join = StrokeJoin.Round)
        )
        val inner = Path().apply {
            moveTo(cx, size.height * 0.34f)
            lineTo(size.width * 0.67f, size.height * 0.72f)
            lineTo(cx, size.height * 0.61f)
            lineTo(size.width * 0.33f, size.height * 0.72f)
            close()
        }
        drawPath(path = inner, color = tint)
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

        drawPath(
            path = trackPath,
            color = trackColor,
            style = Stroke(width = 2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawPath(
            path = activePath,
            color = color,
            style = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
fun VolumeControlDialog(
    volumePercent: Float,
    isMuted: Boolean,
    onVolumeChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.72f)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF141D28))
                .border(1.dp, Color(0x444CE3FF), RoundedCornerShape(20.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("مستوى الصوت", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = onToggleMute) {
                    Icon(
                        if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                        contentDescription = "Mute",
                        tint = DiamondAccent
                    )
                }
            }
            Slider(
                value = if (isMuted) 0f else volumePercent,
                onValueChange = onVolumeChange,
                valueRange = 0f..1f
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (isMuted) "Muted" else "${(volumePercent * 100).toInt()}%",
                    color = Color(0xFFB3E5FC),
                    fontSize = 13.sp
                )
                TextButton(onClick = onDismiss) { Text("إغلاق") }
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
    val apps = remember {
        val pm = context.packageManager
        val categories = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
        val resolvedMap = LinkedHashMap<String, AppInfo>()

        for (cat in categories) {
            val intent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(cat) }
            val list = try {
                pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            } catch (_: Exception) {
                emptyList()
            }
            for (info in list) {
                val pkg = info.activityInfo.packageName
                if (resolvedMap.containsKey(pkg)) continue
                val bmp = try {
                    info.loadIcon(pm).toBitmap(width = 96, height = 96).asImageBitmap()
                } catch (_: Exception) { null }
                resolvedMap[pkg] = AppInfo(
                    label = info.loadLabel(pm).toString(),
                    packageName = pkg,
                    iconBitmap = bmp
                )
            }
        }

        // إضافة أي تطبيقات إضافية لها LaunchIntent ولم تظهر في القوائم السابقة
        try {
            val allPackages = pm.getInstalledApplications(PackageManager.MATCH_ALL)
            for (appInfo in allPackages) {
                val pkg = appInfo.packageName
                if (resolvedMap.containsKey(pkg)) continue
                val launch = pm.getLaunchIntentForPackage(pkg) ?: continue
                val resolve = pm.resolveActivity(launch, 0)
                val bmp = try {
                    resolve?.loadIcon(pm)?.toBitmap(width = 96, height = 96)?.asImageBitmap()
                } catch (_: Exception) { null }
                resolvedMap[pkg] = AppInfo(
                    label = pm.getApplicationLabel(appInfo).toString(),
                    packageName = pkg,
                    iconBitmap = bmp
                )
            }
        } catch (_: Exception) { }

        resolvedMap.values.sortedBy { it.label.lowercase() }
    }

    val bg = if (isDark) Color(0xEE0B1624) else Color(0xF2F3F7FB)
    val textColor = if (isDark) Color.White else Color(0xFF0B2239)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .fillMaxHeight(0.84f)
                .clip(RoundedCornerShape(22.dp))
                .background(bg)
                .border(1.dp, Color(0x555CF2FF), RoundedCornerShape(22.dp))
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("$title (${apps.size})", color = textColor, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = textColor)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 86.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(apps, key = { it.packageName }) { app ->
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onAppSelected(app) }
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (app.iconBitmap != null) {
                            Image(
                                bitmap = app.iconBitmap,
                                contentDescription = app.label,
                                modifier = Modifier.size(46.dp)
                            )
                        } else {
                            Icon(Icons.Default.Apps, contentDescription = null, tint = textColor, modifier = Modifier.size(46.dp))
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = app.label,
                            color = textColor,
                            fontSize = 11.sp,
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
fun WelcomeSplashScreen(
    durationSeconds: Int,
    onReplayDua: () -> Unit,
    onFinished: () -> Unit
) {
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
        Canvas(modifier = Modifier.fillMaxSize()) {
            val logoCenter = Offset(size.width * 0.5f, size.height * 0.30f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x555CF2FF), Color(0x185CF2FF), Color.Transparent),
                    center = logoCenter,
                    radius = size.height * 0.36f
                ),
                center = logoCenter
            )

            // خطوط ضوئية قطرية ناعمة مشابهة للصورة
            drawLine(
                brush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color(0x36FFFFFF), Color.Transparent)
                ),
                start = Offset(size.width * 0.62f, 0f),
                end = Offset(size.width, size.height * 0.42f),
                strokeWidth = 72f
            )
            drawLine(
                brush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color(0x285CF2FF), Color.Transparent)
                ),
                start = Offset(0f, size.height * 0.78f),
                end = Offset(size.width * 0.55f, size.height * 0.12f),
                strokeWidth = 54f
            )

            // بريق نجمي خفيف على الألماسات
            val flareCenter = Offset(size.width * 0.44f, size.height * 0.34f)
            drawLine(
                brush = Brush.horizontalGradient(
                    listOf(Color.Transparent, Color(0xCCFFFFFF), Color.Transparent)
                ),
                start = Offset(flareCenter.x - 70f, flareCenter.y),
                end = Offset(flareCenter.x + 70f, flareCenter.y),
                strokeWidth = 3f
            )
            drawLine(
                brush = Brush.verticalGradient(
                    listOf(Color.Transparent, Color(0xCCFFFFFF), Color.Transparent)
                ),
                start = Offset(flareCenter.x, flareCenter.y - 70f),
                end = Offset(flareCenter.x, flareCenter.y + 70f),
                strokeWidth = 3f
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-24).dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Canvas(modifier = Modifier.size(width = 186.dp, height = 148.dp)) {
                val cx = size.width / 2f
                val cy = size.height * 0.60f
                val h = size.height * 0.48f
                val w = size.width * 0.22f

                val topDiamond = Path().apply {
                    moveTo(cx, cy - h * 1.15f)
                    lineTo(cx + w, cy - h * 0.55f)
                    lineTo(cx, cy)
                    lineTo(cx - w, cy - h * 0.55f)
                    close()
                }
                val rightDiamond = Path().apply {
                    moveTo(cx, cy)
                    lineTo(cx + w * 1.15f, cy)
                    lineTo(cx + w * 2.15f, cy + h * 0.62f)
                    lineTo(cx + w, cy + h * 0.62f)
                    close()
                }
                val leftDiamond = Path().apply {
                    moveTo(cx, cy)
                    lineTo(cx - w * 1.15f, cy)
                    lineTo(cx - w * 2.15f, cy + h * 0.62f)
                    lineTo(cx - w, cy + h * 0.62f)
                    close()
                }

                val metalBrush = Brush.linearGradient(
                    colors = listOf(Color(0xFFFFFFFF), Color(0xFF9FB2C4), Color(0xFFF3F8FC))
                )
                drawPath(topDiamond, brush = metalBrush)
                drawPath(rightDiamond, brush = metalBrush)
                drawPath(leftDiamond, brush = metalBrush)
                drawPath(topDiamond, color = Color(0x33FFFFFF), style = Stroke(width = 1.5f))
                drawPath(rightDiamond, color = Color(0x33FFFFFF), style = Stroke(width = 1.5f))
                drawPath(leftDiamond, color = Color(0x33FFFFFF), style = Stroke(width = 1.5f))
            }

            Text(
                text = "MITSUBISHI MOTORS",
                color = Color.White,
                fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 2.6.sp
            )

            Spacer(modifier = Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .width(300.dp)
                    .height(1.5.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color(0xBB5CF2FF), Color.Transparent)
                        )
                    )
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Welcome, Dr. Ahmed",
                color = Color(0xFFB5F6FF),
                fontSize = 35.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = "مرحباً د. أحمد",
                color = Color.White,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xD90A121C))
                .border(1.dp, Color(0x28FFFFFF))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    modifier = Modifier.clickable { onReplayDua() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "جاري تشغيل دعاء السفر...",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Playing Travel Dua... (${secondsLeft}s)",
                            color = Color(0xFFB3E5FC),
                            fontSize = 11.sp
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = DiamondAccent,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(34.dp)
                        .background(Color(0x44FFFFFF))
                )

                Text(
                    text = TRAVEL_DUA_TEXT,
                    color = Color(0xFFFFE6B8),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(3.dp),
                color = DiamondAccent,
                trackColor = Color(0x22FFFFFF)
            )
        }
    }
}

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
    wifiEnabled: Boolean,
    bluetoothEnabled: Boolean,
    volumePercent: Float,
    isMuted: Boolean,
    trackTitle: String,
    trackArtist: String,
    isPlayingMusic: Boolean,
    trackProgress: Float,
    onOpenWifiSettings: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onAdjustVolumeDelta: (Float) -> Unit,
    onSpeakerClick: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevTrack: () -> Unit,
    onNextTrack: () -> Unit,
    onPlayDua: () -> Unit,
    onToggleLights: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenAndroidAuto: () -> Unit
) {
    val context = LocalContext.current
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

    var prevSpeed by remember { mutableIntStateOf(speed) }
    var brakeHoldActive by remember { mutableStateOf(false) }

    LaunchedEffect(speed, isBraking) {
        if (speed > 0 && (speed < prevSpeed || isBraking)) {
            brakeHoldActive = true
            delay(1500)
            brakeHoldActive = false
        }
        prevSpeed = speed
    }

    val isCurrentlyBraking = brakeHoldActive || isBraking

    val drawableName = when {
        speed == 0 && lightsOn -> "xpander_parked_on"
        speed == 0 -> "xpander_parked_off"
        isCurrentlyBraking -> "xpander_drive_brake"
        lightsOn -> "xpander_drive_on"
        else -> "xpander_drive_off"
    }
    val imageResId = remember(drawableName) {
        context.resources.getIdentifier(drawableName, "drawable", context.packageName)
    }

    val isDark = lightsOn
    val bgTop = if (isDark) Color(0xFF0E2B44) else Color(0xFFEAF3FA)
    val bgBottom = if (isDark) Color(0xFF050B12) else Color(0xFFCCE0F0)
    val glassBg = if (isDark) Color(0x280D1F33) else Color(0xB8FFFFFF)
    val glassBorder = if (isDark) Color(0x4080D8FF) else Color(0x88FFFFFF)
    val primaryText = if (isDark) Color.White else Color(0xFF0B2239)
    val secondaryText = if (isDark) Color(0xFFB3E5FC) else Color(0xFF3A5A78)
    val accentColor = if (isDark) DiamondAccent else Color(0xFF0077B6)
    val iconMuted = if (isDark) Color(0x6690A4AE) else Color(0x66546E7A)
    val trackColor = if (isDark) Color(0x33FFFFFF) else Color(0x220B2239)

    val infiniteTransition = rememberInfiniteTransition(label = "flash")
    val flashAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isOverspeed) 0.25f else 1f,
        animationSpec = infiniteRepeatable(tween(320), RepeatMode.Reverse),
        label = "alpha"
    )
    val roadPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (speed > 0) (1100 - (speed.coerceIn(0, 140) * 6)).coerceAtLeast(220) else 5000,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "road_phase"
    )
    val zigZagPhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "zigzag_phase"
    )
    val beamPulse by infiniteTransition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.16f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (speed > 0) (850 - (speed.coerceIn(0, 140) * 5)).coerceAtLeast(220) else 2000,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "beam_pulse"
    )
    val carBobY by infiniteTransition.animateFloat(
        initialValue = -1.2f,
        targetValue = 2.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (speed > 0) (650 - (speed.coerceIn(0, 140) * 3.5f).toInt()).coerceAtLeast(180) else 1800,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "car_bob"
    )

    val roadTiltX = remember(speed, isCurrentlyBraking) {
        when {
            speed == 0 -> -0.02f
            isCurrentlyBraking -> -0.03f
            else -> -0.02f - (speed.coerceIn(0, 140) / 140f) * 0.025f
        }
    }

    val speedColor = if (isOverspeed) Color(0xFFFF3B30).copy(alpha = flashAlpha) else accentColor

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(bgTop, bgBottom),
                    center = Offset(900f, 350f),
                    radius = 1050f
                )
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        when {
                            isOverspeed -> Color(0x38FF3B30)
                            isDark -> Color(0x465CF2FF)
                            else -> Color(0x44FFFFFF)
                        },
                        Color.Transparent
                    )
                ),
                radius = size.height * 0.66f,
                center = Offset(size.width * 0.72f, size.height * 0.56f)
            )

            val tiltOffset = size.width * roadTiltX
            val vanishX = size.width * 0.72f + tiltOffset * 0.4f
            val vanishY = size.height * 0.34f

            if (speed > 0 || isDark) {
                val roadLeftBottom = size.width * 0.44f + tiltOffset
                val roadRightBottom = size.width * 1.00f + tiltOffset

                val roadPath = Path().apply {
                    moveTo(vanishX - 16f, vanishY)
                    lineTo(vanishX + 16f, vanishY)
                    lineTo(roadRightBottom, size.height)
                    lineTo(roadLeftBottom, size.height)
                    close()
                }
                drawPath(
                    path = roadPath,
                    brush = Brush.verticalGradient(
                        colors = if (isDark) {
                            listOf(Color.Transparent, Color(0x66163552), Color(0xD80D2136), Color(0xF2060F1A))
                        } else {
                            listOf(Color.Transparent, Color(0x44566D82), Color(0x883D5166), Color(0xBB2C3E50))
                        },
                        startY = vanishY,
                        endY = size.height
                    )
                )

                val edgeGlow = if (isOverspeed) Color(0x55FF3B30) else if (isDark) Color(0x665CF2FF) else Color(0x550077B6)
                val edgeCore = if (isOverspeed) Color(0xFFFF3B30) else if (isDark) DiamondAccent else Color(0xCCFFFFFF)

                drawLine(edgeGlow, Offset(vanishX - 16f, vanishY), Offset(roadLeftBottom, size.height), strokeWidth = 16f)
                drawLine(edgeGlow, Offset(vanishX + 16f, vanishY), Offset(roadRightBottom, size.height), strokeWidth = 16f)
                drawLine(edgeCore, Offset(vanishX - 16f, vanishY), Offset(roadLeftBottom, size.height), strokeWidth = 3.5f)
                drawLine(edgeCore, Offset(vanishX + 16f, vanishY), Offset(roadRightBottom, size.height), strokeWidth = 3.5f)

                if (speed > 0) {
                    val laneOffsets = listOf(-0.26f, 0.26f)
                    val dashes = 7
                    for (laneFactor in laneOffsets) {
                        for (i in 0 until dashes) {
                            val t1 = ((i.toFloat() / dashes) + roadPhase / dashes).coerceIn(0f, 1f)
                            val t2 = (t1 + 0.065f).coerceIn(0f, 1f)
                            val p1 = t1 * t1
                            val p2 = t2 * t2
                            val y1 = vanishY + (size.height - vanishY) * p1
                            val y2 = vanishY + (size.height - vanishY) * p2
                            val halfWidth1 = 16f + ((roadRightBottom - roadLeftBottom) / 2f - 16f) * p1
                            val halfWidth2 = 16f + ((roadRightBottom - roadLeftBottom) / 2f - 16f) * p2
                            val x1 = vanishX + halfWidth1 * laneFactor
                            val x2 = vanishX + halfWidth2 * laneFactor
                            val alpha = (p1 * 0.95f).coerceIn(0.05f, 0.88f)

                            drawLine(
                                color = (if (isDark) Color(0xFFB8F4FF) else Color.White).copy(alpha = alpha),
                                start = Offset(x1, y1),
                                end = Offset(x2, y2),
                                strokeWidth = 1.5f + p1 * 5.5f,
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }
            }

            if (isDark) {
                val beamColor = if (isCurrentlyBraking) Color(0xFFFF3B30) else DiamondAccent
                val beamAlpha = (if (speed > 0) 0.36f else 0.22f) * beamPulse

                val leftBeam = Path().apply {
                    moveTo(vanishX - 48f, size.height * 0.65f + carBobY)
                    lineTo(size.width * 0.44f + tiltOffset, size.height)
                    lineTo(vanishX + 10f, vanishY)
                    close()
                }
                val rightBeam = Path().apply {
                    moveTo(vanishX + 48f, size.height * 0.65f + carBobY)
                    lineTo(vanishX - 10f, vanishY)
                    lineTo(size.width * 1.00f + tiltOffset, size.height)
                    close()
                }

                drawPath(
                    path = leftBeam,
                    brush = Brush.verticalGradient(
                        colors = listOf(beamColor.copy(alpha = beamAlpha), Color.Transparent),
                        startY = size.height * 0.65f,
                        endY = vanishY
                    )
                )
                drawPath(
                    path = rightBeam,
                    brush = Brush.verticalGradient(
                        colors = listOf(beamColor.copy(alpha = beamAlpha), Color.Transparent),
                        startY = size.height * 0.65f,
                        endY = vanishY
                    )
                )

                val waveCount = if (speed > 0) 4 else 2
                for (i in 0 until waveCount) {
                    val t = ((i.toFloat() / waveCount) + (if (speed > 0) roadPhase else beamPulse * 0.2f)) % 1f
                    val y = size.height * 0.94f - (size.height * 0.56f) * t
                    val halfW = (size.width * 0.16f) * (1f - t * 0.68f)
                    val waveAlpha = ((1f - t) * (if (speed > 0) 0.52f else 0.24f) * beamPulse).coerceIn(0.05f, 0.62f)

                    drawLine(
                        color = beamColor.copy(alpha = waveAlpha),
                        start = Offset(vanishX - halfW + tiltOffset * (1f - t), y),
                        end = Offset(vanishX + halfW + tiltOffset * (1f - t), y),
                        strokeWidth = (6.5f * (1f - t * 0.55f)).coerceAtLeast(1.8f),
                        cap = StrokeCap.Round
                    )
                }
            }

            if (speed > 0) {
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x99000000), Color.Transparent),
                        center = Offset(size.width * 0.72f + tiltOffset * 0.5f, size.height * 0.72f),
                        radius = size.width * 0.16f
                    ),
                    topLeft = Offset(size.width * 0.58f + tiltOffset * 0.5f, size.height * 0.68f),
                    size = Size(size.width * 0.28f, size.height * 0.08f)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(if (isDark) Color(0x285CF2FF) else Color(0x220077B6))
                            .border(1.dp, glassBorder, RoundedCornerShape(24.dp))
                            .clickable { onPlayDua() }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = accentColor, modifier = Modifier.size(16.dp))
                        Text("دعاء السفر", color = primaryText, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("24°C", color = primaryText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = onOpenWifiSettings, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Default.Wifi,
                            contentDescription = "Wi-Fi",
                            tint = if (wifiEnabled) DiamondAccent else iconMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = onOpenBluetoothSettings, modifier = Modifier.size(28.dp)) {
                        Icon(
                            Icons.Default.Bluetooth,
                            contentDescription = "Bluetooth",
                            tint = if (bluetoothEnabled) DiamondAccent else iconMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .background(glassBg, RoundedCornerShape(20.dp))
                        .border(1.dp, glassBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(currentTime, color = primaryText, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text(currentDate, color = secondaryText, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("XPANDER", color = primaryText, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                    IconButton(onClick = onSpeakerClick, modifier = Modifier.size(28.dp)) {
                        Icon(
                            if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                            contentDescription = "Speaker",
                            tint = if (isMuted) Color(0xFFFF3B30) else DiamondAccent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Icon(Icons.Default.Notifications, contentDescription = null, tint = iconMuted, modifier = Modifier.size(16.dp))
                }
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(0.38f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.1f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(16.dp))
                            .clickable { openMapsApp(context) }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .background(accentColor.copy(alpha = 0.2f), RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Navigation, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                            }
                            Column {
                                Text("Google Maps", color = primaryText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Text("اضغط لفتح الخرائط والملاحة", color = secondaryText, fontSize = 10.sp)
                            }
                        }

                        Canvas(modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 4.dp)) {
                            val gridColor = if (isDark) Color(0x22FFFFFF) else Color(0x220B2239)
                            drawLine(gridColor, Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), 2f)
                            drawLine(gridColor, Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height), 2f)
                            drawLine(accentColor, Offset(size.width * 0.2f, size.height * 0.9f), Offset(size.width * 0.5f, size.height * 0.5f), 5f, cap = StrokeCap.Round)
                            drawLine(accentColor, Offset(size.width * 0.5f, size.height * 0.5f), Offset(size.width * 0.8f, size.height * 0.2f), 5f, cap = StrokeCap.Round)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("GPS Active", color = accentColor, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text("ODO: $odometerKm km", color = secondaryText, fontSize = 10.sp)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.9f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(16.dp))
                            .clickable { openMusicApp(context) }
                            .padding(12.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .background(accentColor.copy(alpha = 0.2f), RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.MusicNote, contentDescription = null, tint = accentColor, modifier = Modifier.size(20.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = trackTitle,
                                    color = primaryText,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = trackArtist,
                                    color = secondaryText,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        ZigZagMusicProgress(
                            progress = trackProgress,
                            isPlaying = isPlayingMusic,
                            phase = zigZagPhase,
                            color = accentColor,
                            trackColor = trackColor,
                            modifier = Modifier.fillMaxWidth().height(16.dp)
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onPrevTrack, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = primaryText, modifier = Modifier.size(24.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(accentColor)
                                    .clickable { onTogglePlayPause() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (isPlayingMusic) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "Play/Pause",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            IconButton(onClick = onNextTrack, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = primaryText, modifier = Modifier.size(24.dp))
                            }
                        }
                    }
                }

                Box(modifier = Modifier.weight(0.62f).fillMaxHeight()) {
                    Column(
                        modifier = Modifier.align(Alignment.TopCenter),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .background(glassBg, RoundedCornerShape(14.dp))
                                .border(1.dp, glassBorder, RoundedCornerShape(14.dp))
                                .padding(horizontal = 22.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("$speed", color = speedColor, fontSize = 42.sp, fontWeight = FontWeight.ExtraBold)
                                Text("km/h", color = secondaryText, fontSize = 11.sp)
                            }
                        }

                        val sweep = (speed.coerceIn(0, 180) / 180f) * 140f
                        Canvas(modifier = Modifier.width(210.dp).height(28.dp)) {
                            val arcTopLeft = Offset(10f, 4f)
                            val arcSize = Size(size.width - 20f, size.height * 2.5f)
                            drawArc(
                                color = trackColor,
                                startAngle = 200f,
                                sweepAngle = 140f,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = Stroke(width = 9f, cap = StrokeCap.Round)
                            )
                            drawArc(
                                color = if (isOverspeed) Color(0xFFFF3B30) else accentColor,
                                startAngle = 200f,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = Stroke(width = 9f, cap = StrokeCap.Round)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isOverspeed) Color(0xCCFF3B30) else glassBg)
                            .border(1.dp, if (isOverspeed) Color(0xFFFF3B30) else glassBorder, RoundedCornerShape(12.dp))
                            .clickable { onOpenSettings() }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Default.NotificationsActive,
                            contentDescription = null,
                            tint = if (isOverspeed) Color.White else primaryText,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            "Alert: $speedLimit km/h",
                            color = if (isOverspeed) Color.White else primaryText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    val targetScale by animateFloatAsState(
                        targetValue = if (speed == 0) 0.96f else 1.03f,
                        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                        label = "car_scale"
                    )

                    AnimatedContent(
                        targetState = imageResId,
                        transitionSpec = {
                            (fadeIn(animationSpec = tween(650)) +
                                scaleIn(
                                    initialScale = 0.92f,
                                    animationSpec = tween(650, easing = FastOutSlowInEasing)
                                )) togetherWith
                            (fadeOut(animationSpec = tween(450)) +
                                scaleOut(
                                    targetScale = 1.04f,
                                    animationSpec = tween(450, easing = FastOutSlowInEasing)
                                ))
                        },
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth(0.95f)
                            .fillMaxHeight(0.72f)
                            .offset(y = (22f + carBobY).dp)
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        dragAccum = 0f
                                        showVolumeBadge = true
                                    },
                                    onHorizontalDrag = { _, dragAmount ->
                                        dragAccum += dragAmount
                                        if (dragAccum > 28f) {
                                            onAdjustVolumeDelta(0.06f)
                                            dragAccum = 0f
                                            showVolumeBadge = true
                                        } else if (dragAccum < -28f) {
                                            onAdjustVolumeDelta(-0.06f)
                                            dragAccum = 0f
                                            showVolumeBadge = true
                                        }
                                    }
                                )
                            },
                        label = "car_transition"
                    ) { resId ->
                        if (resId != 0) {
                            Image(
                                painter = painterResource(id = resId),
                                contentDescription = "Xpander",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .scale(targetScale)
                            )
                        }
                    }

                    if (showVolumeBadge) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .offset(y = (-64).dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xD90A1624))
                                .border(1.dp, DiamondAccent, RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                if (isMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                contentDescription = null,
                                tint = DiamondAccent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (isMuted) "Muted" else "VOL ${(volumePercent * 100).toInt()}%",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .background(glassBg, RoundedCornerShape(12.dp))
                            .border(1.dp, glassBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        val stateText = when {
                            speed == 0 -> "PARKED / 0 km/h"
                            isCurrentlyBraking -> "BRAKING / $speed km/h"
                            else -> "DRIVE / $speed km/h"
                        }
                        Text(
                            stateText,
                            color = if (isCurrentlyBraking) Color(0xFFFF3B30) else primaryText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .width(190.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(14.dp))
                            .clickable { onOpenSettings() }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("OIL SERVICE", color = accentColor, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            Text("${(remainingOilPercent * 100).toInt()}%", color = primaryText, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = "باقي: $remainingOilKm كم | $remainingMonths شهور",
                            color = primaryText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        LinearProgressIndicator(
                            progress = { remainingOilPercent },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(4.dp)),
                            color = if (remainingOilPercent < 0.2f) Color(0xFFFF3B30) else accentColor,
                            trackColor = trackColor
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(glassBg, RoundedCornerShape(22.dp))
                    .border(1.dp, glassBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { openMapsApp(context) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Navigation, contentDescription = "Maps", tint = accentColor)
                }
                IconButton(onClick = { openBluetoothPhone(context) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.PhoneInTalk, contentDescription = "Bluetooth Phone", tint = Color(0xFF00C853))
                }
                IconButton(onClick = onOpenAndroidAuto, modifier = Modifier.size(32.dp)) {
                    AndroidAutoLogoIcon(tint = accentColor, modifier = Modifier.size(22.dp))
                }
                IconButton(onClick = onToggleLights, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (lightsOn) Icons.Default.DarkMode else Icons.Default.LightMode,
                        contentDescription = "Auto Lights",
                        tint = if (lightsOn) DiamondAccent else Color(0xFFF57C00)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Icon(Icons.Default.Thermostat, contentDescription = null, tint = accentColor, modifier = Modifier.size(16.dp))
                    Text("24°C", color = primaryText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = primaryText)
                }
                IconButton(onClick = onOpenApps, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Apps, contentDescription = "Apps", tint = primaryText)
                }
            }
        }
    }
}

@Composable
fun FullSettingsDialog(
    currentSpeedLimit: Int,
    currentOdometer: Int,
    currentIntervalKm: Int,
    currentMonths: Int,
    onChangeAndroidAutoApp: () -> Unit,
    onOpenDefaultLauncherSettings: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (speedLimit: Int, odometer: Int, intervalKm: Int, months: Int) -> Unit,
    onResetOil: (intervalKm: Int, months: Int) -> Unit
) {
    var speedLimit by remember { mutableFloatStateOf(currentSpeedLimit.toFloat()) }
    var odoInput by remember { mutableStateOf(currentOdometer.toString()) }
    var intervalInput by remember { mutableStateOf(currentIntervalKm.toString()) }
    var monthsInput by remember { mutableStateOf(currentMonths.toString()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.76f)
                .fillMaxHeight(0.88f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF141D28))
                .border(1.dp, Color(0x445CF2FF), RoundedCornerShape(22.dp))
                .padding(horizontal = 20.dp, vertical = 14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                "إعدادات التنبيه والزيت",
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                "Speed Limit Alert: ${speedLimit.toInt()} km/h",
                color = DiamondAccent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Slider(value = speedLimit, onValueChange = { speedLimit = it }, valueRange = 40f..180f)

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = odoInput,
                    onValueChange = { odoInput = it.filter { c -> c.isDigit() } },
                    label = { Text("العداد (ODO كم)", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = intervalInput,
                    onValueChange = { intervalInput = it.filter { c -> c.isDigit() } },
                    label = { Text("مسافة الزيت (كم)", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = monthsInput,
                    onValueChange = { monthsInput = it.filter { c -> c.isDigit() } },
                    label = { Text("المدة (شهور)", fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            OutlinedButton(
                onClick = onChangeAndroidAutoApp,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                AndroidAutoLogoIcon(tint = DiamondAccent, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("تغيير برنامج Android Auto المرتبط")
            }

            OutlinedButton(
                onClick = onOpenDefaultLauncherSettings,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(Icons.Default.Home, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("تعيين كـ Launcher افتراضي")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = {
                    onResetOil(
                        intervalInput.toIntOrNull() ?: currentIntervalKm,
                        monthsInput.toIntOrNull() ?: currentMonths
                    )
                }) { Text("تم غيار الزيت") }
                TextButton(onClick = onDismiss) { Text("إلغاء") }
                Button(
                    onClick = {
                        onSave(
                            speedLimit.toInt(),
                            odoInput.toIntOrNull() ?: currentOdometer,
                            intervalInput.toIntOrNull() ?: currentIntervalKm,
                            monthsInput.toIntOrNull() ?: currentMonths
                        )
                    },
                    shape = RoundedCornerShape(12.dp)
                ) { Text("حفظ") }
            }
        }
    }
}
