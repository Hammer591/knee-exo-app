package com.kneeexo.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kneeexo.app.ConsoleActions
import com.kneeexo.app.ConsoleState
import com.kneeexo.app.core.Ecp
import com.kneeexo.app.core.Frame
import com.kneeexo.app.core.RuntimeControl
import java.util.Locale

private data class Field(val index: Int, val label: String, val unit: String, val decimals: Int = 2)
private data class Group(val title: String, val fields: List<Field>)
private data class Channel(val title: String, val rate: String, val groups: List<Group>)

private val Channels = mapOf(
    Ecp.THIGH to Channel("双侧大腿 IMU", "10 Hz", listOf(
        Group("左侧大腿", listOf(Field(0, "俯仰角", "°"), Field(1, "X 轴加速度", "g", 3),
            Field(2, "Y 轴加速度", "g", 3), Field(3, "Z 轴加速度", "g", 3))),
        Group("右侧大腿", listOf(Field(4, "俯仰角", "°"), Field(5, "X 轴加速度", "g", 3),
            Field(6, "Y 轴加速度", "g", 3), Field(7, "Z 轴加速度", "g", 3))),
    )),
    Ecp.WAIST to Channel("腰部 IMU 与气压", "10 Hz", listOf(
        Group("三轴姿态与运动", listOf(Field(0, "X 轴角度", "°"), Field(1, "Y 轴角度", "°"),
            Field(2, "Z 轴角度", "°"), Field(3, "X 轴加速度", "g", 3), Field(4, "Y 轴加速度", "g", 3),
            Field(5, "Z 轴加速度", "g", 3))),
        Group("气压测高", listOf(Field(6, "原始气压", "Pa"), Field(7, "滤波气压", "Pa"),
            Field(8, "估计高度", "cm"))),
    )),
    Ecp.MOTOR to Channel("双侧电机反馈", "20 Hz", listOf(
        Group("左侧电机", listOf(Field(0, "反馈角度", "rad", 3), Field(1, "转速", "rpm"), Field(2, "Iq 电流", "mA"))),
        Group("右侧电机", listOf(Field(3, "反馈角度", "rad", 3), Field(4, "转速", "rpm"), Field(5, "Iq 电流", "mA"))),
    )),
    Ecp.ASSIST to Channel("助力控制器", "20 Hz", listOf(
        Group("膝关节与步态", listOf(Field(0, "左侧标定膝角", "°"), Field(1, "右侧标定膝角", "°"),
            Field(4, "左侧归一化相位", "", 3), Field(5, "右侧归一化相位", "", 3))),
        Group("控制器设定值", listOf(Field(2, "左侧目标力矩", "N·m"), Field(3, "右侧目标力矩", "N·m"),
            Field(6, "地形助力缩放", "", 3))),
    )),
)

