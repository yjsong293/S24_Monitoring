package dev.s24monitor

import kotlin.math.abs

enum class ThemeKind { ONE_UI, IOS }

/** 배터리 상태. 시스템이 알려주는 status 값 + 충전기 연결 여부로 판단합니다. */
enum class PowerState { DISCHARGING, CHARGING, FULL, HOLD, LOSING, UNKNOWN }

data class Metrics(
    val fps: Float? = null,
    val fpsLow: Float? = null,
    val fgPkg: String? = null,
    val cpuTemp: Float? = null,
    val cpuMhz: List<Int> = emptyList(),
    val gpuTemp: Float? = null,
    val gpuMhz: Int? = null,
    val skinTemp: Float? = null,
    val batTemp: Float? = null,
    val level: Int? = null,
    // --- 배터리/충전 ---
    val state: PowerState = PowerState.UNKNOWN,
    val plugged: Boolean = false,
    val plug: String = "",
    val status: Int? = null,          // BatteryManager.BATTERY_STATUS_* (2=충전, 3=방전, 4=충전 안 함, 5=완충)
    val chargeUah: Long? = null,      // Charge counter (µAh) - 충전량 변화 추적용
    val battV: Float? = null,
    val rawA: Float? = null,          // 폰이 준 전류 그대로 (부호 의미는 기기마다 다름)
    val battA: Float? = null,         // 보정된 전류: + 배터리로 들어감(충전), - 배터리에서 나감(방전). 모르면 null
    val battW: Float? = null,
    val signGuess: Boolean = false,   // 전류 방향을 '추정'한 경우 true
    val chgV: Float? = null,
    val chgA: Float? = null,
    val thermalStatus: Int? = null,
)

/** 앱 선택 목록의 한 줄 */
data class AppEntry(val pkg: String, val label: String?)

/**
 * ADB shell로는 앱 이름(라벨)을 가져올 수 없어서, 자주 쓰는 게임만 이름을 붙여 보여줍니다.
 * 목록에 없는 앱은 패키지 이름으로 표시됩니다.
 */
object KnownApps {
    private val names = mapOf(
        "com.pubg.krmobile" to "배틀그라운드 모바일",
        "com.tencent.ig" to "PUBG MOBILE (글로벌)",
        "com.pubg.newstate" to "NEW STATE MOBILE",
        "com.miHoYo.GenshinImpact" to "원신",
        "com.HoYoverse.hkrpgoversea" to "붕괴: 스타레일",
        "com.kurogame.wutheringwaves.global" to "명조: 워더링 웨이브",
        "com.activision.callofduty.shooter" to "콜 오브 듀티 모바일",
        "com.supercell.brawlstars" to "브롤스타즈",
        "com.supercell.clashofclans" to "클래시 오브 클랜",
        "com.supercell.clashroyale" to "클래시 로얄",
        "com.roblox.client" to "로블록스",
        "com.mojang.minecraftpe" to "마인크래프트",
        "com.dts.freefireth" to "Free Fire",
        "com.dts.freefiremax" to "Free Fire MAX",
        "com.mobile.legends" to "Mobile Legends",
        "com.kakaogames.odin" to "오딘: 발할라 라이징",
        "com.nexon.bluearchive" to "블루 아카이브",
        "com.devsisters.ck" to "쿠키런: 킹덤",
    )

    fun label(pkg: String): String? = names[pkg]
}

class SfLayer(val name: String, val total: Int, val avg: Float, val hist: Map<Int, Int>)

/** 폰에서 실행하는 셸 명령 모음 (점검 스크립트와 같은 소스) */
object Cmd {
    const val ENABLE =
        "dumpsys SurfaceFlinger --timestats -enable; dumpsys SurfaceFlinger --timestats -clear"

    fun poll(slow: Boolean): String {
        val sb = StringBuilder()
        // SF 덤프를 맨 앞에 둬야 폴링 간격 = 프레임 집계 구간이 됩니다
        sb.append("echo @@SF; dumpsys SurfaceFlinger --timestats -dump; dumpsys SurfaceFlinger --timestats -clear >/dev/null 2>&1; ")
        sb.append("echo @@CPU; grep . /sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq 2>/dev/null; ")
        sb.append("echo @@GPU; echo gpuclk=\$(cat /sys/kernel/gpu/gpu_clock 2>/dev/null); echo gputmu=\$(cat /sys/kernel/gpu/gpu_tmu 2>/dev/null); ")
        sb.append("echo @@BATT; dumpsys battery; ")
        if (slow) {
            sb.append("echo @@THERMAL; dumpsys thermalservice | sed -n '/^Thermal Status/p;/Current temperatures from HAL/,/Current cooling devices/p'; ")
            sb.append("echo @@TOP; dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity'; ")
        }
        sb.append("echo @@END")
        return sb.toString()
    }

