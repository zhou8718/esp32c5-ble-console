package com.c5.glass

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private data class Palette(
    val bg1: Color, val bg2: Color, val text: Color, val dim: Color,
    val accent: Color, val ok: Color, val warn: Color, val danger: Color,
    val glass: Color, val line: Color
)

private val Dark = Palette(
    Color(0xFF070B12), Color(0xFF12233A),
    Color(0xFFF2F7FF), Color(0xFF9AA9BC),
    Color(0xFF64D2FF), Color(0xFF30D158), Color(0xFFFFD60A), Color(0xFFFF453A),
    Color(0x22FFFFFF), Color(0x33FFFFFF)
)

private val Light = Palette(
    Color(0xFFEFF4FB), Color(0xFFF9FBFF),
    Color(0xFF0B1220), Color(0xFF5D6B7E),
    Color(0xFF0A84FF), Color(0xFF248A3D), Color(0xFFB25000), Color(0xFFD70015),
    Color(0x99FFFFFF), Color(0x33000000)
)

class MainActivity : ComponentActivity() {
    private lateinit var ble: BleController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ble = BleController(this)
        if (Build.VERSION.SDK_INT >= 31) {
            val perms = mutableListOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
            if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
            requestPermissions(perms.toTypedArray(), 100)
        }
        setContent { ConsoleApp(ble) }
    }

    override fun onDestroy() {
        super.onDestroy()
        ble.close()
    }
}

@Composable
fun ConsoleApp(ble: BleController) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("c5glass", 0) }
    var dark by remember { mutableStateOf(prefs.getInt("theme", 0) == 0) }
    var tab by remember { mutableStateOf(prefs.getInt("tab", 0)) }
    var risk by remember { mutableStateOf(!prefs.getBoolean("risk", false)) }
    val c = if (dark) Dark else Light

    val brush = Brush.linearGradient(listOf(c.bg1, c.bg2))
    val paletteState = remember { mutableStateOf(c) }
    androidx.compose.runtime.SideEffect { paletteState.value = c }
    val backdrop = rememberLayerBackdrop {
        val p = paletteState.value
        drawRect(Brush.linearGradient(listOf(p.bg1, p.bg2)))
        drawCircle(p.accent.copy(alpha = 0.28f), radius = size.minDimension * 0.75f,
            center = Offset(size.width * 0.15f, size.height * 0.05f))
        drawCircle(p.danger.copy(alpha = 0.18f), radius = size.minDimension * 0.7f,
            center = Offset(size.width * 0.95f, size.height * 0.95f))
    }

    LaunchedEffect(ble.connected) {
        try {
            if (ble.connected) {
                androidx.core.content.ContextCompat.startForegroundService(
                    ctx, Intent(ctx, KeepAliveService::class.java)
                )
            } else {
                ctx.stopService(Intent(ctx, KeepAliveService::class.java))
            }
        } catch (_: Throwable) {
        }
    }
    LaunchedEffect(Unit) {
        val crash = prefs.getString("crash", null)
        if (crash != null) {
            ble.log("上次崩溃：" + crash.lineSequence().firstOrNull(), 2)
            prefs.edit().remove("crash").apply()
        }
    }

    Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(brush)) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Header(c, dark, ble) {
                dark = !dark
                prefs.edit().putInt("theme", if (dark) 0 else 1).apply()
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.weight(1f)) {
                when (tab) {
                    0 -> ControlPage(c, backdrop, ble)
                    1 -> ScanPage(c, backdrop, ble)
                    2 -> DiagPage(c, backdrop, ble) { risk = true }
                    else -> LogPage(c, backdrop, ble)
                }
            }
            if (tab == 0) ActionBar(c, backdrop, ble)
            BottomBar(c, backdrop, tab) { i ->
                tab = i
                prefs.edit().putInt("tab", i).apply()
            }
        }
    }

    if (risk) {
        RiskDialog(c, backdrop) {
            prefs.edit().putBoolean("risk", true).apply()
            risk = false
        }
    }
}

// ================================================================ widgets

@Composable
private fun GlassCard(
    c: Palette,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier
            .fillMaxWidth()
            .drawBackdrop(
                backdrop = backdrop,
                shape = { RoundedCornerShape(24.dp) },
                effects = { blur(8.dp.toPx()) }
            )
            .padding(16.dp),
        content = content
    )
}