@Composable
internal fun TelemetryScreen(state: ConsoleState, actions: ConsoleActions, stream: Int, onStream: (Int) -> Unit) {
    PageTitle("02 / ECP-V1 数据流", "实时遥测", "显示当前通道的快照；未收到、过期或无效的数值不会沿用。")
    Segments(Streams, stream, onStream)
    val channel = Channels.getValue(stream)
    val frame = state.frames[stream]
    val elapsed = state.ages[stream]
    val live = state.dataMode && state.telemetryFresh && frame?.telemetryFresh == true
    val badge = when {
        !state.dataMode -> "未连接"
        live -> "快照新鲜"
        state.staleTelemetry || elapsed != null -> "快照过期"
        else -> "等待收包"
    }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Index("特征 0${stream} / 目标 ${channel.rate}", Teal)
                SectionTitle(channel.title)
            }
            Badge(badge, when { live -> Teal; state.dataMode -> Amber; else -> Muted })
        }
        if (state.linked && !state.demo && state.mtu < 103) {
            Small("当前 MTU ${state.mtu} B。仅订阅系统状态与本页选中的数据流。", Amber)
        }
        DataRow("距最近收包", age(elapsed), numeric = elapsed != null)
        if (!live) {
            Small(when {
                !state.dataMode -> "请先在设备页扫描并连接，或前往运行状态开启演示。"
                state.staleTelemetry || elapsed != null -> "等待新的有效数据，不显示历史读数。"
                else -> "已选择当前通道，正在等待首个有效快照。"
            })
            if (state.linked) SecondaryAction("刷新快照", actions::refresh, Modifier.fillMaxWidth())
        }
    }
    for (group in channel.groups) Panel {
        SectionTitle(group.title)
        for (field in group.fields) {
            val value = if (live) frame?.validValue(field.index) else null
            ValueRow(field, value, if (live) "无效" else "—")
        }
        if (stream == Ecp.ASSIST && group === channel.groups.last()) {
            Small("目标力矩仅为控制器设定值，不代表实际电机输出；相位与缩放无量纲。")
        }
    }
    Panel {
        SectionTitle("快照元数据")
        StatusFields(frame.takeIf { live })
        SampleFields(frame.takeIf { live })
        Small("设备时间来自 STM32 启动后的微秒计时，不是手机时间。")
    }
}

private val Parameters = listOf(
    Field(0, "刚度 K", "N·m/°", 4), Field(1, "阻尼 B", "N·m/(°/s)", 4),
    Field(2, "平衡角", "°"), Field(3, "增益系数", "", 3),
    Field(4, "窗口起点", "", 3), Field(5, "窗口终点", "", 3),
    Field(6, "退出宽度", "", 3), Field(7, "进入时间", "s", 3),
)