    /** 폰에 설치된 앱 목록. 기본은 사용자가 설치한 앱만 */
    fun listPackages(includeSystem: Boolean) =
        if (includeSystem) "pm list packages" else "pm list packages -3"

    fun optimize(pkg: String) = listOf(
        "cmd game mode performance $pkg",
        "cmd game list-modes $pkg",
        "am kill-all",
    )

    fun fpsCap(pkg: String, fps: Int?) = listOf(
        "cmd game set --mode 2 --fps ${fps ?: "disable"} $pkg",
        "cmd game list-configs $pkg",
    )

    fun reset(pkg: String) = listOf(
        "cmd game reset $pkg",
        "cmd game list-modes $pkg",
    )
}

/**
 * 충전/방전 판정.
 *
 * 예전에는 "전류가 음수면 방전"이라고 가정했는데, 전류 부호의 의미는 폰마다 달라서
 * 충전 중인데도 방전으로 표시되는 문제가 있었습니다. 이제는
 *  1) 충전기 연결 여부 + 시스템 status 로 상태를 정하고,
 *  2) 전류 부호는 '충전기를 뽑은 상태(=무조건 방전)'에서 한 번 배워서 보정하며,
 *  3) 충전기가 꽂혀 있어도 충전량(Charge counter)이 줄어들면 '배터리 감소 중'으로 알려줍니다.
 */
class BatteryTracker(initialSign: Int = 0, private val onLearn: (Int) -> Unit = {}) {
    // 충전 방향일 때 rawA 의 부호 (+1 / -1 / 0=모름)
    private var sign = initialSign
    private var guessed = false
    private var lastPlugged: Boolean? = null
    private val counter = ArrayDeque<Pair<Long, Long>>()   // (시각 ms, µAh)
    private val recent = ArrayDeque<Float>()               // 보정된 전류 최근값

    fun track(m: Metrics, nowMs: Long): Metrics {
        val raw = m.rawA

        // 충전기가 연결/해제되면 이전 기록 폐기
        if (lastPlugged != m.plugged) {
            counter.clear(); recent.clear()
            lastPlugged = m.plugged
        }

        // 1) 부호 학습
        if (raw != null && abs(raw) >= 0.05f) {
            if (!m.plugged) {
                // 충전기가 없으면 배터리는 반드시 방전 → 지금 부호가 방전 방향
                val learned = if (raw > 0f) -1 else 1
                if (learned != sign || guessed) {
                    sign = learned
                    guessed = false
                    onLearn(sign)
                }
            } else if (sign == 0 && m.status == 2 && abs(raw) >= 0.15f) {
                // 아직 못 배웠으면, 시스템이 '충전 중'이라 했을 때의 방향을 임시로 사용
                sign = if (raw > 0f) 1 else -1
                guessed = true
            }
        }

        val a = if (raw != null && sign != 0) raw * sign else null
        val w = if (a != null && m.battV != null) a * m.battV else null

        // 2) 충전량 변화 추적 (최근 90초)
        m.chargeUah?.let { counter.addLast(nowMs to it) }
        while (counter.isNotEmpty() && nowMs - counter.first().first > 90_000) counter.removeFirst()
        val span = if (counter.size >= 2) counter.last().first - counter.first().first else 0L
        val delta = if (counter.size >= 2) counter.last().second - counter.first().second else 0L
        val counterFalling = span >= 45_000 && delta <= -3_000

        if (a != null) {
            recent.addLast(a)
            while (recent.size > 3) recent.removeFirst()
        }
        val avgA = if (recent.isNotEmpty()) recent.sum() / recent.size else null
        val currentFalling = !guessed && avgA != null && avgA < -0.10f

        val losing = m.plugged && m.status == 2 && (counterFalling || currentFalling)

        val state = when {
            !m.plugged -> PowerState.DISCHARGING
            m.status == 5 -> PowerState.FULL
            m.status == 2 -> if (losing) PowerState.LOSING else PowerState.CHARGING
            m.status == 3 || m.status == 4 -> PowerState.HOLD
            else -> PowerState.UNKNOWN
        }
        return m.copy(state = state, battA = a, battW = w, signGuess = guessed && a != null)
    }
}

object Parsers {
    fun sections(raw: String): Map<String, String> {
        val map = HashMap<String, String>()
        var cur: String? = null
        val sb = StringBuilder()
        for (line in raw.replace("\r", "").lineSequence()) {
            if (line.startsWith("@@")) {
                cur?.let { map[it] = sb.toString() }
                cur = line.substring(2).trim()
                sb.clear()
            } else if (cur != null) {
                sb.append(line).append('\n')
            }
        }
        cur?.let { map[it] = sb.toString() }
        return map
    }

