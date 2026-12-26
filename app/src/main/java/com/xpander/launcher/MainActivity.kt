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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
                    (fadeIn(tween(700)) + scaleIn(initialScale = 0.94f, animationSpec = tween(700))) togetherWith
                        (fadeOut(tween(650)) + scaleOut(targetScale = 1.05f, animationSpec = tween(650)))
                },
                label = "splash_to_dashboard"
            ) { splashVisible ->
                if (splashVisible) {
                    WelcomeSplashScreen(
                        durationSeconds = 5,
                        onReplayDua = { playTravelDua() },
                        onFinished = { showSplash = false }
                    )
                } else {
                    XpanderDashboard(
                        speed = speedKmh.intValue,
                        isBraking = isBraking.value,
                        isOverspeed = isOverspeed,
                        speedLimit = speedLimit,
                        odometerKm = currentOdometerKm.doubleValue.toInt(),
                        remainingOilKm = remainingOilKm.doubleValue.toInt(),
                        remainingOilPercent = remainingOilPercent.floatValue,
                        remainingMonths = oilTracker.getRemainingMonths(),
                        isNightMode = isNightMode,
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
            .background(Brush.radialGradient(listOf(Color(0xFF13293D), Color(0xFF060B11))))
            .padding(32.dp)
    ) {
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "MITSUBISHI MOTORS",
                color = Color(0xFF4CE3FF),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp
            )
            Text(
                text = "Welcome, Dr. Ahmed",
                color = Color.White,
                fontSize = 36.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "مرحباً د. أحمد",
                color = Color(0xFFE0F4FF),
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0x24FFFFFF)),
                shape = RoundedCornerShape(20.dp)
            ) {
                Text(
                    text = TRAVEL_DUA_TEXT,
                    color = Color.White,
                    fontSize = 21.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)
                )
            }
        }

        Row(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onReplayDua) {
                Text("إعادة دعاء السفر", color = Color(0xFF4CE3FF), fontSize = 16.sp)
            }
            Text("جاري الدخول خلال ${secondsLeft}ث", color = Color.LightGray, fontSize = 15.sp)
            Button(
                onClick = onFinished,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4CE3FF)),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("دخول", color = Color(0xFF060B11), fontWeight = FontWeight.Bold)
            }
        }
    }
}

private enum class CarVisualState {
    PARKED_OFF,
    PARKED_ON,
    DRIVE_OFF,
    DRIVE_ON,
    DRIVE_BRAKE
}