@Composable
internal fun ConfigScreen(state: ConsoleState, actions: ConsoleActions) {
    var selected by rememberSaveable { mutableIntStateOf(Ecp.ASCENT) }
    val ascent = state.configs[Ecp.ASCENT]
    val descent = state.configs[Ecp.DESCENT]
    val live = state.dataMode && state.telemetryFresh
    val coherent = live && state.configReady && state.revision != null &&
        ascent?.revision == state.revision && descent?.revision == state.revision
    val config = state.configs[selected]
    val editMask = if (coherent) RuntimeControl.usableMask(state.controlCapabilities, config) else 0
    // Intentionally not saveable: never carry a draft into another link, device, revision, or transaction outcome.
    var drafts by remember(state.demo, state.session, state.selected?.address, state.revision, state.controlReadEpoch, selected) {
        mutableStateOf(emptyMap<Int, String>())
    }
    val edit = RuntimeControl.validate(config, editMask, drafts)
    PageTitle("03 / 配置快照", "助力参数", "同一版本的上升、下降配置，双腿共用。台架更改仅本次上电有效。")
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Index("版本校验", Teal)
                SectionTitle(if (coherent) "两组版本已匹配" else "两组版本未确认")
            }
            Badge(if (editMask == 0) "只读" else "可预览", Lime, mark = false)
        }
        DataRow("活动版本", revision(state.revision), numeric = true)
        DataRow("上升读回版本", revision(ascent?.revision), numeric = true)
        DataRow("下降读回版本", revision(descent?.revision), numeric = true)
        Small(when {
            coherent -> "上升与下降来自同一活动版本。"
            !state.dataMode -> "连接设备后可读取两组配置。"
            !live -> "遥测不可用，暂不显示配置值。"
            !state.configReady -> "设备尚未报告同版本配置可读，请稍候。"
            ascent == null || descent == null -> "等待两组配置读回，版本匹配后显示参数。"
            else -> "读回版本不一致，请等待活动版本稳定后刷新。"
        }, if (coherent) Muted else Amber)
        state.controlMessage?.let { Small(it, if (state.controlBusy) Amber else Teal) }
        SecondaryAction("刷新配置", actions::refresh, Modifier.fillMaxWidth(), enabled = state.linked && !state.controlBusy)
    }
    Segments(listOf(Ecp.ASCENT to "上升参数", Ecp.DESCENT to "下降参数"), selected) { selected = it }
    Panel {
        SectionTitle(if (selected == Ecp.ASCENT) "上升控制参数" else "下降控制参数")
        if (coherent && config?.mismatch == true) Small("设备报告左右参数不同。本组读数仅代表左侧。", Amber)
        for (field in Parameters) {
            val value = if (coherent) config?.validValue(field.index) else null
            val absent = when {
                !coherent -> "—"
                config?.readable != true -> "不可读"
                config.supportedMask and (1 shl field.index) == 0 -> "不支持"
                else -> "无效"
            }
            ValueRow(field, value, absent)
            if (value != null && editMask and (1 shl field.index) != 0) {
                val proposed = drafts[field.index] ?: value.toString()
                OutlinedTextField(
                    value = proposed, onValueChange = { if (it.length <= 16) drafts = drafts + (field.index to it) },
                    modifier = Modifier.fillMaxWidth(), label = { Text("新${field.label}（归一化相位）") },
                    supportingText = { Text(edit.errors[field.index] ?: "当前 $value → 新值 $proposed") },
                    isError = field.index in edit.errors, singleLine = true, enabled = !state.controlBusy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                )
            }
        }
        Small("增益无量纲；窗口起点、终点与退出宽度均使用归一化相位。")
        if (editMask != 0) {
            Small("台架规则：−0.08 < 起点 < 0.15；0.24 < 终点 < 0.48。")
            edit.combinedError?.let { Small(it, Coral) }
            if (!state.canSubmitConfig) Small("提交需要新鲜、无保护告警的确认 Idle，并且没有未决操作。", Amber)
            PrimaryAction(if (state.demo) "模拟提交并回读" else "提交并回读确认", {
                state.revision?.let { actions.submitConfig(state.session, it, state.controlReadEpoch, selected, drafts) }
            }, Modifier.fillMaxWidth(), state.canSubmitConfig && edit.patch != null)
            if (drafts.isNotEmpty()) SecondaryAction("清除预览", { drafts = emptyMap() }, Modifier.fillMaxWidth(), !state.controlBusy)
        } else Small(if (selected == Ecp.DESCENT) "下降刚度固定为 0；当前规则未批准下降字段写入。" else "设备未声明此组的兼容写入权限。")
    }
    Panel {
        SectionTitle("设备报告的能力")
        DataRow("支持掩码", config?.supportedMask?.let { hex(it) } ?: "—", numeric = true)
        DataRow("写入掩码", config?.writableMask?.let { hex(it) } ?: "—", numeric = true)
        DataRow("协议权限", config?.permissions?.let { hex(it) } ?: "—", numeric = true)
        DataRow("左右差异", when (config?.mismatch) { true -> "有差异，返回左侧"; false -> "未报告差异"; null -> "—" })
        Small("只有独立真实控制能力、规则与字段掩码同时匹配时，才开放台架写入。旧固件的模拟掩码不授权。")
    }
}

@Composable
private fun ValueRow(field: Field, value: Float?, absent: String) {
    val number = value?.let { "%.${field.decimals}f".format(Locale.ROOT, it) }
    if (number != null) {
        DataRow(field.label, listOf(number, field.unit).filter(String::isNotEmpty).joinToString(" "), Teal, numeric = true)
    } else {
        val label = if (field.unit.isBlank()) field.label else "${field.label} · ${field.unit}"
        DataRow(label, absent, if (absent == "—") Muted else Amber)
    }
}