    fun battery(t: String): Metrics {
        fun num(k: String): Long? =
            Regex("^\\s*" + k + ":\\s*(-?\\d+)", RegexOption.MULTILINE)
                .find(t)?.groupValues?.get(1)?.toLongOrNull()
        fun flag(k: String) = Regex("$k powered:\\s*true").containsMatchIn(t)

        val volt = num("voltage")?.let { it / 1000f }
        // 삼성은 mA, 일부 기기는 µA로 출력 → 크기로 판별
        val mA = num("current now")?.let { if (abs(it) > 20000) it / 1000f else it.toFloat() }
        val amp = mA?.let { it / 1000f }
        val chgV = num("Max charging voltage")?.takeIf { it > 0 }?.let { it / 1_000_000f }
        val chgA = num("Max charging current")?.takeIf { it > 0 }?.let { it / 1_000_000f }

        val ac = flag("AC")
        val wireless = flag("Wireless") || flag("Dock")
        val usb = flag("USB")
        // 삼성은 USB-C 고속 충전기도 'USB powered'로 보고하는 경우가 많아, 협상 전압으로 구분
        val plug = when {
            ac -> "AC 어댑터"
            wireless -> "무선 충전"
            usb && (chgV ?: 0f) > 5.5f -> "USB-C 고속 충전기"
            usb -> "USB"
            else -> ""
        }
        return Metrics(
            batTemp = num("temperature")?.let { it / 10f },
            level = num("level")?.toInt(),
            plugged = ac || wireless || usb,
            plug = plug,
            status = num("status")?.toInt(),
            chargeUah = num("Charge counter"),
            battV = volt,
            rawA = amp,
            chgV = chgV,
            chgA = chgA,
        )
    }

    fun cpu(t: String): List<Int> =
        Regex("cpu(\\d+)/cpufreq/scaling_cur_freq:(\\d+)").findAll(t)
            .map { it.groupValues[1].toInt() to it.groupValues[2].toInt() / 1000 }
            .sortedBy { it.first }
            .map { it.second }
            .toList()

    fun gpu(t: String): Pair<Int?, Float?> {
        val clk = Regex("gpuclk=(\\d+)").find(t)?.groupValues?.get(1)?.toLongOrNull()
            ?.let { if (it > 10000) (it / 1000).toInt() else it.toInt() }
        val tmp = Regex("gputmu=([\\d.]+)").find(t)?.groupValues?.get(1)?.toFloatOrNull()
        return clk to tmp
    }

    fun thermal(t: String): Metrics {
        val temps = Regex("mValue=(-?[\\d.]+),\\s*mType=\\d+,\\s*mName=(\\w+)").findAll(t)
            .associate { it.groupValues[2] to (it.groupValues[1].toFloatOrNull() ?: 0f) }
        val st = Regex("Thermal Status:\\s*(\\d+)").find(t)?.groupValues?.get(1)?.toIntOrNull()
        return Metrics(cpuTemp = temps["AP"], skinTemp = temps["SKIN"], thermalStatus = st)
    }

    fun top(t: String): String? = Regex("u\\d+ ([\\w.]+)/").find(t)?.groupValues?.get(1)

    private fun parseHist(line: String?): Map<Int, Int> =
        if (line == null) emptyMap()
        else Regex("(\\d+)ms=(\\d+)").findAll(line)
            .associate { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

    fun layers(text: String): List<SfLayer> {
        val lines = text.lines()
        val out = ArrayList<SfLayer>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i].trim()
            if (l.startsWith("layerName = ")) {
                val name = l.removePrefix("layerName = ")
                var total = -1
                var avg = 0f
                var h: Map<Int, Int> = emptyMap()
                var j = i + 1
                while (j < lines.size && !lines[j].trim().startsWith("layerName = ")) {
                    val x = lines[j].trim()
                    if (x.startsWith("totalFrames = ") && total < 0) {
                        total = x.removePrefix("totalFrames = ").trim().toIntOrNull() ?: 0
                    } else if (x.startsWith("averageFPS = ")) {
                        avg = x.removePrefix("averageFPS = ").trim().toFloatOrNull() ?: 0f
                    } else if (x.startsWith("present2present histogram")) {
                        h = parseHist(lines.getOrNull(j + 1))
                    }
                    j++
                }
                out.add(SfLayer(name, maxOf(total, 0), avg, h))
                i = j
            } else {
                i++
            }
        }
        return out
    }

    fun pickLayer(layers: List<SfLayer>, fg: String?): SfLayer? {
        val pool = if (fg != null) layers.filter { it.name.contains(fg) }.ifEmpty { layers } else layers
        return pool.maxByOrNull { it.total }
    }

    fun onePercentLow(hists: List<Map<Int, Int>>): Float? {
        val agg = HashMap<Int, Int>()
        hists.forEach { m -> m.forEach { (k, v) -> agg[k] = (agg[k] ?: 0) + v } }
        val n = agg.values.sum()
        if (n < 30) return null
        val need = maxOf(1, (n * 0.01).toInt())
        var acc = 0
        for (ms in agg.keys.sortedDescending()) {
            acc += agg[ms] ?: 0
            if (acc >= need) return if (ms > 0) 1000f / ms else null
        }
        return null
    }
}
