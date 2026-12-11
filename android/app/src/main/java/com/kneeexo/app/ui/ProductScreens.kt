package com.kneeexo.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kneeexo.app.ConsoleActions
import com.kneeexo.app.ConsoleState
import com.kneeexo.app.DemoScene
import com.kneeexo.app.LinkPhase
import com.kneeexo.app.Peer
import com.kneeexo.app.R
import com.kneeexo.app.RuntimeState
import com.kneeexo.app.core.Ecp
import com.kneeexo.app.core.RuntimeControl

@Composable
internal fun HomeScreen(
    state: ConsoleState,
    actions: ConsoleActions,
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
            Small(if (state.deviceMode?.confirmed == true) "实际：${modeLabel(state.deviceMode.actual)} · 切换设备"
                else "扫描 / 切换设备")
        }
        Badge(if (state.scanning) "扫描中" else phaseLabel(state.phase), if (state.scanning) Amber else phaseColor(state.phase))
        Glyph(Symbol.ARROW, Muted, 15)
    }
    ProductHero()
    ModePanel(state, actions)
    if (state.runtime == RuntimeState.FAULT) {
        Panel {
            Index("运行告警", Coral)
            SectionTitle(if (state.demo) "模拟快照报告整机故障" else "设备报告整机故障")
            Small("进入运行状态查看标定详情，或在诊断页检查故障位。")
        }
    }
    val runtimeSummary = if (state.demo) runtimeLabel(state.runtime) else
        state.deviceMode?.takeIf { it.confirmed }?.let { "STM32 已确认：${modeLabel(it.actual)}" } ?: "查看设备模式与离线演示"
    Entry(Symbol.RUNTIME, "运行与标定", runtimeSummary, runtime, if (state.demo) "演示" else null)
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
    Entry(Symbol.CONFIG, "助力参数", "上升、下降配置 · 台架权限与回读", config)
    Entry(Symbol.DIAG, "系统诊断", "收包计数、故障位与连接日志", diagnostics)
}

@Composable
private fun ProductHero() {
    Panel {
        Index("01 / 双侧平台", Lime)
        Text("膝关节外骨骼", Modifier.semantics { heading() }, color = White,
            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.ExtraBold)
        Box(Modifier.fillMaxWidth().clip(PanelShape).background(Color(0xFF9BAFA5)), contentAlignment = Alignment.Center) {
            Image(
                painterResource(R.drawable.kneeexo_hero), "双膝外骨骼产品渲染：腰带、双侧绑带和膝关节电机模块",
                Modifier.widthIn(max = 270.dp).fillMaxWidth().aspectRatio(1086f / 1448f),
                contentScale = ContentScale.Fit,
            )
        }
        Small("双侧腰带与膝部模块 · 蓝牙遥测工作台")
    }
}

private fun modeLabel(mode: Int?) = when (mode) {
    0 -> "Idle（待机）"
    1 -> "标定"
    2 -> "助力"
    else -> "未知"
}

@Composable
private fun ModePanel(state: ConsoleState, actions: ConsoleActions) {
    var confirm by remember(state.session, state.selected?.address, state.demo) { mutableStateOf(false) }
    val mode = state.deviceMode
    val fault = state.runtime == RuntimeState.FAULT || state.power?.undervoltageLatched == true ||
        state.frames[Ecp.SYSTEM]?.let { it.telemetryFresh && it.faultMask and RuntimeControl.PROTECTION_MASK != 0 } == true
    Panel {
        Index(if (state.demo) "演示 / 运行模式" else "STM32 / 运行模式", Teal)
        SectionTitle(when {
            mode?.fresh == false -> "实际模式未知 · 状态过期"
            mode?.confirmed == true -> modeLabel(mode.actual)
            mode?.fresh == true -> "未确认 · 报告 ${modeLabel(mode.actual)}"
            !state.linked -> "未连接"
            !state.modeSupported -> "设备未提供运行模式"
            else -> "正在读取设备状态"
        })
        if (fault) Small("设备报告保护告警；不可进入助力或提交参数。", Coral)
        if (mode?.fresh == true) {
            DataRow("设备请求", modeLabel(mode.requested))
            if (mode.stmResult != RuntimeControl.OK) Small(when (mode.stmResult) {
                2 -> "STM32 会话租约已过期"
                3 -> "STM32 要求回 Idle"
                else -> "STM32 尚未确认会话"
            }, Amber)
        }
        state.pendingMode?.let { Small("等待确认：${modeLabel(it)}", Amber) }
        state.controlMessage?.let { Small(it, if (state.controlBusy) Amber else Teal) }
        if (state.controlCapabilities == null) {
            if (state.linked) Small(if (state.mtu < RuntimeControl.MTU) "未满足 ATT MTU 27，或旧固件未声明真实控制能力。" else "未声明兼容的真实控制能力，仅可读取。")
        } else {
            Small(if (state.demo) "模拟操作，不访问蓝牙。" else "仅用于输出禁能台架。离开前台会结束手机助力会话。")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryAction("请求 Idle", { actions.requestMode(state.session, RuntimeControl.IDLE) }, Modifier.weight(1f), state.canRequestIdle)
                PrimaryAction("请求助力", { confirm = true }, Modifier.weight(1f), state.canRequestAssist)
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (state.demo) "模拟请求助力？" else "请求台架助力模式？") },
            text = { Text(if (state.demo) "只更新演示状态，不发送任何蓝牙命令。" else
                "请确认无人穿戴，且驱动断电或已硬件禁能。最终结果以 STM32 确认为准。") },
            confirmButton = { TextButton(onClick = { confirm = false; actions.requestMode(state.session, RuntimeControl.ASSIST) },
                enabled = state.canRequestAssist) { Text("确认请求") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
        )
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
    if (!state.demo) ModePanel(state, actions)
    if (state.demo) Panel {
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
            Small("本应用不启动或确认实机标定；下降尚无 KVPC 标定结果。")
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