@Composable
private fun GlassButton(
    c: Palette,
    backdrop: Backdrop,
    text: String,
    primary: Boolean = false,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val tint = when {
        danger -> c.danger.copy(alpha = 0.55f)
        primary -> c.accent.copy(alpha = 0.55f)
        else -> c.glass
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.955f else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = 700f)
    )
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .height(46.dp)
            .clip(RoundedCornerShape(16.dp))
            .drawBackdrop(
                backdrop = backdrop,
                shape = { RoundedCornerShape(16.dp) },
                effects = { blur(6.dp.toPx()); lens(10.dp.toPx(), 20.dp.toPx()) }
            )
            .background(tint)
            .clickable(interactionSource = interaction, indication = null) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text,
            style = TextStyle(
                color = if (danger) Color.White else c.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BusyBar(c: Palette, busy: String?) {
    if (busy == null) return
    var phase by remember { mutableStateOf(0f) }
    LaunchedEffect(busy) {
        while (true) {
            withFrameMillis { t -> phase = ((t % 1200L) / 1200f) }
        }
    }
    Column {
        Label(c, busy, 10, c.accent)
        Canvas(Modifier.fillMaxWidth().height(3.dp)) {
            drawRoundRect(
                color = c.dim.copy(alpha = 0.25f),
                cornerRadius = CornerRadius(size.height / 2f)
            )
            val w = size.width * 0.3f
            val x = (size.width + w) * phase - w
            drawRoundRect(
                color = c.accent,
                topLeft = Offset(x, 0f),
                size = Size(w, size.height),
                cornerRadius = CornerRadius(size.height / 2f)
            )
        }
    }
}

@Composable
private fun Label(c: Palette, text: String, size: Int = 12, color: Color = c.dim) {
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp))
}

@Composable
private fun Toggle(c: Palette, backdrop: Backdrop, label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .drawBackdrop(
                backdrop = backdrop,
                shape = { RoundedCornerShape(14.dp) },
                effects = { blur(5.dp.toPx()) }
            )
            .background(c.glass)
            .clickable { onChange(!on) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicText(
            label,
            style = TextStyle(color = c.text, fontSize = 13.sp),
            modifier = Modifier.weight(1f)
        )
        Box(
            Modifier
                .size(width = 42.dp, height = 24.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (on) c.accent else c.dim.copy(alpha = 0.35f)),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
        ) {
            Box(
                Modifier.padding(horizontal = 3.dp).size(18.dp)
                    .clip(RoundedCornerShape(9.dp)).background(Color.White)
            )
        }
    }
}

@Composable
private fun Field(c: Palette, value: String, hint: String, onChange: (String) -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(14.dp))
            .background(c.glass).padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = TextStyle(color = c.text, fontSize = 14.sp),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    BasicText(hint, style = TextStyle(color = c.dim, fontSize = 13.sp))
                }
                inner()
            }
        )
    }
}

// ================================================================ header / nav

@Composable
private fun Header(c: Palette, dark: Boolean, ble: BleController, onTheme: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            "C5 控制台",
            style = TextStyle(color = c.text, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        )
        Spacer(Modifier.weight(1f))
        BasicText(
            if (dark) "☀" else "☾",
            style = TextStyle(color = c.dim, fontSize = 18.sp),
            modifier = Modifier.clickable { onTheme() }.padding(8.dp)
        )
        Box(
            Modifier.clip(RoundedCornerShape(14.dp)).background(c.glass)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            BasicText(
                (if (ble.connected) "● " else "○ ") + ble.connText,
                style = TextStyle(
                    color = if (ble.connected) c.ok else c.dim,
                    fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                )
            )
        }
    }
}

