package com.kneeexo.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color as AndroidColor
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.kneeexo.app.ConsoleActions
import com.kneeexo.app.ConsoleState
import com.kneeexo.app.LinkPhase
import com.kneeexo.app.RuntimeState
import com.kneeexo.app.core.Ecp
import java.util.Locale

internal val Ink = Color(0xFF101612)
internal val SurfaceDark = Color(0xFF1A241E)
internal val SurfaceRaised = Color(0xFF25332A)
internal val Outline = Color(0xFF394A3F)
internal val White = Color(0xFFF2F7EF)
internal val Muted = Color(0xFFBBCABD)
internal val Lime = Color(0xFFD5F792)
internal val Teal = Color(0xFF99E7CF)
internal val Amber = Color(0xFFFFD391)
internal val Coral = Color(0xFFFFACA7)
internal val PanelShape = RoundedCornerShape(20.dp)

private val ConsoleColors = darkColorScheme(
    primary = Lime, onPrimary = Ink, primaryContainer = SurfaceRaised, onPrimaryContainer = Lime,
    secondary = Teal, onSecondary = Ink, secondaryContainer = SurfaceRaised, onSecondaryContainer = Teal,
    background = Ink, onBackground = White, surface = SurfaceDark, onSurface = White,
    surfaceVariant = SurfaceRaised, onSurfaceVariant = Muted, outline = Outline,
    error = Coral, onError = Ink,
)

internal enum class Symbol { MARK, HOME, DEVICE, WAVE, CONFIG, DIAG, RUNTIME, ARROW, BACK }
private enum class Page(val label: String, val symbol: Symbol) {
    HOME("首页", Symbol.HOME), DEVICE("设备", Symbol.DEVICE), TELEMETRY("遥测", Symbol.WAVE),
    CONFIG("配置", Symbol.CONFIG), DIAG("诊断", Symbol.DIAG), RUNTIME("运行状态", Symbol.RUNTIME),
}
internal val Streams = listOf(Ecp.THIGH to "大腿", Ecp.WAIST to "腰部", Ecp.MOTOR to "电机", Ecp.ASSIST to "助力")

