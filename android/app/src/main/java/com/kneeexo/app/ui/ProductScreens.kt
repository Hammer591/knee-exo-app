package com.kneeexo.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kneeexo.app.ConsoleActions
import com.kneeexo.app.ConsoleState
import com.kneeexo.app.DemoScene
import com.kneeexo.app.LinkPhase
import com.kneeexo.app.Peer
import com.kneeexo.app.R
import com.kneeexo.app.RuntimeState

@Composable
internal fun HomeScreen(
    state: ConsoleState,
    device: () -> Unit,
    runtime: () -> Unit,
    telemetry: () -> Unit,
    config: () -> Unit,
    diagnostics: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(PanelShape).background(SurfaceDark).border(1.dp, Outline, PanelShape)
            .clickable(role = Role.Button, onClick = device).heightIn(min = 69.dp)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(Symbol.DEVICE, Lime, 24)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(state.selected?.displayName() ?: "未选择设备", color = White,
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Small("扫描 / 切换设备")
        }
        Badge(if (state.scanning) "扫描中" else phaseLabel(state.phase), if (state.scanning) Amber else phaseColor(state.phase))
        Glyph(Symbol.ARROW, Muted, 15)
    }
    ProductHero()
    if (state.runtime == RuntimeState.FAULT) {
        Panel {
            Index("运行告警", Coral)
            SectionTitle(if (state.demo) "模拟快照报告整机故障" else "设备报告整机故障")
            Small("进入运行状态查看标定详情，或在诊断页检查故障位。")
        }
    }
    Entry(Symbol.RUNTIME, "运行与标定", runtimeLabel(state.runtime), runtime, if (state.demo) "演示" else null)
    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Index("快速概览", Teal)
                SectionTitle("数据链路")
            }
            Badge(dataLabel(state), dataColor(state))
        }
        DataRow("活动配置版本", revision(state.revision), numeric = true)
        DataRow("蓝牙会话", if (state.session > 0) "#${state.session}" else "—", numeric = true)
    }
    Entry(Symbol.WAVE, "实时遥测", "大腿、腰部、电机与助力", telemetry)
    Entry(Symbol.CONFIG, "只读配置", "上升、下降参数与版本校验", config)
    Entry(Symbol.DIAG, "系统诊断", "收包计数、故障位与连接日志", diagnostics)
}

@Composable
private fun ProductHero() {
    val base = Color(0xFF1D3026)
    Box(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 286.dp).clip(PanelShape).background(base)
            .border(1.dp, Color(0xFF4C6250), PanelShape),
    ) {
        Box(Modifier.matchParentSize()) {
            Image(
                painterResource(R.drawable.kneeexo_hero), "膝关节外骨骼实拍：腰带、双侧绑带及膝关节电机模块",
                Modifier.align(Alignment.CenterEnd).fillMaxWidth(.64f).fillMaxHeight(),
                alignment = Alignment.CenterEnd, contentScale = ContentScale.FillHeight,
            )
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to base, .33f to base, .50f to base.copy(alpha = .85f),
                .68f to base.copy(alpha = .12f), 1f to Color.Transparent,
            )))
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to Color(0x32203128), .55f to Color.Transparent, 1f to Color(0xBB101A15),
            )))
            Canvas(Modifier.matchParentSize()) {
                val x = size.width * .07f
                val top = size.height * .16f
                val length = 9.dp.toPx()
                for (i in 0..13) {
                    val y = top + (size.height * .65f / 13) * i
                    drawLine(Lime.copy(alpha = if (i % 3 == 0) .43f else .22f), Offset(x, y),
                        Offset(x + if (i % 3 == 0) length else length * .45f, y), 1.dp.toPx())
                }
            }
        }
        Column(
            Modifier.defaultMinSize(minHeight = 286.dp).fillMaxWidth(.65f)
                .padding(start = 44.dp, end = 5.dp, top = 22.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Index("01 / 双侧平台", Lime)
            Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("膝关节\n外骨骼", Modifier.semantics { heading() }, color = White, fontWeight = FontWeight.ExtraBold,
                    fontSize = 37.sp, lineHeight = 42.sp)
                Small("蓝牙遥测工作台", Color(0xFFD0DED3))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(16.dp).height(2.dp).background(Lime))
                Index("设备实拍", Teal)
            }
        }
    }
}

private fun Peer.displayName() = name.ifBlank { "未命名设备" }