@Composable
private fun BottomBar(c: Palette, backdrop: Backdrop, tab: Int, onTab: (Int) -> Unit) {
    val items = listOf("控制", "扫描", "诊断", "日志")
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var widthPx by remember { mutableStateOf(0) }
    var dragging by remember { mutableStateOf(false) }
    var dragVel by remember { mutableStateOf(0f) }
    var lastT by remember { mutableStateOf(0L) }
    val pos = remember { Animatable(0f) }
    val stretch = remember { Animatable(0f) }
    val stepPx = if (widthPx > 0) widthPx.toFloat() / items.size else 1f

    LaunchedEffect(widthPx, tab, dragging) {
        if (!dragging && widthPx > 0) {
            val target = tab.coerceIn(0, items.size - 1) * stepPx
            if (abs(target - pos.value) > stepPx * 0.25f) {
                // A small elastic pulse makes a tap feel like a physical nudge.
                stretch.snapTo(minOf(stepPx * 0.12f, abs(target - pos.value) * 0.4f))
                scope.launch {
                    stretch.animateTo(0f, spring(dampingRatio = 0.35f, stiffness = 220f))
                }
            }
            pos.animateTo(target, spring(dampingRatio = 0.55f, stiffness = 380f))
        }
    }

    val center = pos.value
    val wPx = stepPx + stretch.value
    val hDp = (40f - (stretch.value / stepPx) * 4f).coerceIn(34f, 40f).dp
    val lensPx = with(density) { 8.dp.toPx() } + stretch.value * 0.05f
    val active = (center / stepPx).roundToInt().coerceIn(0, items.size - 1)

    Box(
        Modifier.fillMaxWidth().padding(top = 8.dp)
            .drawBackdrop(
                backdrop = backdrop,
                shape = { RoundedCornerShape(24.dp) },
                effects = { blur(10.dp.toPx()) }
            )
            .background(c.glass)
    ) {
        Box(
            Modifier.fillMaxWidth().padding(6.dp)
                .onSizeChanged { widthPx = it.width }
                .pointerInput(stepPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { off ->
                            dragging = true
                            dragVel = 0f
                            lastT = System.nanoTime()
                            scope.launch {
                                pos.snapTo(off.x.coerceIn(0f, stepPx * (items.size - 1)))
                            }
                        },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            val now = System.nanoTime()
                            val dt = ((now - lastT) / 1_000_000_000f).coerceAtLeast(0.001f)
                            lastT = now
                            dragVel = dragVel * 0.6f + (amount / dt) * 0.4f
                            scope.launch {
                                pos.snapTo((pos.value + amount).coerceIn(0f, stepPx * (items.size - 1)))
                                stretch.snapTo(
                                    (abs(amount) * 1.6f + stretch.value * 0.55f)
                                        .coerceIn(0f, stepPx * 0.45f)
                                )
                            }
                        },
                        onDragEnd = {
                            dragging = false
                            val idx = (pos.value / stepPx).roundToInt().coerceIn(0, items.size - 1)
                            onTab(idx)
                            scope.launch {
                                stretch.animateTo(
                                    0f,
                                    spring(dampingRatio = 0.32f, stiffness = 240f),
                                    initialVelocity = -dragVel * 0.12f
                                )
                            }
                        },
                        onDragCancel = {
                            dragging = false
                            scope.launch {
                                stretch.animateTo(0f, spring(dampingRatio = 0.4f, stiffness = 300f))
                            }
                        }
                    )
                }
        ) {
            Box(
                Modifier
                    .offset { androidx.compose.ui.unit.IntOffset(
                        (center - wPx / 2f).roundToInt(), 0
                    ) }
                    .width(with(density) { wPx.toDp() })
                    .height(hDp)
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { RoundedCornerShape(16.dp) },
                        effects = { blur(6.dp.toPx()); lens(lensPx, 16.dp.toPx()) }
                    )
                    .background(c.accent.copy(alpha = 0.34f))
            )
            Row(Modifier.fillMaxWidth()) {
                items.forEachIndexed { i, label ->
                    Box(
                        Modifier.weight(1f).height(40.dp).clickable { onTab(i) },
                        contentAlignment = Alignment.Center
                    ) {
                        BasicText(
                            label,
                            style = TextStyle(
                                color = if (i == active) c.accent else c.dim,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        )
                    }
                }
            }
        }
    }
}
@Composable
private fun ActionBar(c: Palette, backdrop: Backdrop, ble: BleController) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        GlassButton(c, backdrop, "停止", danger = true, modifier = Modifier.weight(1f)) { ble.stop() }
        Spacer(Modifier.width(8.dp))
        GlassButton(c, backdrop, "开始攻击", primary = true, modifier = Modifier.weight(1f)) {
            ble.start(0)
        }
    }
}

// ================================================================ pages