@Composable
private fun SampleFields(frame: Frame?) {
    DataRow("采样序号", frame?.sequence?.toString() ?: "—", numeric = true)
    DataRow("设备时间戳", frame?.let { "${it.timestampUs.toULong()} µs" } ?: "—", numeric = true)
    DataRow("快照配置版本", revision(frame?.revision), numeric = true)
    DataRow("首部标志", frame?.flags?.let { hex(it) } ?: "—", numeric = true)
    DataRow("设备遥测新鲜标志", frame?.telemetryFresh.reported("置位", "未置位"))
    DataRow("同版本配置可读", frame?.configAvailable.reported("可读", "不可读"))
    DataRow("STM32 系统状态新鲜标志", frame?.systemStatusFresh.reported("置位", "未置位"))
}

@Composable
private fun StatusFields(frame: Frame?, embedded: Boolean = false) {
    val terrain = frame?.let { if (embedded) it.systemTerrain else it.terrain }
    val terrainValid = frame?.let { if (embedded) it.systemTerrainValid else it.terrainValid }
    val assist = frame?.let { if (embedded) it.systemAssistEnabled else it.assistEnabled }
    val event = frame?.let { if (embedded) it.systemTerrainEvent else it.terrainEvent }
    val valid = frame?.let { if (embedded) it.systemValidMask else it.validMask }
    val fault = frame?.let { if (embedded) it.systemFaultMask else it.faultMask }
    DataRow("地形", when {
        terrainValid == true -> terrainName(terrain)
        terrain != null -> "无效"
        else -> "—"
    }, if (terrainValid == false) Amber else White)
    DataRow("地形有效性", terrainValid.reported("有效", "无效"), if (terrainValid == false) Amber else White)
    DataRow("地形事件", eventName(event))
    DataRow("控制器逻辑使能", assist.reported("已使能", "未使能"), if (assist == true) Teal else Muted)
    DataRow("数据有效位掩码", valid?.let { hex(it, 4) } ?: "—", numeric = true)
    DataRow("故障位掩码", fault?.let { hex(it, 4) } ?: "—", numeric = true)
}

private fun Boolean?.reported(on: String, off: String) = when (this) { true -> on; false -> off; null -> "—" }
private fun terrainName(terrain: Int?) = when (terrain) { 1 -> "平地"; 2 -> "上升"; 3 -> "下降"; 0 -> "未知"; else -> "—" }
private fun eventName(event: Int?) = when (event) { 0 -> "无事件"; 1 -> "步态事件"; 2 -> "地形切换"; 3 -> "异常采样"; else -> "—" }

private val EspCounters = listOf(
    "接收遥测帧数", "采样序号缺口累计", "接收 CRC 错误数", "接收头部错误数", "遥测接收速率",
    "USB 丢弃帧数", "配置查询超时次数", "UART FIFO / 缓冲溢出次数", "成功提交 BLE 通知分片数", "通知 / 模拟指示提交失败数",
)
private val StmCounters = listOf(
    "UART8 HAL 错误数", "RX DMA 覆盖风险 / 不一致丢弃数", "遥测发送丢弃数", "STM32 接收 CRC 错误数",
)
private val ValidBits = listOf(
    "左大腿 IMU", "右大腿 IMU", "腰部 IMU", "腰部气压与估计高度", "左电机运动", "右电机运动", "左电机 Iq", "右电机 Iq",
    "左 TEA 相位", "右 TEA 相位", "左标定膝角", "右标定膝角",
)
private val FaultBits = listOf(
    "左大腿 IMU 无效", "右大腿 IMU 无效", "腰部 IMU 无效", "气压 / 高度无效", "左电机运动反馈无效", "右电机运动反馈无效",
    "左电机 Iq 无效", "右电机 Iq 无效", "左电机报告故障", "右电机报告故障", "传感器看门狗故障",
    "左侧地形助力门控未就绪", "右侧地形助力门控未就绪", "左编码器零点未标定", "右编码器零点未标定", "本次启动 UART8 / RX DMA 异常",
)