@Composable
internal fun DeviceScreen(state: ConsoleState, actions: ConsoleActions) {
    PageTitle("01 / 蓝牙链路", "设备管理", "发现附近的兼容设备，选择一台连接或切换。")
    if (state.demo) {
        Panel {
            Badge("演示环境", Amber)
            Small("扫描、切换与连接仅操作模拟设备，不发起蓝牙请求。")
        }
    }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Index("当前目标", Teal)
                SectionTitle(state.selected?.displayName() ?: "未选择设备")
            }
            Badge(phaseLabel(state.phase), phaseColor(state.phase))
        }
        if (state.status.isNotBlank()) Small(state.status)
        state.selected?.let { selected ->
            DataRow("扫描地址", selected.address, numeric = true)
            DataRow("整机 ID", if (state.demo) "演示标识未提供" else "未提供 · 旧版兼容")
            DataRow("最近发现信号", "${selected.rssi} dBm", numeric = true)
        }
        if (state.dataMode) {
            DataRow("协商 MTU", "${state.mtu} B", numeric = true)
            DataRow("数据状态", dataLabel(state), dataColor(state))
        }
        if (state.selected != null) {
            when (state.phase) {
                LinkPhase.CONNECTED -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryAction("刷新快照", actions::refresh, Modifier.weight(1f))
                    SecondaryAction("断开连接", actions::disconnect, Modifier.weight(1f))
                }
                LinkPhase.CONNECTING, LinkPhase.DISCOVERING, LinkPhase.RETRYING ->
                    SecondaryAction("取消连接", actions::disconnect, Modifier.fillMaxWidth())
                else -> PrimaryAction("重新连接", actions::reconnect, Modifier.fillMaxWidth())
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Column(Modifier.weight(1f)) {
            SectionTitle("附近设备")
            Small(if (state.scanning) "正在扫描 · ${state.peers.size} 台" else "${state.peers.size} 台候选设备")
        }
        if (state.scanning) SecondaryAction("停止扫描", actions::stopScan)
        else PrimaryAction("扫描设备", actions::scan)
    }
    if (state.peers.isEmpty()) Panel {
        SectionTitle(if (state.scanning) "正在查找设备" else "尚未发现设备")
        Small(if (state.scanning) "请让外骨骼保持上电并靠近手机。" else "请开启蓝牙，点按扫描设备并按系统提示授权。")
    } else {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.peers.forEach { peer ->
                val selected = state.selected?.address == peer.address
                val busy = state.phase == LinkPhase.CONNECTING || state.phase == LinkPhase.DISCOVERING || state.phase == LinkPhase.RETRYING
                val enabled = !(selected && (state.linked || busy))
                Row(
                    Modifier.fillMaxWidth().clip(PanelShape).background(if (selected) SurfaceRaised else SurfaceDark)
                        .border(1.dp, if (selected) Teal.copy(alpha = .65f) else Outline, PanelShape)
                        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) { actions.connect(peer) }
                        .heightIn(min = 76.dp).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Glyph(Symbol.DEVICE, if (selected) Teal else Muted, 21)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(peer.displayName(), color = White, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Small("${peer.address} · ${peer.rssi} dBm")
                    }
                    Small(when {
                        selected && state.linked -> "已连接"
                        selected && busy -> "当前目标"
                        selected -> "重新连接"
                        state.linked || busy -> "切换"
                        else -> "连接"
                    }, if (enabled || selected) Teal else Muted)
                }
            }
        }
        Small("选择其他设备会结束当前会话，并清空旧设备的快照和配置。")
    }
    DevicePhoto()
}

@Composable
private fun DevicePhoto() {
    Panel {
        Index("02 / 设备实拍", Teal)
        SectionTitle("整机与佩戴布局")
        Image(
            painterResource(R.drawable.kneeexo_detail), "全身人台佩戴 KneeEXO 外骨骼，腰带连接双侧膝部模块",
            Modifier.fillMaxWidth().height(286.dp).clip(RoundedCornerShape(13.dp)).background(Ink),
            contentScale = ContentScale.Fit,
        )
        Small("图中为 KneeEXO 产品样机，不用于辨识当前连接的设备。")
    }
}

