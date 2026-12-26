package com.xpander.launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.*

private const val TRAVEL_DUA_TEXT =
    "الله أكبر، الله أكبر، الله أكبر، سبحان الذي سخر لنا هذا وما كنا له مقرنين، وإنا إلى ربنا لمنقلبون"

class MainActivity : ComponentActivity() {

    private lateinit var oilTracker: OilTracker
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

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            speedManager?.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        oilTracker = OilTracker(this)
        refreshOilStats()
        initTtsAndPlayDua()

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
            var showSettingsDialog by remember { mutableStateOf(false) }

            val configuration = LocalConfiguration.current
            val systemNightMode = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            var manualLightOverride by remember { mutableStateOf<Boolean?>(null) }
            val lightsOn = manualLightOverride ?: systemNightMode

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
                        onPlayDua = { playTravelDua() },
                        onToggleLights = {
                            manualLightOverride = !lightsOn
                        },
                        onOpenSettings = { showSettingsDialog = true }
                    )
                }
            }

            if (showSettingsDialog) {
                FullSettingsDialog(
                    currentSpeedLimit = speedLimit,
                    currentOdometer = currentOdometerKm.doubleValue.toInt(),
                    currentIntervalKm = oilTracker.oilIntervalKm.toInt(),
                    currentMonths = oilTracker.targetMonths,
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

    private fun playTravelDua() {
        try {
            val resId = resources.getIdentifier("travel_dua", "raw", packageName)
            if (resId != 0) {
                duaPlayer?.release()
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
        speedManager?.stop()
        duaPlayer?.release()
        gongPlayer?.release()
        tts?.stop()
        tts?.shutdown()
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
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_MUSIC)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) { }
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
                    colors = listOf(Color(0xFF0A121C), Color(0xFF132232), Color(0xFF060B11)),
                    start = Offset(0f, 0f),
                    end = Offset(1200f, 800f)
                )
            )
            .clickable { onFinished() }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x384CE3FF), Color.Transparent),
                    radius = size.width * 0.45f
                ),
                center = Offset(size.width * 0.5f, size.height * 0.34f)
            )
            drawLine(
                brush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color(0x334CE3FF), Color.Transparent)
                ),
                start = Offset(0f, size.height * 0.72f),
                end = Offset(size.width, size.height * 0.15f),
                strokeWidth = 90f
            )
            drawLine(
                brush = Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color(0x224CE3FF), Color.Transparent)
                ),
                start = Offset(size.width * 0.1f, size.height),
                end = Offset(size.width * 0.9f, 0f),
                strokeWidth = 45f
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-22).dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Canvas(modifier = Modifier.size(width = 160.dp, height = 130.dp)) {
                val cx = size.width / 2f
                val cy = size.height * 0.58f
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
                    colors = listOf(Color(0xFFFFFFFF), Color(0xFFB8C7D6), Color(0xFFE3EDF7))
                )
                drawPath(topDiamond, brush = metalBrush)
                drawPath(rightDiamond, brush = metalBrush)
                drawPath(leftDiamond, brush = metalBrush)
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "MITSUBISHI MOTORS",
                color = Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 2.5.sp
            )

            Spacer(modifier = Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .width(260.dp)
                    .height(1.dp)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color(0x664CE3FF), Color.Transparent)
                        )
                    )
            )

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = "Welcome, Dr. Ahmed",
                color = Color(0xFF9BEFFF),
                fontSize = 34.sp,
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
                .background(Color(0xCC0D1824))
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
                        tint = Color(0xFF4CE3FF),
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
                color = Color(0xFF4CE3FF),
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
    onPlayDua: () -> Unit,
    onToggleLights: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    var currentTime by remember { mutableStateOf("08:00 PM") }
    var currentDate by remember { mutableStateOf("SAT, 26 DEC") }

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

    // اكتشاف الفرامل مع تثبيت 1.5 ثانية لتظهر صورة xpander_drive_brake بوضوح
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

    // لوحة الألوان النهارية (النور مقفول) والليلية (النور شغال)
    val isDark = lightsOn
    val bgTop = if (isDark) Color(0xFF0E2B44) else Color(0xFFEAF3FA)
    val bgBottom = if (isDark) Color(0xFF050B12) else Color(0xFFCCE0F0)
    val glassBg = if (isDark) Color(0x280D1F33) else Color(0xB8FFFFFF)
    val glassBorder = if (isDark) Color(0x4080D8FF) else Color(0x88FFFFFF)
    val primaryText = if (isDark) Color.White else Color(0xFF0B2239)
    val secondaryText = if (isDark) Color(0xFFB3E5FC) else Color(0xFF3A5A78)
    val accentColor = if (isDark) Color(0xFF4CE3FF) else Color(0xFF0077B6)
    val iconMuted = if (isDark) Color.LightGray else Color(0xFF2D4A63)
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
        // الإضاءة المحيطية + الطريق الاحترافي ثلاثي الأبعاد
        Canvas(modifier = Modifier.fillMaxSize()) {
            // هالة ضوئية خلف العربية
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        when {
                            isOverspeed -> Color(0x33FF3B30)
                            isDark -> Color(0x384CE3FF)
                            else -> Color(0x44FFFFFF)
                        },
                        Color.Transparent
                    )
                ),
                radius = size.height * 0.65f,
                center = Offset(size.width * 0.70f, size.height * 0.56f)
            )

            // رسم الطريق الاحترافي وقت الحركة
            if (speed > 0) {
                val vanishX = size.width * 0.70f
                val vanishY = size.height * 0.30f
                val roadLeftBottom = size.width * 0.28f
                val roadRightBottom = size.width * 1.12f

                // أرضية الطريق (أسفلت بتدرج منظور واقعي)
                val roadPath = Path().apply {
                    moveTo(vanishX - 18f, vanishY)
                    lineTo(vanishX + 18f, vanishY)
                    lineTo(roadRightBottom, size.height)
                    lineTo(roadLeftBottom, size.height)
                    close()
                }
                drawPath(
                    path = roadPath,
                    brush = Brush.verticalGradient(
                        colors = if (isDark) {
                            listOf(
                                Color.Transparent,
                                Color(0x5512263A),
                                Color(0xCC0A1624),
                                Color(0xEE050C14)
                            )
                        } else {
                            listOf(
                                Color.Transparent,
                                Color(0x44566D82),
                                Color(0x883D5166),
                                Color(0xBB2C3E50)
                            )
                        },
                        startY = vanishY,
                        endY = size.height
                    )
                )

                // أكتاف الطريق الجانبية المضيئة (Glow + Core)
                val edgeGlow = if (isOverspeed) Color(0x44FF3B30) else if (isDark) Color(0x444CE3FF) else Color(0x550077B6)
                val edgeCore = if (isOverspeed) Color(0xFFFF3B30) else if (isDark) Color(0xFF4CE3FF) else Color(0xCCFFFFFF)

                drawLine(edgeGlow, Offset(vanishX - 18f, vanishY), Offset(roadLeftBottom, size.height), strokeWidth = 14f)
                drawLine(edgeGlow, Offset(vanishX + 18f, vanishY), Offset(roadRightBottom, size.height), strokeWidth = 14f)
                drawLine(edgeCore, Offset(vanishX - 18f, vanishY), Offset(roadLeftBottom, size.height), strokeWidth = 3f)
                drawLine(edgeCore, Offset(vanishX + 18f, vanishY), Offset(roadRightBottom, size.height), strokeWidth = 3f)

                // خطوط الحارات المتقطعة المتحركة (3 حارات احترافية)
                val laneOffsets = listOf(-0.28f, 0.28f)
                val dashes = 7
                for (laneFactor in laneOffsets) {
                    for (i in 0 until dashes) {
                        val t1 = ((i.toFloat() / dashes) + roadPhase / dashes).coerceIn(0f, 1f)
                        val t2 = (t1 + 0.065f).coerceIn(0f, 1f)
                        val p1 = t1 * t1
                        val p2 = t2 * t2
                        val y1 = vanishY + (size.height - vanishY) * p1
                        val y2 = vanishY + (size.height - vanishY) * p2
                        val halfWidth1 = 18f + ((roadRightBottom - roadLeftBottom) / 2f - 18f) * p1
                        val halfWidth2 = 18f + ((roadRightBottom - roadLeftBottom) / 2f - 18f) * p2
                        val x1 = vanishX + halfWidth1 * laneFactor
                        val x2 = vanishX + halfWidth2 * laneFactor
                        val alpha = (p1 * 0.95f).coerceIn(0.05f, 0.85f)

                        drawLine(
                            color = (if (isDark) Color(0xFF9BEFFF) else Color.White).copy(alpha = alpha),
                            start = Offset(x1, y1),
                            end = Offset(x2, y2),
                            strokeWidth = 1.5f + p1 * 5.5f,
                            cap = StrokeCap.Round
                        )
                    }
                }

                // خطوط السرعة الخفيفة في الخلفية الجانبية
                for (i in 0 until 4) {
                    val t = ((i * 0.25f) + roadPhase * 0.25f) % 1f
                    val sy = vanishY + (size.height - vanishY) * (t * t)
                    val sxLeft = vanishX - 60f - (size.width * 0.35f) * t
                    val sxRight = vanishX + 60f + (size.width * 0.35f) * t
                    val speedAlpha = (t * 0.35f).coerceIn(0f, 0.35f)
                    val speedLineColor = if (isDark) Color(0xFF4CE3FF) else Color(0xFF0077B6)
                    drawLine(
                        color = speedLineColor.copy(alpha = speedAlpha),
                        start = Offset(sxLeft, sy),
                        end = Offset(sxLeft - 45f * t, sy + 20f * t),
                        strokeWidth = 2f,
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = speedLineColor.copy(alpha = speedAlpha),
                        start = Offset(sxRight, sy),
                        end = Offset(sxRight + 45f * t, sy + 20f * t),
                        strokeWidth = 2f,
                        cap = StrokeCap.Round
                    )
                }

                // ظل ناعم تحت العربية عشان تبان راكبة على الأسفلت
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x99000000), Color.Transparent),
                        center = Offset(size.width * 0.70f, size.height * 0.72f),
                        radius = size.width * 0.16f
                    ),
                    topLeft = Offset(size.width * 0.56f, size.height * 0.68f),
                    size = Size(size.width * 0.28f, size.height * 0.08f)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // الشريط العلوي
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(if (isDark) Color(0x284CE3FF) else Color(0x220077B6))
                            .border(1.dp, glassBorder, RoundedCornerShape(24.dp))
                            .clickable { onPlayDua() }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                        Text("دعاء السفر", color = primaryText, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("24°C", color = primaryText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Icon(Icons.Default.Wifi, contentDescription = null, tint = iconMuted, modifier = Modifier.size(18.dp))
                    Icon(Icons.Default.Bluetooth, contentDescription = null, tint = iconMuted, modifier = Modifier.size(18.dp))
                }

                Box(
                    modifier = Modifier
                        .background(glassBg, RoundedCornerShape(20.dp))
                        .border(1.dp, glassBorder, RoundedCornerShape(20.dp))
                        .padding(horizontal = 24.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(currentTime, color = primaryText, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(currentDate, color = secondaryText, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("XPANDER", color = primaryText, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                    Icon(Icons.Default.VolumeUp, contentDescription = null, tint = iconMuted, modifier = Modifier.size(18.dp))
                    Icon(Icons.Default.Notifications, contentDescription = null, tint = iconMuted, modifier = Modifier.size(18.dp))
                }
            }

            // المنطقة الوسطى
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // الكروت الشمال
                Column(
                    modifier = Modifier.weight(0.36f).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.25f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(18.dp))
                            .clickable { openMapsApp(context) }
                            .padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .background(accentColor.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Navigation, contentDescription = null, tint = accentColor, modifier = Modifier.size(20.dp))
                            }
                            Column {
                                Text("Google Maps", color = primaryText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text("اضغط لفتح الخرائط والملاحة", color = secondaryText, fontSize = 11.sp)
                            }
                        }

                        Canvas(modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 6.dp)) {
                            val gridColor = if (isDark) Color(0x22FFFFFF) else Color(0x220B2239)
                            drawLine(gridColor, Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), 2f)
                            drawLine(gridColor, Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height), 2f)
                            drawLine(accentColor, Offset(size.width * 0.2f, size.height * 0.9f), Offset(size.width * 0.5f, size.height * 0.5f), 6f, cap = StrokeCap.Round)
                            drawLine(accentColor, Offset(size.width * 0.5f, size.height * 0.5f), Offset(size.width * 0.8f, size.height * 0.2f), 6f, cap = StrokeCap.Round)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("GPS Active", color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text("ODO: $odometerKm km", color = secondaryText, fontSize = 11.sp)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.75f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(18.dp))
                            .clickable { openMusicApp(context) }
                            .padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(accentColor.copy(alpha = 0.2f), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.MusicNote, contentDescription = null, tint = accentColor, modifier = Modifier.size(22.dp))
                            }
                            Column {
                                Text("Media & Bluetooth", color = primaryText, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Text("اضغط للفتح أو تحكم من الأزرار", color = secondaryText, fontSize = 11.sp)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Default.SkipPrevious, contentDescription = null, tint = primaryText, modifier = Modifier.size(26.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(accentColor)
                                    .clickable { sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                            }
                            IconButton(
                                onClick = { sendMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(Icons.Default.SkipNext, contentDescription = null, tint = primaryText, modifier = Modifier.size(26.dp))
                            }
                        }
                    }
                }

                // المنطقة اليمين: عداد + العربية + الزيت
                Box(modifier = Modifier.weight(0.64f).fillMaxHeight()) {
                    Column(
                        modifier = Modifier.align(Alignment.TopCenter),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .background(glassBg, RoundedCornerShape(16.dp))
                                .border(1.dp, glassBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 26.dp, vertical = 2.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("$speed", color = speedColor, fontSize = 48.sp, fontWeight = FontWeight.ExtraBold)
                                Text("km/h", color = secondaryText, fontSize = 12.sp)
                            }
                        }

                        val sweep = (speed.coerceIn(0, 180) / 180f) * 140f
                        Canvas(modifier = Modifier.width(240.dp).height(34.dp)) {
                            val arcTopLeft = Offset(10f, 4f)
                            val arcSize = Size(size.width - 20f, size.height * 2.5f)
                            drawArc(
                                color = trackColor,
                                startAngle = 200f,
                                sweepAngle = 140f,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = Stroke(width = 10f, cap = StrokeCap.Round)
                            )
                            drawArc(
                                color = if (isOverspeed) Color(0xFFFF3B30) else accentColor,
                                startAngle = 200f,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = Stroke(width = 10f, cap = StrokeCap.Round)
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
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            Icons.Default.NotificationsActive,
                            contentDescription = null,
                            tint = if (isOverspeed) Color.White else primaryText,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            "Alert: $speedLimit km/h",
                            color = if (isOverspeed) Color.White else primaryText,
                            fontSize = 12.sp,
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
                            .fillMaxHeight(0.75f)
                            .offset(y = 26.dp)
                            .clickable { onToggleLights() },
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

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .background(glassBg, RoundedCornerShape(12.dp))
                            .border(1.dp, glassBorder, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        val stateText = when {
                            speed == 0 -> "PARKED / 0 km/h"
                            isCurrentlyBraking -> "BRAKING / $speed km/h"
                            else -> "DRIVE / $speed km/h"
                        }
                        Text(
                            stateText,
                            color = if (isCurrentlyBraking) Color(0xFFFF3B30) else primaryText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .width(210.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(14.dp))
                            .clickable { onOpenSettings() }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("OIL SERVICE", color = accentColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text("${(remainingOilPercent * 100).toInt()}%", color = primaryText, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = "باقي: $remainingOilKm كم | $remainingMonths شهور",
                            color = primaryText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { remainingOilPercent },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)),
                            color = if (remainingOilPercent < 0.2f) Color(0xFFFF3B30) else accentColor,
                            trackColor = trackColor
                        )
                    }
                }
            }

            // الشريط السفلي (Dock)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(glassBg, RoundedCornerShape(22.dp))
                    .border(1.dp, glassBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { openMapsApp(context) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Navigation, contentDescription = "Maps", tint = accentColor)
                }
                IconButton(onClick = { openBluetoothPhone(context) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.PhoneInTalk, contentDescription = "Bluetooth Phone", tint = Color(0xFF00C853))
                }
                IconButton(onClick = onToggleLights, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (lightsOn) Icons.Default.DarkMode else Icons.Default.LightMode,
                        contentDescription = "Auto Lights",
                        tint = if (lightsOn) Color(0xFFFFD54F) else Color(0xFFF57C00)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.Thermostat, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                    Text("OUTSIDE 24°C", color = primaryText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = primaryText)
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
    onDismiss: () -> Unit,
    onSave: (speedLimit: Int, odometer: Int, intervalKm: Int, months: Int) -> Unit,
    onResetOil: (intervalKm: Int, months: Int) -> Unit
) {
    var speedLimit by remember { mutableFloatStateOf(currentSpeedLimit.toFloat()) }
    var odoInput by remember { mutableStateOf(currentOdometer.toString()) }
    var intervalInput by remember { mutableStateOf(currentIntervalKm.toString()) }
    var monthsInput by remember { mutableStateOf(currentMonths.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("إعدادات التنبيه والزيت") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Speed Limit Alert: ${speedLimit.toInt()} km/h", fontWeight = FontWeight.Bold)
                Slider(value = speedLimit, onValueChange = { speedLimit = it }, valueRange = 40f..180f)
                OutlinedTextField(
                    value = odoInput,
                    onValueChange = { odoInput = it.filter { c -> c.isDigit() } },
                    label = { Text("عداد الكيلومترات الحالي (ODO كم)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = intervalInput,
                    onValueChange = { intervalInput = it.filter { c -> c.isDigit() } },
                    label = { Text("مسافة غيار الزيت (كم)") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = monthsInput,
                    onValueChange = { monthsInput = it.filter { c -> c.isDigit() } },
                    label = { Text("مدة غيار الزيت (بالشهور)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    speedLimit.toInt(),
                    odoInput.toIntOrNull() ?: currentOdometer,
                    intervalInput.toIntOrNull() ?: currentIntervalKm,
                    monthsInput.toIntOrNull() ?: currentMonths
                )
            }) { Text("حفظ") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    onResetOil(
                        intervalInput.toIntOrNull() ?: currentIntervalKm,
                        monthsInput.toIntOrNull() ?: currentMonths
                    )
                }) { Text("تم غيار الزيت") }
                TextButton(onClick = onDismiss) { Text("إلغاء") }
            }
        }
    )
}