@Composable
internal fun DiagnosticsScreen(state: ConsoleState, actions: ConsoleActions) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    PageTitle("04 / 台架诊断", "系统诊断", "分开检查系统快照、状态位与手机连接日志。")
    Segments(listOf(0 to "系统状态", 1 to "连接日志"), tab) { tab = it }
    if (tab == 0) SystemDiagnostics(state, actions) else LinkDiagnostics(state, actions)
}

@Composable
private fun SystemDiagnostics(state: ConsoleState, actions: ConsoleActions) {
    val system = state.frames[Ecp.SYSTEM]
    val elapsed = state.ages[Ecp.SYSTEM]
    val espFresh = state.dataMode && state.systemDiagnosticsFresh && system != null
    val stmFresh = state.dataMode && state.systemStatusFresh && system?.systemStatusFresh == true
    val telemetry = system?.takeIf { espFresh && state.telemetryFresh && it.telemetryFresh && it.revision == state.revision }
    val embedded = system.takeIf { stmFresh }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Index("特征 07 / 目标 1 Hz", Teal)
                SectionTitle("系统链路快照")
            }
            if (espFresh) Badge("系统帧新鲜", Teal)
            else Badge(if (system == null) "未收包" else "历史快照", if (system == null) Muted else Amber)
        }
        DataRow("距最近收到系统帧", age(elapsed), numeric = elapsed != null)
        DataRow("普通遥测状态", dataLabel(state), dataColor(state))
        DataRow("STM32 内嵌状态", if (stmFresh) "有效" else "不可用", if (stmFresh) Teal else Amber)
        SecondaryAction("刷新系统快照", actions::refresh, Modifier.fillMaxWidth(), enabled = state.linked)
    }
    if (!state.demo) {
        Panel {
            SectionTitle("母线电压")
            val power = state.power
            val voltage = power?.millivolts
            DataRow("VBUS", voltage?.let { "%.3f V".format(Locale.ROOT, it / 1000.0) } ?: "—",
                if (power?.undervoltageLatched == true) Coral else White, numeric = voltage != null)
            when {
                !state.linked -> Small("连接设备后读取母线电压。", Muted)
                !state.powerSupported -> Small("当前固件没有提供 Power Status。", Muted)
                power?.undervoltageLatched == true -> Small("STM32 欠压故障已锁存。", Coral)
                power?.frameFresh != true -> Small("等待新鲜的 STM32 电源状态。", Amber)
                voltage == null -> Small("STM32 电压读数无效。", Amber)
                else -> Small("STM32 电压读数有效。", Teal)
            }
        }
    }
    Panel {
        Index("网关计数", Teal)
        SectionTitle("ESP32 收发统计")
        if (system != null && !espFresh) Small("以下为最近收到的历史计数，不代表当前链路。", Amber)
        EspCounters.forEachIndexed { index, name ->
            val raw = system?.counters?.getOrNull(index)
            val value = if (index == 4) raw?.let { "%.3f Hz".format(Locale.ROOT, it / 1000.0) } else raw?.toString()
            DataRow(name, value ?: "—", if (espFresh) White else Muted, numeric = true)
        }
    }
    Panel {
        Index("控制器计数", Teal)
        SectionTitle("STM32 串口统计")
        if (!stmFresh) Small("未收到同活动版本的新鲜控制器状态。协议占位零值不作为计数显示。", Amber)
        StmCounters.forEachIndexed { index, name ->
            DataRow(name, embedded?.counters?.getOrNull(index + 10)?.toString() ?: "—", numeric = true)
        }
    }
    Panel {
        SectionTitle("系统帧所载遥测状态")
        if (telemetry == null && system != null) Small("当前状态无效，历史序号与设备时间仅供排查。", Amber)
        StatusFields(telemetry)
        SampleFields(system)
    }
    Panel {
        SectionTitle("STM32 内嵌状态")
        StatusFields(embedded, embedded = true)
    }
    val faultBits = if (state.powerSupported) FaultBits.toMutableList().apply {
        this[11] = "STM32 母线欠压锁存"
        this[12] = "保留"
    } else FaultBits
    BitTable("故障位", faultBits, telemetry?.faultMask, embedded?.systemFaultMask,
        fault = true, powerSupported = state.powerSupported)
    BitTable("数据有效位", ValidBits, telemetry?.validMask, embedded?.systemValidMask, fault = false)
}