@Composable
fun XpanderDashboard(
    speed: Int,
    isBraking: Boolean,
    isOverspeed: Boolean,
    speedLimit: Int,
    odometerKm: Int,
    remainingOilKm: Int,
    remainingOilPercent: Float,
    remainingMonths: Int,
    isNightMode: Boolean,
    lightsOn: Boolean,
    onPlayDua: () -> Unit,
    onToggleLights: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    var currentTime by remember { mutableStateOf("") }
    var currentDate by remember { mutableStateOf("") }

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

    val carState = when {
        speed == 0 && lightsOn -> CarVisualState.PARKED_ON
        speed == 0 -> CarVisualState.PARKED_OFF
        isBraking -> CarVisualState.DRIVE_BRAKE
        lightsOn -> CarVisualState.DRIVE_ON
        else -> CarVisualState.DRIVE_OFF
    }

    val drawableName = when (carState) {
        CarVisualState.PARKED_OFF -> "xpander_parked_off"
        CarVisualState.PARKED_ON -> "xpander_parked_on"
        CarVisualState.DRIVE_OFF -> "xpander_drive_off"
        CarVisualState.DRIVE_ON -> "xpander_drive_on"
        CarVisualState.DRIVE_BRAKE -> "xpander_drive_brake"
    }

    val imageResId = remember(drawableName) {
        context.resources.getIdentifier(drawableName, "drawable", context.packageName)
    }

    val infiniteTransition = rememberInfiniteTransition(label = "flash")
    val flashAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isOverspeed) 0.2f else 1f,
        animationSpec = infiniteRepeatable(tween(350), RepeatMode.Reverse),
        label = "alpha"
    )
    val speedColor = if (isOverspeed) Color(0xFFFF2A2A).copy(alpha = flashAlpha) else Color(0xFF4CE3FF)

    val bgColors = when {
        speed == 0 -> listOf(Color(0xFF0A111A), Color(0xFF101F2E))
        isNightMode -> listOf(Color(0xFF060B12), Color(0xFF102236))
        else -> listOf(Color(0xFF1F3852), Color(0xFF395D80))
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(bgColors))
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = onPlayDua,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0x334CE3FF)),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Text("دعاء السفر", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                Text("24°C", color = Color.LightGray, fontSize = 16.sp)
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(currentTime, color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Text(currentDate, color = Color.LightGray, fontSize = 12.sp)
            }

            Text("XPANDER", color = Color(0xFF4CE3FF), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier.weight(0.42f),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(
                    modifier = Modifier
                        .weight(1.2f)
                        .fillMaxWidth()
                        .clickable {
                            context.packageManager
                                .getLaunchIntentForPackage("com.google.android.apps.maps")
                                ?.let { context.startActivity(it) }
                        },
                    colors = CardDefaults.cardColors(containerColor = Color(0x28FFFFFF)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                        Text("خرائط GPS (اضغط للفتح)", color = Color.White, fontSize = 18.sp)
                    }
                }

                Card(
                    modifier = Modifier.weight(0.8f).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0x28FFFFFF)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                        Text("مشغل الموسيقى والبلوتوث", color = Color.White, fontSize = 16.sp)
                    }
                }
            }

            Column(
                modifier = Modifier.weight(0.58f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Box(
                        modifier = Modifier
                            .background(Color(0x33000000), RoundedCornerShape(18.dp))
                            .padding(horizontal = 28.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("$speed", color = speedColor, fontSize = 54.sp, fontWeight = FontWeight.ExtraBold)
                            Text("km/h", color = Color.LightGray, fontSize = 14.sp)
                        }
                    }

                    Card(
                        modifier = Modifier.clickable { onOpenSettings() },
                        colors = CardDefaults.cardColors(
                            containerColor = if (isOverspeed) Color(0x66FF2A2A) else Color(0x28FFFFFF)
                        ),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(
                            text = "Speed Alert: $speedLimit km/h",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clickable { onToggleLights() },
                    contentAlignment = Alignment.Center
                ) {
                    Crossfade(
                        targetState = imageResId,
                        animationSpec = tween(500),
                        label = "car_state"
                    ) { resId ->
                        val carScale by animateFloatAsState(
                            targetValue = if (speed > 0) 1.04f else 0.98f,
                            animationSpec = tween(500),
                            label = "car_scale"
                        )
                        if (resId != 0) {
                            Image(
                                painter = painterResource(id = resId),
                                contentDescription = "Xpander",
                                modifier = Modifier.fillMaxSize().scale(carScale).padding(4.dp)
                            )
                        } else {
                            val label = when (carState) {
                                CarVisualState.PARKED_ON -> "وضع الوقوف (النور شغال)"
                                CarVisualState.PARKED_OFF -> "وضع الوقوف (النور مطفي)"
                                CarVisualState.DRIVE_BRAKE -> "حركة - فرامل منورة!"
                                CarVisualState.DRIVE_ON -> "حركة (نور شغال)"
                                CarVisualState.DRIVE_OFF -> "حركة (نور مطفي)"
                            }
                            Text(label, color = Color(0xFF4CE3FF), fontSize = 18.sp)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0x33000000)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        val stateText = when {
                            speed == 0 -> "PARKED / 0 km/h"
                            isBraking -> "BRAKING / $speed km/h"
                            else -> "DRIVE / $speed km/h"
                        }
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Text(stateText, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text("ODO: $odometerKm km", color = Color(0xFF4CE3FF), fontSize = 12.sp)
                        }
                    }

                    Card(
                        modifier = Modifier.clickable { onOpenSettings() }.width(230.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0x334CE3FF)),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                            Text(
                                text = "OIL SERVICE • ${(remainingOilPercent * 100).toInt()}%",
                                color = Color(0xFF4CE3FF),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "باقي: $remainingOilKm كم | $remainingMonths شهور",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { remainingOilPercent },
                                modifier = Modifier.fillMaxWidth().height(6.dp),
                                color = if (remainingOilPercent < 0.2f) Color.Red else Color(0xFF4CE3FF),
                                trackColor = Color(0x33FFFFFF)
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0x28FFFFFF), RoundedCornerShape(24.dp))
                .padding(vertical = 6.dp, horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onToggleLights) {
                Text(if (lightsOn) "إطفاء النور" else "تشغيل النور", color = Color.White)
            }
            Text("OUTSIDE TEMP 24°C", color = Color(0xFF4CE3FF), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = onOpenSettings) {
                Text("الإعدادات", color = Color.White)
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
                Text(
                    text = "Speed Limit Alert: ${speedLimit.toInt()} km/h",
                    fontWeight = FontWeight.Bold
                )
                Slider(
                    value = speedLimit,
                    onValueChange = { speedLimit = it },
                    valueRange = 40f..180f
                )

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
            }) {
                Text("حفظ")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    onResetOil(
                        intervalInput.toIntOrNull() ?: currentIntervalKm,
                        monthsInput.toIntOrNull() ?: currentMonths
                    )
                }) {
                    Text("تم غيار الزيت")
                }
                TextButton(onClick = onDismiss) {
                    Text("إلغاء")
                }
            }
        }
    )
}