private val sceneLabels = mapOf(
    DemoScene.STANDBY to "待机", DemoScene.WAIT_STAND to "静立准备", DemoScene.COLLECT to "采集周期",
    DemoScene.READY to "候选就绪", DemoScene.CONFIRMED to "候选已确认", DemoScene.ACTIVE to "配置已生效",
    DemoScene.FAILED to "标定失败", DemoScene.FAULT to "整机故障", DemoScene.RECONNECTING to "连接恢复",
    DemoScene.SWITCHED to "设备切换", DemoScene.LEGACY to "旧版兼容", DemoScene.STALE to "遥测过期",
)

@Composable
internal fun RuntimeScreen(state: ConsoleState, actions: ConsoleActions) {
    PageTitle("05 / 运行状态", "运行与标定", "蓝牙会话、整机运行、标定阶段分别显示。")
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Index("整机状态", Teal)
                SectionTitle(runtimeLabel(state.runtime))
            }
            Badge(phaseLabel(state.phase), phaseColor(state.phase))
        }
        if (state.runtime == null) {
            Small(if (state.dataMode) "当前数据源未提供整机状态。旧版固件的逻辑使能、地形与力矩字段不能用于推断整机状态。"
            else "连接后，仅在设备提供整机状态时显示。此处不根据遥测推断整机状态。")
        }
        DataRow("活动配置版本", revision(state.revision), numeric = true)
        DataRow("遥测状态", dataLabel(state), dataColor(state))
    }
    Panel {
        Index("上升标定", Teal)
        val calibration = state.calibration
        if (calibration == null) {
            SectionTitle("未收到标定信息")
            Small("本应用只读，不启动或确认实机标定；下降尚无 KVPC 标定结果。")
        } else {
            val stage = calibration.stage
            val confirmed = stage == DemoScene.CONFIRMED || calibration.applied
            val stageName = if (stage == DemoScene.ACTIVE && !calibration.applied) "等待生效确认" else sceneLabels.getValue(stage)
            val stageColor = if (stage == DemoScene.FAILED) Coral else if (calibration.applied) Teal else Amber
            SectionTitle(stageName)
            DataRow("当前阶段", stageName, stageColor)
            DataRow("左侧有效周期", "${calibration.leftCycles}", numeric = true)
            DataRow("右侧有效周期", "${calibration.rightCycles}", numeric = true)
            DataRow("候选窗口", calibration.candidate?.takeIf(String::isNotBlank) ?: "未提供")
            DataRow("候选确认", when {
                confirmed -> "已确认"
                stage == DemoScene.READY -> "待确认"
                else -> "未报告确认"
            }, if (confirmed) Teal else Muted)
            DataRow("配置生效", if (calibration.applied) "已生效" else "未报告生效", if (calibration.applied) Teal else Amber)
            calibration.reason?.takeIf(String::isNotBlank)?.let { DataRow("设备报告原因", it, stageColor) }
            Small("候选确认不等于保存或生效。下降尚无 KVPC 标定结果。")
        }
    }
    Panel {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .toggleable(value = state.demo, role = Role.Switch, onValueChange = actions::setDemo)
                .heightIn(min = 52.dp).padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                SectionTitle("演示模式")
                Small("仅模拟状态与数据，不向实机发送控制指令。")
            }
            Switch(checked = state.demo, onCheckedChange = null)
        }
        if (state.demo) {
            Index("切换模拟场景", Amber)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                DemoScene.entries.chunked(2).forEach { scenes ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        scenes.forEach { scene ->
                            val active = scene == state.demoScene
                            val shape = RoundedCornerShape(11.dp)
                            Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                                .background(if (active) Lime else SurfaceRaised).border(1.dp, Outline, shape)
                                .selectable(active, role = Role.RadioButton) { actions.demoScene(scene) }.padding(7.dp),
                                contentAlignment = Alignment.Center) {
                                Text(sceneLabels.getValue(scene), color = if (active) Ink else White,
                                    style = MaterialTheme.typography.labelLarge, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                            }
                        }
                        if (scenes.size < 2) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

internal fun dataLabel(state: ConsoleState) = when {
    state.dataMode && state.telemetryFresh -> "遥测新鲜"
    state.staleTelemetry -> "遥测过期"
    state.dataMode -> "等待遥测"
    else -> "无实时遥测"
}

internal fun dataColor(state: ConsoleState) = when {
    state.dataMode && state.telemetryFresh -> Teal
    state.dataMode -> Amber
    else -> Muted
}

internal val ConsoleState.staleTelemetry get() = dataMode && !telemetryFresh &&
    (ages.isNotEmpty() || revision != null || (demo && demoScene == DemoScene.STALE))
