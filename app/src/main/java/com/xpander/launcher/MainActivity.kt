package com.xpander.launcher

import android.Manifest
import android.content.Context
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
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

            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val isNightMode = hour !in 6..17
            var lightsOn by remember { mutableStateOf(isNightMode) }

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
                        onToggleLights = { lightsOn = !lightsOn },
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

    val drawableName = when {
        speed == 0 && lightsOn -> "xpander_parked_on"
        speed == 0 -> "xpander_parked_off"
        isBraking -> "xpander_drive_brake"
        lightsOn -> "xpander_drive_on"
        else -> "xpander_drive_off"
    }
    val imageResId = remember(drawableName) {
        context.resources.getIdentifier(drawableName, "drawable", context.packageName)
    }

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
                durationMillis = if (speed > 0) (1400 - (speed.coerceIn(0, 120) * 8)).coerceAtLeast(300) else 5000,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "road_phase"
    )

    val accentCyan = Color(0xFF4CE3FF)
    val speedColor = if (isOverspeed) Color(0xFFFF3B30).copy(alpha = flashAlpha) else accentCyan
    val glassBg = Color(0x220D1F33)
    val glassBorder = Color(0x3D80D8FF)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF0E2B44), Color(0xFF050B12)),
                    center = Offset(900f, 350f),
                    radius = 950f
                )
            )
    ) {
        // الإضاءة المحيطية + الشارع المتحرك مع السرعة
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        if (isOverspeed) Color(0x33FF3B30) else Color(0x334CE3FF),
                        Color.Transparent
                    )
                ),
                radius = size.height * 0.65f,
                center = Offset(size.width * 0.72f, size.height * 0.55f)
            )

            if (speed > 0) {
                val vanishX = size.width * 0.70f
                val vanishY = size.height * 0.34f
                val roadLeftBottom = size.width * 0.34f
                val roadRightBottom = size.width * 1.06f

                val roadPath = Path().apply {
                    moveTo(vanishX - 24f, vanishY)
                    lineTo(vanishX + 24f, vanishY)
                    lineTo(roadRightBottom, size.height)
                    lineTo(roadLeftBottom, size.height)
                    close()
                }
                drawPath(
                    path = roadPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color(0x284CE3FF), Color(0x5506101B)),
                        startY = vanishY,
                        endY = size.height
                    )
                )

                val lineColor = if (isOverspeed) Color(0x88FF3B30) else Color(0x884CE3FF)
                drawLine(lineColor, Offset(vanishX - 24f, vanishY), Offset(roadLeftBottom, size.height), strokeWidth = 4f)
                drawLine(lineColor, Offset(vanishX + 24f, vanishY), Offset(roadRightBottom, size.height), strokeWidth = 4f)

                val dashes = 6
                for (i in 0 until dashes) {
                    val t1 = ((i.toFloat() / dashes) + roadPhase / dashes).coerceIn(0f, 1f)
                    val t2 = (t1 + 0.08f).coerceIn(0f, 1f)
                    val y1 = vanishY + (size.height - vanishY) * (t1 * t1)
                    val y2 = vanishY + (size.height - vanishY) * (t2 * t2)
                    val alpha = (t1 * 0.9f).coerceIn(0.1f, 0.85f)
                    drawLine(
                        color = Color(0xFFFFFFFF).copy(alpha = alpha),
                        start = Offset(vanishX, y1),
                        end = Offset(vanishX, y2),
                        strokeWidth = 2f + t1 * 6f,
                        cap = StrokeCap.Round
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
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
                            .background(Color(0x284CE3FF))
                            .border(1.dp, glassBorder, RoundedCornerShape(24.dp))
                            .clickable { onPlayDua() }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.GraphicEq, contentDescription = null, tint = accentCyan, modifier = Modifier.size(18.dp))
                        Text("دعاء السفر", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                    Text("24°C", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Icon(Icons.Default.Wifi, contentDescription = null, tint = Color.LightGray, modifier = Modifier.size(18.dp))
                    Icon(Icons.Default.Bluetooth, contentDescription = null, tint = Color.LightGray, modifier = Modifier.size(18.dp))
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
                        Text(currentTime, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(currentDate, color = Color(0xFFB3E5FC), fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("XPANDER", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
                    Icon(Icons.Default.VolumeUp, contentDescription = null, tint = Color.LightGray, modifier = Modifier.size(18.dp))
                    Icon(Icons.Default.Notifications, contentDescription = null, tint = Color.LightGray, modifier = Modifier.size(18.dp))
                }
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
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
                            .clickable {
                                context.packageManager
                                    .getLaunchIntentForPackage("com.google.android.apps.maps")
                                    ?.let { context.startActivity(it) }
                            }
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
                                    .background(Color(0x334CE3FF), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Navigation, contentDescription = null, tint = accentCyan, modifier = Modifier.size(20.dp))
                            }
                            Column {
                                Text("Google Maps", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                Text("اضغط لفتح الخرائط والملاحة", color = Color(0xFFB3E5FC), fontSize = 11.sp)
                            }
                        }

                        Canvas(modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 6.dp)) {
                            drawLine(Color(0x22FFFFFF), Offset(0f, size.height * 0.5f), Offset(size.width, size.height * 0.5f), 2f)
                            drawLine(Color(0x22FFFFFF), Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height), 2f)
                            drawLine(accentCyan, Offset(size.width * 0.2f, size.height * 0.9f), Offset(size.width * 0.5f, size.height * 0.5f), 6f, cap = StrokeCap.Round)
                            drawLine(accentCyan, Offset(size.width * 0.5f, size.height * 0.5f), Offset(size.width * 0.8f, size.height * 0.2f), 6f, cap = StrokeCap.Round)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("GPS Active", color = accentCyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            Text("ODO: $odometerKm km", color = Color.LightGray, fontSize = 11.sp)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.75f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(glassBg)
                            .border(1.dp, glassBorder, RoundedCornerShape(18.dp))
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
                                    .background(Color(0x33FFFFFF), RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.MusicNote, contentDescription = null, tint = accentCyan, modifier = Modifier.size(22.dp))
                            }
                            Column {
                                Text("Media & Bluetooth", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                Text("Ready to play", color = Color.LightGray, fontSize = 11.sp)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .background(Color.White, CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, tint = Color(0xFF050B12), modifier = Modifier.size(22.dp))
                            }
                            Icon(Icons.Default.SkipNext, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                        }
                    }
                }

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
                                Text("km/h", color = Color(0xFFB3E5FC), fontSize = 12.sp)
                            }
                        }

                        val sweep = (speed.coerceIn(0, 180) / 180f) * 140f
                        Canvas(modifier = Modifier.width(240.dp).height(34.dp)) {
                            val arcTopLeft = Offset(10f, 4f)
                            val arcSize = Size(size.width - 20f, size.height * 2.5f)
                            drawArc(
                                color = Color(0x33FFFFFF),
                                startAngle = 200f,
                                sweepAngle = 140f,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = Stroke(width = 10f, cap = StrokeCap.Round)
                            )
                            drawArc(
                                color = if (isOverspeed) Color(0xFFFF3B30) else accentCyan,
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
                            .background(if (isOverspeed) Color(0x88FF3B30) else glassBg)
                            .border(1.dp, if (isOverspeed) Color(0xFFFF3B30) else glassBorder, RoundedCornerShape(12.dp))
                            .clickable { onOpenSettings() }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                        Text("Alert: $speedLimit km/h", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }

                    // انتقال احترافي (Fade + Scale) عند الوقوف أو تشغيل/إطفاء النور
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
                            isBraking -> "BRAKING / $speed km/h"
                            else -> "DRIVE / $speed km/h"
                        }
                        Text(stateText, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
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
                            Text("OIL SERVICE", color = accentCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Text("${(remainingOilPercent * 100).toInt()}%", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = "باقي: $remainingOilKm كم | $remainingMonths شهور",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { remainingOilPercent },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)),
                            color = if (remainingOilPercent < 0.2f) Color(0xFFFF3B30) else accentCyan,
                            trackColor = Color(0x33FFFFFF)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(glassBg, RoundedCornerShape(22.dp))
                    .border(1.dp, glassBorder, RoundedCornerShape(22.dp))
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = {
                    context.packageManager
                        .getLaunchIntentForPackage("com.google.android.apps.maps")
                        ?.let { context.startActivity(it) }
                }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Navigation, contentDescription = null, tint = accentCyan)
                }
                IconButton(onClick = onPlayDua, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.GraphicEq, contentDescription = null, tint = Color.White)
                }
                IconButton(onClick = onToggleLights, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (lightsOn) Icons.Default.LightMode else Icons.Default.DarkMode,
                        contentDescription = null,
                        tint = if (lightsOn) Color(0xFFFFD54F) else Color.White
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Default.Thermostat, contentDescription = null, tint = accentCyan, modifier = Modifier.size(18.dp))
                    Text("OUTSIDE 24°C", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Settings, contentDescription = null, tint = Color.White)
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