@Composable
fun KneeExoApp(state: ConsoleState, actions: ConsoleActions) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var stream by rememberSaveable { mutableIntStateOf(Ecp.THIGH) }
    val requestedStream = stream.takeIf { page == Page.TELEMETRY }
    val currentActions by rememberUpdatedState(actions)
    LaunchedEffect(requestedStream) { currentActions.viewStream(requestedStream) }
    BackHandler(page != Page.HOME) { page = Page.HOME }
    val stateHolder = rememberSaveableStateHolder()
    DarkSystemBars()
    MaterialTheme(colorScheme = ConsoleColors) {
        Column(
            Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            ConsoleBar(state.demo, page == Page.RUNTIME) { page = Page.HOME }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                stateHolder.SaveableStateProvider(if (page == Page.TELEMETRY) "${page.name}-$stream" else page.name) {
                    Column(
                        Modifier.widthIn(max = 660.dp).fillMaxSize().verticalScroll(rememberScrollState())
                            .padding(horizontal = 18.dp).padding(top = 12.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when (page) {
                            Page.HOME -> HomeScreen(
                                state, actions, device = { page = Page.DEVICE }, runtime = { page = Page.RUNTIME },
                                telemetry = { page = Page.TELEMETRY }, config = { page = Page.CONFIG },
                                diagnostics = { page = Page.DIAG },
                            )
                            Page.DEVICE -> DeviceScreen(state, actions)
                            Page.TELEMETRY -> TelemetryScreen(state, actions, stream) { stream = it }
                            Page.CONFIG -> ConfigScreen(state, actions)
                            Page.DIAG -> DiagnosticsScreen(state, actions)
                            Page.RUNTIME -> RuntimeScreen(state, actions)
                        }
                    }
                }
            }
            ConsoleNavigation(if (page == Page.RUNTIME) Page.HOME else page) { page = it }
        }
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

@Suppress("DEPRECATION")
@Composable
private fun DarkSystemBars() {
    val window = LocalContext.current.activity()?.window ?: return
    SideEffect {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = AndroidColor.TRANSPARENT
            window.navigationBarColor = AndroidColor.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    }
}

@Composable
private fun ConsoleBar(demo: Boolean, showBack: Boolean, back: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 5.dp).heightIn(min = 57.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showBack) {
            TextButton(onClick = back, contentPadding = PaddingValues(horizontal = 9.dp), modifier = Modifier.heightIn(min = 48.dp)) {
                Glyph(Symbol.BACK, Lime, 17); Spacer(Modifier.size(4.dp)); Text("返回")
            }
        } else {
            Box(Modifier.size(38.dp).background(Lime, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
                Glyph(Symbol.MARK, Ink, 23)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(if (showBack) "运行台" else "KneeEXO", color = White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            if (!showBack) Text("膝关节外骨骼 · 台架工作台", color = Muted, style = MaterialTheme.typography.labelSmall)
        }
        Badge(if (demo) "演示模式" else "实机模式", if (demo) Amber else Teal)
    }
}

@Composable
private fun ConsoleNavigation(selected: Page, onClick: (Page) -> Unit) {
    HorizontalDivider(color = Outline)
    Box(Modifier.fillMaxWidth().background(SurfaceDark), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 6.dp).selectableGroup()) {
            Page.entries.filterNot { it == Page.RUNTIME }.forEach { page ->
                val active = page == selected
                val color = if (active) Lime else Muted
                Column(
                    Modifier.weight(1f).heightIn(min = 62.dp).selectable(active, role = Role.Tab) { onClick(page) }
                        .padding(horizontal = 2.dp, vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier.size(width = 39.dp, height = 25.dp).background(if (active) Lime.copy(alpha = .13f) else Color.Transparent, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Glyph(page.symbol, color, 19) }
                    Text(page.label, color = color, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
internal fun Glyph(symbol: Symbol, color: Color, size: Int = 22) {
    Canvas(Modifier.size(size.dp)) {
        val factor = this.size.width / 24f
        fun line(x: Float, y: Float, x2: Float, y2: Float, width: Float = 1.7f) {
            drawLine(color, Offset(x * factor, y * factor), Offset(x2 * factor, y2 * factor), width * factor, StrokeCap.Round)
        }
        fun dot(x: Float, y: Float, r: Float = 1.25f) = drawCircle(color, r * factor, Offset(x * factor, y * factor))
        when (symbol) {
            Symbol.MARK -> {
                line(5f, 4f, 5f, 20f, 2.4f); line(5f, 12f, 13f, 4f, 2.4f); line(5f, 12f, 13f, 20f, 2.4f)
                line(15f, 8f, 19f, 12f, 2.4f); line(19f, 12f, 15f, 16f, 2.4f)
            }
            Symbol.HOME -> {
                line(3f, 11f, 12f, 4f); line(12f, 4f, 21f, 11f); line(5f, 10f, 5f, 20f)
                line(5f, 20f, 19f, 20f); line(19f, 20f, 19f, 10f)
                line(10f, 20f, 10f, 14f); line(10f, 14f, 14f, 14f); line(14f, 14f, 14f, 20f)
            }
            Symbol.DEVICE -> {
                line(4f, 7f, 9f, 7f); line(4f, 7f, 4f, 17f); line(4f, 17f, 9f, 17f)
                line(20f, 7f, 15f, 7f); line(20f, 7f, 20f, 17f); line(20f, 17f, 15f, 17f)
                line(8f, 12f, 16f, 12f); dot(12f, 7f); dot(12f, 17f)
            }
            Symbol.WAVE -> {
                line(2f, 12f, 6f, 12f); line(6f, 12f, 9f, 5f); line(9f, 5f, 14f, 19f)
                line(14f, 19f, 17f, 10f); line(17f, 10f, 19f, 12f); line(19f, 12f, 22f, 12f)
            }
            Symbol.CONFIG -> {
                for ((y, split) in listOf(6f to 9f, 12f to 15f, 18f to 11f)) {
                    line(4f, y, split - 2.5f, y); line(split + 2.5f, y, 20f, y)
                    line(split, y - 2.1f, split, y + 2.1f, 2f)
                }
            }
            Symbol.DIAG -> {
                drawRect(color, Offset(4 * factor, 4 * factor), Size(16 * factor, 16 * factor), style = Stroke(1.65f * factor))
                line(8f, 15.5f, 8f, 12f); line(12f, 15.5f, 12f, 8.5f); line(16f, 15.5f, 16f, 10.5f)
            }
            Symbol.RUNTIME -> {
                drawCircle(color, 8.5f * factor, Offset(12 * factor, 12 * factor), style = Stroke(1.65f * factor))
                line(12f, 7.5f, 12f, 12f); line(12f, 12f, 16f, 14f)
            }
            Symbol.ARROW -> { line(9f, 5f, 16f, 12f); line(16f, 12f, 9f, 19f) }
            Symbol.BACK -> { line(15f, 5f, 8f, 12f); line(8f, 12f, 15f, 19f) }
        }
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().background(SurfaceDark, PanelShape).border(1.dp, Outline, PanelShape).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun Small(text: String, color: Color = Muted) {
    Text(text, color = color, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun Index(text: String, color: Color = Lime) {
    Text(text, color = color, fontSize = 11.sp, letterSpacing = 1.25.sp, fontWeight = FontWeight.Bold)
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, Modifier.semantics { heading() }, color = White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

@Composable
internal fun PageTitle(index: String, title: String, copy: String) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 3.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Index(index)
        Text(title, Modifier.semantics { heading() }, color = White, fontSize = 29.sp,
            lineHeight = 36.sp, letterSpacing = (-.25).sp, fontWeight = FontWeight.Bold)
        Text(copy, color = Muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun Badge(text: String, color: Color, mark: Boolean = true) {
    Row(
        Modifier.background(color.copy(alpha = .10f), RoundedCornerShape(10.dp))
            .border(1.dp, color.copy(alpha = .23f), RoundedCornerShape(10.dp)).padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (mark) Box(Modifier.size(6.dp).background(color, CircleShape))
        Text(text, color = color, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun PrimaryAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)) { Text(text, textAlign = TextAlign.Center) }
}

@Composable
internal fun SecondaryAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled = enabled, shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)) { Text(text, textAlign = TextAlign.Center) }
}

@Composable
internal fun Segments(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(Modifier.fillMaxWidth().background(SurfaceDark, shape).border(1.dp, Outline, shape)
        .padding(4.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { (id, label) ->
            val active = id == selected
            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                .background(if (active) Lime else Color.Transparent)
                .selectable(active, role = Role.Tab) { onSelect(id) }.padding(3.dp), contentAlignment = Alignment.Center) {
                Text(label, color = if (active) Ink else Muted, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
internal fun DataRow(label: String, value: String, color: Color = White, numeric: Boolean = false) {
    Column {
        HorizontalDivider(color = Outline.copy(alpha = .64f))
        Row(Modifier.fillMaxWidth().heightIn(min = 37.dp).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodyMedium)
            Text(value, Modifier.weight(1f), color = color, textAlign = TextAlign.End,
                fontFamily = if (numeric) FontFamily.Monospace else null, style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (numeric) FontWeight.SemiBold else FontWeight.Medium)
        }
    }
}

@Composable
internal fun Entry(symbol: Symbol, title: String, description: String, click: () -> Unit, detail: String? = null) {
    Row(Modifier.fillMaxWidth().clip(PanelShape).background(SurfaceDark).border(1.dp, Outline, PanelShape)
        .clickable(role = Role.Button, onClick = click).heightIn(min = 69.dp).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(39.dp).background(SurfaceRaised, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Glyph(symbol, Lime, 21)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SectionTitle(title)
            Small(description)
        }
        if (detail != null) Small(detail, Teal)
        Glyph(Symbol.ARROW, Muted, 15)
    }
}

internal fun phaseLabel(phase: LinkPhase) = when (phase) {
    LinkPhase.IDLE -> "未连接"
    LinkPhase.CONNECTING -> "连接中"
    LinkPhase.DISCOVERING -> "发现服务中"
    LinkPhase.CONNECTED -> "已连接"
    LinkPhase.RETRYING -> "正在重连"
    LinkPhase.DISCONNECTED -> "连接已断开"
    LinkPhase.ERROR -> "连接异常"
}

internal fun phaseColor(phase: LinkPhase) = when (phase) {
    LinkPhase.CONNECTED -> Teal
    LinkPhase.CONNECTING, LinkPhase.DISCOVERING, LinkPhase.RETRYING -> Amber
    LinkPhase.ERROR -> Coral
    else -> Muted
}

internal fun runtimeLabel(value: RuntimeState?) = when (value) {
    RuntimeState.INITIALIZING -> "初始化"
    RuntimeState.STANDBY -> "待机"
    RuntimeState.CALIBRATING -> "标定中"
    RuntimeState.ASSISTING -> "助力运行"
    RuntimeState.FAULT -> "故障"
    null -> "状态未提供"
}

internal val ConsoleState.linked get() = phase == LinkPhase.CONNECTED
internal val ConsoleState.dataMode get() = linked
internal fun revision(value: Long?) = value?.let { "0x%08X".format(Locale.ROOT, it) } ?: "—"
internal fun hex(value: Int, length: Int = 2) = "0x%0${length}X".format(Locale.ROOT, value)
internal fun age(value: Long?) = when {
    value == null -> "未收包"
    value < 1_000 -> "${value.coerceAtLeast(0)} ms"
    else -> "%.1f s".format(Locale.ROOT, value / 1000.0)
}