@Composable
private fun ControlPage(c: Palette, backdrop: Backdrop, ble: BleController) {
    var targetInput by remember { mutableStateOf("") }
    var duration by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        GlassCard(c, backdrop) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    if (ble.running) "运行中" else "停止",
                    style = TextStyle(
                        color = if (ble.running) c.danger else c.text,
                        fontSize = 24.sp, fontWeight = FontWeight.Bold
                    )
                )
                Spacer(Modifier.weight(1f))
                BasicText(
                    if (ble.mode == "eapol") "EAPOL" else "Deauth",
                    style = TextStyle(color = c.accent, fontSize = 12.sp),
                    modifier = Modifier.clip(RoundedCornerShape(12.dp))
                        .background(c.glass).padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
            BasicText(
                "${if (ble.running) ble.ppsEma.toLong() else 0} pps",
                style = TextStyle(color = c.text, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            )
            Label(c, "已发送 ${ble.sent}   失败 ${ble.fail}")
            Label(c, "平均 ${if (ble.ppsN > 0) ble.ppsSum / ble.ppsN else 0} · 峰值 ${ble.ppsPeak}")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(c, "更新于 ${(System.currentTimeMillis() - ble.lastUpdate) / 1000}s 前", 12, c.dim)
                Spacer(Modifier.weight(1f))
                BasicText(
                    "刷新",
                    style = TextStyle(color = c.accent, fontSize = 11.sp),
                    modifier = Modifier.clickable { ble.ping() }.padding(4.dp)
                )
            }
            Spacer(Modifier.height(8.dp))
            GlassButton(c, backdrop, if (ble.connected) "断开" else "连接设备", primary = !ble.connected) {
                if (ble.connected) ble.disconnect() else ble.startConnect()
            }
        }

        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Label(c, "本次会话", 11, c.dim)
            val dur = if (ble.sessionStart == 0L) 0 else
                ((if (ble.running) System.currentTimeMillis() else ble.sessionEnd) - ble.sessionStart) / 1000
            Label(c, "时长 %02d:%02d   发送 %d   平均 %d pps   峰值 %d pps".format(
                dur / 60, dur % 60, ble.sent - ble.sessionBase,
                if (ble.ppsN > 0) ble.ppsSum / ble.ppsN else 0, ble.ppsPeak
            ), 11, c.text)
            Label(c, "目标 ${ble.target.ifEmpty { "未设置" }}   BSSID ${ble.bssids.size} 个   定向客户端 ${ble.matched}", 11, c.dim)
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth()) {
            Metric(c, "温度", if (ble.temp.isNaN()) "—" else "%.1f℃".format(ble.temp), Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Metric(c, "客户端", if (ble.apClients < 0) "—" else "${ble.apClients}", Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            Metric(c, "空闲堆", "${ble.heap / 1024}K / ${ble.minHeap / 1024}K", Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Metric(c, "运行", "%d:%02d".format(ble.runningTime / 60, ble.runningTime % 60), Modifier.weight(1f))
        }

        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Label(c, "目标客户端", 11, c.dim)
            Spacer(Modifier.height(6.dp))
            Field(c, targetInput, "aa:bb:cc:dd:ee:ff") { targetInput = it }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                GlassButton(c, backdrop, "设置", primary = true, modifier = Modifier.weight(1f)) {
                    if (targetInput.isNotBlank()) ble.setTargetMac(targetInput.trim())
                }
                Spacer(Modifier.width(8.dp))
                GlassButton(c, backdrop, "清除", modifier = Modifier.weight(1f)) { ble.clearTarget() }
            }
        }

        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(c, "攻击 BSSID（${ble.bssids.size}）", 11, c.dim)
                Spacer(Modifier.weight(1f))
                BasicText("清空", style = TextStyle(color = c.danger, fontSize = 11.sp),
                    modifier = Modifier.clickable { ble.clearBssids() })
            }
            ble.bssids.forEachIndexed { i, b ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label(c, b.ssid.ifEmpty { "(未知 SSID)" }, 12, c.text)
                        BasicText(
                            "${b.mac}   ch${b.ch}",
                            style = TextStyle(color = c.dim, fontSize = 10.sp)
                        )
                    }
                    BasicText("删除", style = TextStyle(color = c.danger, fontSize = 11.sp),
                        modifier = Modifier.clickable { ble.delBssid(i) }.padding(6.dp))
                }
            }
            if (ble.bssids.isEmpty()) Label(c, "还没有 BSSID，去扫描页添加", 11)
        }

        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Label(c, "攻击选项", 11, c.dim)
            Spacer(Modifier.height(6.dp))
            Toggle(c, backdrop, "广播模式（无需目标）", ble.bcast) { ble.setBroadcast(it) }
            Spacer(Modifier.height(6.dp))
            Toggle(c, backdrop, "定向 + 广播同发", ble.mix) { ble.setMixMode(it) }
            Spacer(Modifier.height(6.dp))
            Toggle(c, backdrop, "对全部客户端定向", ble.allSta) { ble.setAllClients(it) }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                GlassButton(c, backdrop, "模式：" + if (ble.mode == "eapol") "EAPOL" else "Deauth",
                    modifier = Modifier.weight(1f)) {
                    ble.setAttackMode(if (ble.mode == "eapol") "deauth" else "eapol")
                }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    Field(c, duration, "自动停止秒") { duration = it }
                }
            }
            Spacer(Modifier.height(6.dp))
            GlassButton(c, backdrop, "按设定时长启动", modifier = Modifier.fillMaxWidth()) {
                ble.start(duration.toIntOrNull() ?: 0)
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun Metric(c: Palette, label: String, value: String, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(c.glass).padding(12.dp)
    ) {
        Label(c, label, 10)
        BasicText(value, style = TextStyle(color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun ScanPage(c: Palette, backdrop: Backdrop, ble: BleController) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val phone = remember { mutableStateListOf<PhoneAp>() }
    var phoneStatus by remember { mutableStateOf("") }
    var band by remember { mutableStateOf(0) }
    var showCh by remember { mutableStateOf(false) }
    var actionAp by remember { mutableStateOf<Ap?>(null) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        if (res.values.all { it }) {
            runPhoneScan(ctx, phone) { phoneStatus = it; ble.log(it) }
        } else {
            ble.log("缺少 Wi-Fi 权限", 2)
        }
    }
    val apGroups = ble.aps.filter {
        band == 0 || (band == 1 && it.ch <= 14) || (band == 2 && it.ch > 14)
    }.groupBy { it.ssid }
    val phoneGroups = phone.groupBy { it.ssid }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            GlassCard(c, backdrop) {
                Label(c, "设备扫描", 11, c.dim)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    GlassButton(c, backdrop, "本信道", modifier = Modifier.weight(1f)) {
                        ble.scanAps(false) {}
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassButton(c, backdrop, "全信道", primary = true, modifier = Modifier.weight(1f)) {
                        ble.scanAps(true) {}
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    GlassButton(c, backdrop, "发现客户端", modifier = Modifier.weight(1f)) {
                        ble.scanStations(0) {}
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassButton(c, backdrop, "仅 ch${ble.ch}", modifier = Modifier.weight(1f)) {
                        ble.scanStations(ble.ch) {}
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    listOf("全部", "2.4G", "5G").forEachIndexed { i, l ->
                        BasicText(
                            l,
                            style = TextStyle(
                                color = if (band == i) c.accent else c.dim,
                                fontSize = 11.sp, fontWeight = FontWeight.SemiBold
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (band == i) c.accent.copy(alpha = 0.22f) else Color.Transparent)
                                .clickable { band = i }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    BasicText(
                        "信道 ${ble.ch}",
                        style = TextStyle(color = c.accent, fontSize = 11.sp),
                        modifier = Modifier.clickable { showCh = true }.padding(4.dp)
                    )
                }
                BusyBar(c, ble.busy)
                val vis = ble.aps.filter {
                    band == 0 || (band == 1 && it.ch <= 14) || (band == 2 && it.ch > 14)
                }
                Label(
                    c,
                    "${vis.size} 个 AP · 2.4G ${vis.count { it.ch <= 14 }} / 5G ${vis.count { it.ch > 14 }}" +
                        " · 最强 ${vis.maxOfOrNull { it.rssi } ?: -120} dBm",
                    10
                )
                Label(
                    c,
                    vis.groupingBy { it.ch }.eachCount().entries
                        .sortedByDescending { it.value }.take(4)
                        .joinToString("  ") { "ch${it.key}×${it.value}" },
                    10
                )
            }
        }
        item {
            Spacer(Modifier.height(10.dp))
            GlassCard(c, backdrop) {
                Label(c, "手机扫描（先扫后发）", 11, c.dim)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    GlassButton(c, backdrop, "手机扫描 Wi-Fi", primary = true, modifier = Modifier.weight(1f)) {
                        if (!PhoneWifi.hasPermission(ctx)) {
                            permLauncher.launch(PhoneWifi.permissions())
                        } else {
                            runPhoneScan(ctx, phone) { phoneStatus = it; ble.log(it) }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    GlassButton(c, backdrop, "清空", modifier = Modifier.weight(1f)) {
                        phone.clear()
                        phoneStatus = ""
                    }
                }
                Label(c, phoneStatus.ifEmpty { "扫到后可让设备校验并加入攻击列表" }, 10)
            }
        }
        phoneGroups.forEach { (ssid, list) ->
            item {
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Label(c, (ssid.ifEmpty { "(隐藏)" }) + "  ×" + list.size, 13, c.text)
                    Spacer(Modifier.weight(1f))
                    BasicText(
                        "全部加入",
                        style = TextStyle(color = c.accent, fontSize = 11.sp),
                        modifier = Modifier.clickable {
                            ble.addGroup(list.map { Ap(it.ssid, it.mac, it.ch, it.rssi, it.auth) }, false) {}
                        }.padding(6.dp)
                    )
                }
            }
            items(list) { p ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label(c, p.ssid.ifEmpty { "(隐藏)" }, 12, c.text)
                        BasicText(
                            "${p.mac}  ch${p.ch}  ${p.auth}  ${p.rssi}dBm",
                            style = TextStyle(color = c.dim, fontSize = 10.sp)
                        )
                    }
                    GlassButton(c, backdrop, "→设备", modifier = Modifier.width(66.dp)) {
                        ble.verifyAdd(p.mac, p.ch, p.ssid) {}
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label(c, "客户端发现（${ble.stas.size}）", 11, c.dim)
                Spacer(Modifier.weight(1f))
                BasicText(
                    "清空",
                    style = TextStyle(color = c.danger, fontSize = 11.sp),
                    modifier = Modifier.clickable { ble.stas.clear() }.padding(6.dp)
                )
            }
        }
        items(ble.stas) { s ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(c, s.ssid.ifEmpty { "(未知 SSID)" }, 12, c.text)
                    BasicText(
                        "${s.mac}  AP ${s.bssid}  ch${s.ch}  ${s.rssi}dBm",
                        style = TextStyle(color = c.dim, fontSize = 10.sp)
                    )
                }
                GlassButton(c, backdrop, "监控", modifier = Modifier.width(58.dp)) {
                    if (ble.watchOn) ble.stopWatch() else ble.watch(s.mac)
                }
                Spacer(Modifier.width(6.dp))
                GlassButton(c, backdrop, "目标", modifier = Modifier.width(58.dp)) {
                    ble.setTargetMac(s.mac)
                }
            }
        }
        apGroups.forEach { (ssid, list) ->
            val rogue = list.map { it.mac.take(8).lowercase() }.distinct().size > 1
            item {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Label(c, (ssid.ifEmpty { "(隐藏)" }) + "  ×" + list.size, 13, c.text)
                    if (rogue) {
                        BasicText(
                            " ⚠疑似克隆",
                            style = TextStyle(color = c.danger, fontSize = 10.sp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    BasicText(
                        "全部加入",
                        style = TextStyle(color = c.accent, fontSize = 10.sp),
                        modifier = Modifier.clickable { ble.addGroup(list, false) {} }.padding(5.dp)
                    )
                    BasicText(
                        "一键攻击",
                        style = TextStyle(color = c.danger, fontSize = 10.sp),
                        modifier = Modifier.clickable { ble.quickSsidAttack(list) { _, _ -> } }.padding(5.dp)
                    )
                }
            }
            items(list) { a ->
                GlassCard(c, backdrop, Modifier.padding(vertical = 3.dp).clickable { actionAp = a }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Label(c, a.mac, 12, c.text)
                            BasicText(
                                "ch${a.ch}  ${a.auth}  ${a.rssi}dBm",
                                style = TextStyle(color = c.dim, fontSize = 10.sp)
                            )
                        }
                        GlassButton(c, backdrop, "PMF", modifier = Modifier.width(54.dp)) {
                            ble.rsn(a.mac, a.ch) {}
                        }
                        Spacer(Modifier.width(6.dp))
                        GlassButton(c, backdrop, "加入", primary = true, modifier = Modifier.width(58.dp)) {
                            ble.addBssid(a.mac, a.ch, a.ssid)
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(14.dp)) }
    }

    if (showCh) {
        ChannelDialog(c, backdrop, ble.ch, onClose = { showCh = false }) { picked ->
            ble.setChannelCmd(picked)
            showCh = false
        }
    }
    actionAp?.let { ap ->
        ApActionDialog(c, backdrop, ap, ble) { actionAp = null }
    }
}

private fun runPhoneScan(
    ctx: android.content.Context,
    out: MutableList<PhoneAp>,
    onStatus: (String) -> Unit
) {
    if (!PhoneWifi.hasPermission(ctx)) {
        onStatus("缺少 Wi-Fi 权限")
        return
    }
    if (!PhoneWifi.locationEnabled(ctx)) {
        onStatus("请开启定位服务")
        PhoneWifi.locationSettings(ctx)
        return
    }
    onStatus("扫描中…")
    val list = PhoneWifi.scan(ctx)
    out.clear()
    out.addAll(list)
    onStatus("手机扫到 ${list.size} 个")
}
@Composable
private fun ChannelDialog(
    c: Palette,
    backdrop: Backdrop,
    current: Int,
    onClose: () -> Unit,
    onPick: (Int) -> Unit
) {
    Dialog(onDismissRequest = onClose) {
        GlassCard(c, backdrop) {
            Label(c, "选择信道（当前 $current）", 15, c.text)
            Spacer(Modifier.height(8.dp))
            val chans = (1..13) + listOf(36, 40, 44, 48, 52, 56, 60, 64, 149, 153, 157, 161, 165)
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(chans.chunked(5)) { row ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        row.forEach { chn ->
                            GlassButton(
                                c, backdrop, "$chn",
                                primary = chn == current,
                                modifier = Modifier.weight(1f)
                            ) { onPick(chn) }
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ApActionDialog(
    c: Palette,
    backdrop: Backdrop,
    ap: Ap,
    ble: BleController,
    onClose: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Dialog(onDismissRequest = onClose) {
        GlassCard(c, backdrop) {
            Label(c, ap.ssid.ifEmpty { "(隐藏网络)" }, 16, c.text)
            Label(c, ap.mac, 11)
            Spacer(Modifier.height(10.dp))
            GlassButton(c, backdrop, "设为目标客户端", primary = true, modifier = Modifier.fillMaxWidth()) {
                ble.setTargetMac(ap.mac)
                onClose()
            }
            Spacer(Modifier.height(6.dp))
            GlassButton(c, backdrop, "加入攻击 BSSID", modifier = Modifier.fillMaxWidth()) {
                ble.addBssid(ap.mac, ap.ch, ap.ssid)
                onClose()
            }
            Spacer(Modifier.height(6.dp))
            GlassButton(c, backdrop, "检查 PMF / RSN", modifier = Modifier.fillMaxWidth()) {
                ble.rsn(ap.mac, ap.ch) {}
                onClose()
            }
            Spacer(Modifier.height(6.dp))
            GlassButton(c, backdrop, "复制 BSSID", modifier = Modifier.fillMaxWidth()) {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("bssid", ap.mac))
                ble.log("已复制 ${ap.mac}")
                onClose()
            }
            Spacer(Modifier.height(6.dp))
            GlassButton(c, backdrop, "广播攻击此 AP", danger = true, modifier = Modifier.fillMaxWidth()) {
                ble.broadcastAttackAp(ap.mac, ap.ch, ap.ssid)
                onClose()
            }
        }
    }
}

@Composable
private fun DiagPage(c: Palette, backdrop: Backdrop, ble: BleController, onRisk: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var beaconCh by remember { mutableStateOf("36") }
    var beaconN by remember { mutableStateOf("8") }
    var beaconList by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        GlassCard(c, backdrop) {
            Label(c, "设备信息", 11, c.dim)
            Label(c, "版本   c5-app ${ble.ver}", 11, c.text)
            Label(c, "信道   ${ble.ch}", 11, c.text)
            Label(c, "功率   ${ble.txp / 4} dBm", 11, c.text)
            Label(c, "监控   ${if (ble.watchOn) ble.watchText else "关"}", 11, c.text)
            Label(c, "目标   ${ble.target.ifEmpty { "未设置" }}", 11, c.text)
            Label(c, "更新   ${(System.currentTimeMillis() - ble.lastUpdate) / 1000}s 前", 10)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                GlassButton(c, backdrop, "定位目标", modifier = Modifier.weight(1f)) {
                    if (ble.target.isNotEmpty()) ble.findSta(ble.target)
                }
                Spacer(Modifier.width(8.dp))
                GlassButton(c, backdrop, if (ble.watchOn) "停止监控" else "监控目标",
                    modifier = Modifier.weight(1f)) {
                    if (ble.watchOn) ble.stopWatch() else if (ble.target.isNotEmpty()) ble.watch(ble.target)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Label(c, "发射功率", 11, c.dim)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                listOf(20, 16, 12, 8).forEachIndexed { i, dbm ->
                    GlassButton(c, backdrop, "$dbm dBm",
                        primary = ble.txp / 4 == dbm,
                        modifier = Modifier.weight(1f)) { ble.setTxPower(dbm * 4) }
                    if (i < 3) Spacer(Modifier.width(6.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            Toggle(c, backdrop, "断开蓝牙时自动停止攻击", ble.guard) { ble.setGuardMode(it) }
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Label(c, "Deauth 检测", 11, c.dim)
            Toggle(c, backdrop, "被动监听 deauth / disassoc", ble.detectOn) { ble.detect(it) }
            Label(c, "累计 ${ble.detectTotal} 帧 · ${ble.detectRate} 帧/s", 11, c.text)
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Label(c, "Beacon 泛洪（实验）", 11, c.dim)
            Label(c, if (ble.beaconOn) "运行中 · ${ble.beaconSsids} SSID · ch${ble.beaconCh} · 已发 ${ble.beaconTotal}"
            else "未运行", 11, if (ble.beaconOn) c.warn else c.dim)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                Box(Modifier.weight(1f)) { Field(c, beaconCh, "信道") { beaconCh = it } }
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) { Field(c, beaconN, "数量") { beaconN = it } }
            }
            Spacer(Modifier.height(6.dp))
            Field(c, beaconList, "自定义 SSID（逗号分隔，可空）") { beaconList = it }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                GlassButton(c, backdrop, "开始泛洪", primary = true, modifier = Modifier.weight(1f)) {
                    ble.beaconStart(beaconCh.toIntOrNull() ?: 36, beaconN.toIntOrNull() ?: 8, beaconList)
                }
                Spacer(Modifier.width(8.dp))
                GlassButton(c, backdrop, "停止", danger = true, modifier = Modifier.weight(1f)) {
                    ble.beaconStop()
                }
            }
            Label(c, "会占用 Wi-Fi 射频并干扰同信道设备，仅限授权测试", 10, c.warn)
        }
        Spacer(Modifier.height(10.dp))
        GlassCard(c, backdrop) {
            Label(c, "设备热点（AP）", 11, c.dim)
            Toggle(c, backdrop, "开启热点 c5-deauth", ble.apOn) { ble.setHotspot(it) }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth()) {
                GlassButton(c, backdrop, "风险提示", modifier = Modifier.weight(1f)) { onRisk() }
                Spacer(Modifier.width(8.dp))
                GlassButton(c, backdrop, "重启设备", danger = true, modifier = Modifier.weight(1f)) {
                    ble.reboot()
                }
            }
            Spacer(Modifier.height(8.dp))
            GlassButton(c, backdrop, "导出扫描结果 CSV", modifier = Modifier.fillMaxWidth()) {
                ble.exportCsv(ctx) { path -> if (path.isNotEmpty()) ble.log("CSV：$path") }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun LogPage(c: Palette, backdrop: Backdrop, ble: BleController) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var filter by remember { mutableStateOf(0) }
    val shown = ble.logs.filter {
        when (filter) {
            1 -> it.level == 1
            2 -> it.level >= 2
            else -> true
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf("全部", "警告", "错误").forEachIndexed { i, label ->
                BasicText(
                    label,
                    style = TextStyle(
                        color = if (filter == i) c.accent else c.dim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (filter == i) c.accent.copy(alpha = 0.22f) else Color.Transparent)
                        .clickable { filter = i }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            Spacer(Modifier.weight(1f))
            BasicText(
                "复制",
                style = TextStyle(color = c.accent, fontSize = 11.sp),
                modifier = Modifier.clickable {
                    val text = ble.logs.joinToString("\n") { "${it.time}  ${it.msg}" }
                    val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("c5log", text))
                    ble.log("日志已复制")
                }.padding(6.dp)
            )
            BasicText(
                "清空",
                style = TextStyle(color = c.danger, fontSize = 11.sp),
                modifier = Modifier.clickable { ble.logs.clear() }.padding(6.dp)
            )
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.weight(1f)) {
            items(shown) { l ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    BasicText(
                        l.time,
                        style = TextStyle(color = c.dim, fontSize = 10.sp),
                        modifier = Modifier.width(62.dp)
                    )
                    BasicText(
                        l.msg,
                        style = TextStyle(
                            color = if (l.level >= 2) c.danger else if (l.level == 1) c.warn else c.text,
                            fontSize = 11.sp
                        )
                    )
                }
            }
        }
    }
}
@Composable
private fun RiskDialog(c: Palette, backdrop: Backdrop, onAccept: () -> Unit) {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false)) {
        GlassCard(c, backdrop) {
            BasicText("风险提示与使用条款",
                style = TextStyle(color = c.text, fontSize = 18.sp, fontWeight = FontWeight.Bold))
            Spacer(Modifier.height(10.dp))
            Label(
                c,
                "本工具仅可用于你拥有或已获得明确授权的网络与设备的安全测试。\n\n" +
                    "1. 未经授权对他人 Wi-Fi 发起断开、泛洪等行为，可能违反《网络安全法》等法律法规。\n" +
                    "2. 攻击会中断正常网络，影响范围不可控。\n" +
                    "3. Beacon 泛洪、热点等功能干扰性强，仅限隔离实验环境。\n" +
                    "4. 使用后果由使用者自行承担。",
                12, c.text
            )
            Spacer(Modifier.height(12.dp))
            GlassButton(c, backdrop, "我已了解并同意", primary = true, modifier = Modifier.fillMaxWidth()) {
                onAccept()
            }
        }
    }
}
