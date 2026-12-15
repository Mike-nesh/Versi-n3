package com.thapp.gamebooster.ui.adb

import androidx.annotation.StringRes
import com.thapp.gamebooster.R
import com.thapp.gamebooster.infrastructure.ipc.NativeIpcBridge

internal data class DaemonField(val key: String, val default: String = "")

internal data class DaemonTool(
    val id: String,
    @param:StringRes val title: Int,
    val subsystemId: Int,
    val opcode: Int,
    val fixed: List<Pair<String, String>> = emptyList(),
    val fields: List<DaemonField> = emptyList(),
)

private const val CPU = 1
private const val POWER = 3
private const val VIRTUAL_MEMORY = 5
private const val INPUT = 7
private const val NETWORK = 9
private const val AUDIO = 10
private const val TELEMETRY = 11
private const val ADAPTIVE = 12
private const val ISOLATION = 13
private const val KERNEL = 14
private const val EVENT_NODE = "/dev/input/event0"
private const val UINPUT_NODE = "/dev/uinput"

private fun query(id: String, @StringRes title: Int, subsystem: Int, vararg fields: DaemonField) =
    DaemonTool(id, title, subsystem, NativeIpcBridge.QUERY, fields = fields.toList())

private fun control(
    id: String,
    @StringRes title: Int,
    fixed: List<Pair<String, String>> = emptyList(),
    fields: List<DaemonField> = emptyList(),
    subsystem: Int = INPUT,
) = DaemonTool(id, title, subsystem, NativeIpcBridge.CONTROL, fixed, fields)

internal val daemonTools: List<DaemonTool> = listOf(
    query("cpu_cgroup", R.string.daemon_tool_cpu_cgroup, CPU, DaemonField("pid")),
    query(
        "zram_check", R.string.daemon_tool_zram_check, VIRTUAL_MEMORY,
        DaemonField("device", "/sys/block/zram0"), DaemonField("size"), DaemonField("algorithm"),
    ),
    query(
        "input_axis", R.string.daemon_tool_input_axis, INPUT,
        DaemonField("axis", "0.10"), DaemonField("deadzone", "0.15"),
    ),
    control("input_open", R.string.daemon_tool_input_open, fields = listOf(DaemonField("open", EVENT_NODE))),
    control("input_next", R.string.daemon_tool_input_next, fixed = listOf("next" to "1")),
    control("input_once", R.string.daemon_tool_input_once, fields = listOf(DaemonField("once", EVENT_NODE))),
    control("input_close", R.string.daemon_tool_input_close, fixed = listOf("close" to "1")),
    control(
        "input_uinput", R.string.daemon_tool_input_uinput, fields = listOf(
            DaemonField("uinput", UINPUT_NODE), DaemonField("width", "1080"), DaemonField("height", "2400"),
        ),
    ),
    control(
        "input_touch", R.string.daemon_tool_input_touch, fields = listOf(
            DaemonField("touch", UINPUT_NODE), DaemonField("x", "0.5"),
            DaemonField("y", "0.5"), DaemonField("pressed", "1"),
        ),
    ),
    query(
        "net_qos", R.string.daemon_tool_net_qos, NETWORK,
        DaemonField("uid"), DaemonField("protocol", "17"), DaemonField("port", "443"),
        DaemonField("transport", "wifi"), DaemonField("metered", "0"), DaemonField("thermal", "0"),
    ),
    query("audio_gain", R.string.daemon_tool_audio_gain, AUDIO, DaemonField("frequency", "2000")),
    query(
        "audio_rate", R.string.daemon_tool_audio_rate, AUDIO,
        DaemonField("device", "/dev/snd/pcmC0D0p"), DaemonField("rate", "48000"),
    ),
    query(
        "audio_filter", R.string.daemon_tool_audio_filter, AUDIO,
        DaemonField("samples", "0.1,0.2,0.1,-0.1"), DaemonField("channels", "2"), DaemonField("rate", "48000"),
    ),
    query(
        "tel_layer", R.string.daemon_tool_tel_layer, TELEMETRY,
        DaemonField("layer"), DaemonField("hz", "60"),
    ),
    query(
        "tel_present", R.string.daemon_tool_tel_present, TELEMETRY,
        DaemonField("layer"), DaemonField("present"), DaemonField("hz", "60"),
    ),
    DaemonTool(
        "tel_forget", R.string.daemon_tool_tel_forget, TELEMETRY, NativeIpcBridge.QUERY,
        fixed = listOf("forget" to "1"), fields = listOf(DaemonField("layer")),
    ),
    query(
        "adaptive_temps", R.string.daemon_tool_adaptive_temps, ADAPTIVE,
        DaemonField("temperatures", "40,41,42,43"),
    ),
    DaemonTool(
        "isolation_probe", R.string.daemon_tool_isolation_probe, ISOLATION, NativeIpcBridge.QUERY,
        fixed = listOf("probe" to "namespaces"),
    ),
    query(
        "kernel_node", R.string.daemon_tool_kernel_node, KERNEL,
        DaemonField("node", "/proc/sys/vm/swappiness"),
    ),
    control(
        "zram_apply", R.string.daemon_tool_zram_apply, subsystem = VIRTUAL_MEMORY,
        fields = listOf(DaemonField("device", "/sys/block/zram0"), DaemonField("size"), DaemonField("algorithm")),
    ),
    control(
        "audio_set", R.string.daemon_tool_audio_set, subsystem = AUDIO,
        fields = listOf(DaemonField("device", "/dev/snd/pcmC0D0p"), DaemonField("rate", "48000")),
    ),
    control(
        "bpf_attach", R.string.daemon_tool_bpf_attach, subsystem = NETWORK,
        fields = listOf(DaemonField("interface", "wlan0"), DaemonField("object", "builtin")),
    ),
    control(
        "bpf_detach", R.string.daemon_tool_bpf_detach, subsystem = NETWORK,
        fixed = listOf("detach" to "1"), fields = listOf(DaemonField("interface", "wlan0")),
    ),
    control(
        "bypass", R.string.daemon_tool_bypass, subsystem = POWER,
        fields = listOf(DaemonField("bypass", "1")),
    ),
    control(
        "input_filter_on", R.string.daemon_tool_input_filter_on,
        fields = listOf(DaemonField("filter", EVENT_NODE), DaemonField("deadzone", "0.15")),
    ),
    control("input_filter_off", R.string.daemon_tool_input_filter_off, fixed = listOf("filter" to "off")),
    DaemonTool(
        "input_filter_status", R.string.daemon_tool_input_filter_status, INPUT, NativeIpcBridge.QUERY,
        fixed = listOf("filter" to "status"),
    ),
    control(
        "net_qos_apply", R.string.daemon_tool_net_qos_apply, subsystem = NETWORK,
        fixed = listOf("qos" to "apply"),
        fields = listOf(
            DaemonField("uid"), DaemonField("transport", "wifi"),
            DaemonField("metered", "0"), DaemonField("thermal", "0"),
        ),
    ),
    control("net_qos_off", R.string.daemon_tool_net_qos_off, subsystem = NETWORK, fixed = listOf("qos" to "off")),
)