@Composable
private fun BitTable(title: String, bits: List<String>, live: Int?, embedded: Int?, fault: Boolean,
                     powerSupported: Boolean = false) {
    Panel {
        SectionTitle(title)
        if (fault && powerSupported) Small("位 11 由 STM32 报告母线欠压。")
        else if (fault) Small("位 11、12 可表示正常助力抑制，不必然是硬件故障。")
        else Small("位 12–15 为保留位，ECP-V1 规定为 0。")
        Row(Modifier.fillMaxWidth().background(SurfaceRaised, RoundedCornerShape(8.dp)).padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            BitCell("位 / 含义", Modifier.weight(3f), Muted, false)
            BitCell("遥测", Modifier.weight(1.2f), Muted)
            BitCell("控制器", Modifier.weight(1.2f), Muted)
        }
        bits.forEachIndexed { bit, label ->
            HorizontalDivider(color = Outline.copy(alpha = .64f))
            Row(Modifier.fillMaxWidth().heightIn(min = 36.dp).padding(vertical = 3.dp, horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                BitCell("$bit · $label", Modifier.weight(3f), White, false)
                MaskCell(live, bit, fault, Modifier.weight(1.2f))
                MaskCell(embedded, bit, fault, Modifier.weight(1.2f))
            }
        }
    }
}

@Composable
private fun MaskCell(mask: Int?, bit: Int, fault: Boolean, modifier: Modifier) {
    val set = mask?.let { it and (1 shl bit) != 0 }
    val gated = fault && (bit == 11 || bit == 12)
    val badge = when {
        set == null -> "未知" to Muted
        fault && set && gated -> "抑制" to Amber
        fault && set -> "置位" to Coral
        fault -> "清零" to Muted
        set -> "有效" to Teal
        else -> "无效" to Amber
    }
    BitCell(badge.first, modifier, badge.second)
}

@Composable
private fun BitCell(text: String, modifier: Modifier, color: Color, center: Boolean = true) {
    Text(text, modifier, color = color, style = MaterialTheme.typography.bodySmall,
        textAlign = if (center) TextAlign.Center else TextAlign.Start)
}

@Composable
private fun LinkDiagnostics(state: ConsoleState, actions: ConsoleActions) {
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Index("手机侧", Teal)
                SectionTitle("蓝牙会话")
            }
            Badge(phaseLabel(state.phase), phaseColor(state.phase))
        }
        if (state.status.isNotBlank()) Small(state.status)
        DataRow("目标设备", state.selected?.name?.takeIf(String::isNotBlank) ?: "—")
        DataRow("目标地址", state.selected?.address ?: "—", numeric = true)
        DataRow("会话编号", if (state.session > 0) "#${state.session}" else "—", numeric = true)
        DataRow("ATT MTU", if (state.dataMode) "${state.mtu} B" else "—", numeric = true)
        DataRow("异常帧与协议错误", state.malformedCount.toString(), numeric = true)
        DataRow("通知分片组丢弃", state.fragmentDropCount.toString(), numeric = true)
        SecondaryAction("刷新快照", actions::refresh, Modifier.fillMaxWidth(), enabled = state.linked)
    }
    Panel {
        SectionTitle("连接事件")
        if (state.logs.isEmpty()) Small("暂无记录。扫描、连接或切换设备后在此查看事件。")
        else state.logs.forEach { event ->
            HorizontalDivider(color = Outline.copy(alpha = .64f))
            Text(event, Modifier.fillMaxWidth().padding(vertical = 5.dp), color = White,
                style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
        }
    }
}
