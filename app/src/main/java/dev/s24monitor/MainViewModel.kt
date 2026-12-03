package dev.s24monitor

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class Conn { IDLE, CONNECTED }
enum class MonitorMode(val intervalMs: Long, val title: String, val detail: String) {
    LOW(5000L, "저부하", "5초 간격"),
    NORMAL(2000L, "일반", "2초 간격"),
    DETAIL(1000L, "상세", "1초 간격"),
}

data class Ui(
    val theme: ThemeKind = ThemeKind.ONE_UI,
    val conn: Conn = Conn.IDLE,
    val demo: Boolean = false,
    val busy: Boolean = false,
    val message: String = "",
    val metrics: Metrics = Metrics(),
    val fpsHistory: List<Float> = emptyList(),
    val pairHost: String = "",
    val pairPort: String = "",
    val pairCode: String = "",
    val connHost: String = "",
    val connPort: String = "",
    val found: String = "",            // 자동 감지된 연결 서비스 "ip:port" (없으면 빈 문자열)
    val pkg: String = "com.pubg.krmobile",
    val autoOpt: Boolean = false,
    val monitorMode: MonitorMode = MonitorMode.LOW,
    val autoStopOnGameExit: Boolean = false,
    val monitorActive: Boolean = false,
    val log: List<String> = emptyList(),
    // 앱 선택 창
    val pickerOpen: Boolean = false,
    val apps: List<AppEntry> = emptyList(),
    val appsLoading: Boolean = false,
    val includeSystem: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _ui = MutableStateFlow(
        Ui(
            theme = if (prefs.getString("theme", "oneui") == "ios") ThemeKind.IOS else ThemeKind.ONE_UI,
            connHost = prefs.getString("host", "") ?: "",
            connPort = prefs.getString("cport", "") ?: "",
            pkg = prefs.getString("pkg", null) ?: "com.pubg.krmobile",
            monitorMode = runCatching { MonitorMode.valueOf(prefs.getString("monitor_mode", "LOW") ?: "LOW") }.getOrDefault(MonitorMode.LOW),
            autoStopOnGameExit = prefs.getBoolean("auto_stop_game_exit", false),
        )
    )
    val ui: StateFlow<Ui> = _ui

    private var client: AdbShellClient? = null
    private var link: PhoneLink? = null
    private var pollJob: Job? = null
    private val nsd = Nsd(app)

    // 사용자가 직접 고친 칸은 자동 검색 결과로 덮어쓰지 않기 위한 표시
    private var pairEdited = false
    private var connEdited = false
    private var foundConn: Pair<String, Int>? = null

    fun edit(f: (Ui) -> Ui) { _ui.update(f) }

    fun setMonitorMode(mode: MonitorMode) {
        prefs.edit().putString("monitor_mode", mode.name).apply()
        _ui.update { it.copy(monitorMode = mode) }
    }

    fun setAutoStopOnGameExit(enabled: Boolean) {
        prefs.edit().putBoolean("auto_stop_game_exit", enabled).apply()
        _ui.update { it.copy(autoStopOnGameExit = enabled) }
    }

    fun stopMonitoring() {
        pollJob?.cancel()
        pollJob = null
        _ui.update { it.copy(monitorActive = false) }
        msg("모니터링을 중지했어요. ADB 연결은 유지됩니다.")
    }

    fun resumeMonitoring() {
        val currentLink = link ?: return msg("먼저 S24에 연결하세요.")
        if (_ui.value.monitorActive) return
        startLink(currentLink, _ui.value.demo)
    }

    fun editPair(host: String? = null, port: String? = null, code: String? = null) {
        if (host != null || port != null) pairEdited = true
        _ui.update { it.copy(pairHost = host ?: it.pairHost, pairPort = port ?: it.pairPort, pairCode = code ?: it.pairCode) }
    }

    fun editConn(host: String? = null, port: String? = null) {
        connEdited = true
        _ui.update { it.copy(connHost = host ?: it.connHost, connPort = port ?: it.connPort) }
    }

    fun setTheme(k: ThemeKind) {
        prefs.edit().putString("theme", if (k == ThemeKind.IOS) "ios" else "oneui").apply()
        _ui.update { it.copy(theme = k) }
    }

    fun startDiscovery() {
        pairEdited = false
        connEdited = false
        nsd.start(
            onPair = { h, p ->
                if (!pairEdited) _ui.update { it.copy(pairHost = h, pairPort = p.toString()) }
            },
            onConnect = { h, p ->
                foundConn = h to p
                _ui.update { s ->
                    val base = s.copy(found = "$h:$p")
                    if (connEdited) base else base.copy(connHost = h, connPort = p.toString())
                }
            },
            onConnectLost = {
                foundConn = null
                _ui.update { it.copy(found = "") }
            },
        )
    }

    fun stopDiscovery() { nsd.stop() }

    private fun msg(s: String) { _ui.update { it.copy(message = s) } }

    private fun adb(): AdbShellClient =
        client ?: AdbShellClient(getApplication<Application>()).also { client = it }

    private fun runBusy(label: String, block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(busy = true, message = label) }
            try {
                block()
            } catch (e: Throwable) {
                msg("오류\n" + AdbShellClient.brief(e))
            }
            _ui.update { it.copy(busy = false) }
        }
    }

    fun pair() {
        val s = _ui.value
        val port = s.pairPort.trim().toIntOrNull()
        if (s.pairHost.isBlank() || port == null || s.pairCode.trim().length != 6) {
            msg("IP, 페어링 포트, 6자리 코드를 확인하세요.")
            return
        }
        runBusy("페어링 중…") {
            val ok = adb().pair(s.pairHost.trim(), port, s.pairCode.trim())
            msg(
                if (ok) "페어링 성공. 이제 아래 2번에서 연결하세요.\n(연결 포트는 페어링 포트와 다른, 무선 디버깅 첫 화면의 ‘IP 주소 및 포트’ 값이에요)"
                else "페어링 실패. 코드는 6자리이고, S24의 페어링 창이 열려 있는 동안에만 유효해요. 창을 닫았다면 다시 열어 새 코드·포트로 시도하세요."
            )
        }
    }

    fun connect() {
        val s = _ui.value
        val typedPort = s.connPort.trim().toIntOrNull()
        val host = s.connHost.trim()

        // 직접 입력한 값을 먼저, 그다음 자동 감지된 값(다르면)을 시도
        val candidates = LinkedHashSet<Pair<String, Int>>()
        if (host.isNotBlank() && typedPort != null) candidates.add(host to typedPort)
        foundConn?.let { candidates.add(it) }
        if (candidates.isEmpty()) {
            msg("IP와 연결 포트를 확인하세요. (무선 디버깅 화면의 ‘IP 주소 및 포트’)")
            return
        }

        runBusy("연결 중…") {
            val c = adb()
            val report = StringBuilder()
            var probeFailures = 0

            for ((h, p) in candidates) {
                val probe = AdbShellClient.tcpProbe(h, p)
                if (probe != null) {
                    probeFailures++
                    report.append("• $h:$p → 포트에 접속 불가\n   $probe\n")
                    continue
                }
                try {
                    if (c.connect(h, p)) {
                        prefs.edit().putString("host", h).putString("cport", p.toString()).apply()
                        _ui.update { it.copy(connHost = h, connPort = p.toString()) }
                        val l = AdbLink(c, newTracker())
                        try {
                            l.prepare()
                        } catch (e: Throwable) {
                            c.disconnect()
                            msg("연결은 됐지만 명령 실행에 실패했어요.\n" + AdbShellClient.brief(e))
                            return@runBusy
                        }
                        startLink(l, false)
                        return@runBusy
                    }
                    report.append("• $h:$p → 포트는 열려 있지만 ADB가 연결을 거부함\n")
                } catch (e: Throwable) {
                    report.append("• $h:$p → ADB 연결 오류\n   ${AdbShellClient.brief(e)}\n")
                }
            }
            msg("연결 실패\n$report\n" + hintFor(probeFailures == candidates.size, report.toString()))
        }
    }

    private fun hintFor(allProbesFailed: Boolean, detail: String): String = when {
        allProbesFailed ->
            "→ S24의 무선 디버깅이 켜져 있는지, 두 기기가 같은 Wi‑Fi인지 확인하세요. 무선 디버깅을 껐다 켜면 연결 포트가 바뀝니다(첫 화면의 ‘IP 주소 및 포트’)."
        detail.contains("Pairing", ignoreCase = true) ->
            "→ 이 태블릿이 S24에 페어링된 기기로 등록돼 있지 않아요. S24 무선 디버깅 → 페어링된 기기에서 ‘S24Monitor’를 삭제하고, 아래 ‘페어링 정보 초기화’ 후 다시 페어링하세요."
        detail.contains("SSL", ignoreCase = true) || detail.contains("TLS", ignoreCase = true) || detail.contains("Handshake", ignoreCase = true) ->
            "→ 보안 연결(TLS) 단계에서 실패했어요. 페어링 기록이 어긋났을 수 있으니 S24에서 ‘S24Monitor’ 삭제 → 아래 ‘페어링 정보 초기화’ → 다시 페어링해 보세요."
        else ->
            "→ 무선 디버깅을 껐다 켠 뒤 다시 시도하고, 그래도 안 되면 페어링부터 다시 해보세요. 위 오류 내용을 알려주시면 원인을 좁힐 수 있어요."
    }

    /** 페어링 키를 지우고 새로 만들도록 초기화 */
    fun resetPairing() {
        try { link?.close() } catch (_: Throwable) {}
        link = null
        pollJob?.cancel()
        client?.disconnect()
        client = null
        getApplication<Application>().getSharedPreferences("adb_keys", Context.MODE_PRIVATE).edit().clear().apply()
        prefs.edit().remove("chg_sign").apply()
        _ui.update { it.copy(conn = Conn.IDLE, demo = false, metrics = Metrics(), fpsHistory = emptyList(), monitorActive = false) }
        msg("페어링 정보를 지웠어요. S24 무선 디버깅 → 페어링된 기기에서 ‘S24Monitor’도 삭제한 뒤, 1번부터 다시 페어링하세요.")
    }

    fun demo() { startLink(DemoLink(), true) }

    fun disconnect() {
        pollJob?.cancel()
        try { link?.close() } catch (_: Throwable) {}
        link = null
        _ui.update {
            it.copy(conn = Conn.IDLE, demo = false, metrics = Metrics(), fpsHistory = emptyList(), monitorActive = false,
                pickerOpen = false, apps = emptyList())
        }
    }

    private fun newTracker() =
        BatteryTracker(prefs.getInt("chg_sign", 0)) { prefs.edit().putInt("chg_sign", it).apply() }

    private fun startLink(l: PhoneLink, demo: Boolean) {
        pollJob?.cancel()
        link = l
        _ui.update {
            it.copy(conn = Conn.CONNECTED, demo = demo, monitorActive = true, metrics = Metrics(), fpsHistory = emptyList(),
                message = "", apps = emptyList(), pickerOpen = false)
        }
        pollJob = viewModelScope.launch(Dispatchers.IO) {
            var n = 0
            var fails = 0
            var lastFg: String? = null
            var lastErr: Throwable? = null
            var selectedGameSeen = false
            var gameExitMisses = 0
            while (isActive) {
                val t0 = SystemClock.elapsedRealtime()
                try {
                    val m = l.poll(true)
                    n++
                    fails = 0
                    val prev = _ui.value.metrics
                    val merged = m.copy(
                        cpuTemp = m.cpuTemp ?: prev.cpuTemp,
                        skinTemp = m.skinTemp ?: prev.skinTemp,
                        thermalStatus = m.thermalStatus ?: prev.thermalStatus,
                        fgPkg = m.fgPkg,
                    )
                    _ui.update { s ->
                        s.copy(
                            metrics = merged,
                            fpsHistory = if (merged.fps != null) (s.fpsHistory + merged.fps).takeLast(90) else s.fpsHistory,
                        )
                    }
                    val s = _ui.value
                    if (s.autoOpt && merged.fgPkg == cleanPkg() && lastFg != merged.fgPkg) optimize()
                    if (merged.fgPkg == cleanPkg()) {
                        selectedGameSeen = true
                        gameExitMisses = 0
                    } else if (selectedGameSeen) {
                        gameExitMisses++
                    }
                    if (s.autoStopOnGameExit && selectedGameSeen && gameExitMisses >= 2) {
                        _ui.update { it.copy(monitorActive = false, message = "선택한 게임이 종료되어 모니터링을 자동 중지했어요. ADB 연결은 유지됩니다.") }
                        pollJob = null
                        return@launch
                    }
                    lastFg = merged.fgPkg
                } catch (e: Throwable) {
                    lastErr = e
                    fails++
                    if (fails >= 3) {
                        disconnect()
                        msg("연결이 끊겼어요. S24의 무선 디버깅 상태를 확인하고 다시 연결하세요.\n" +
                            (lastErr?.let { AdbShellClient.brief(it) } ?: ""))
                        return@launch
                    }
                }
                val interval = _ui.value.monitorMode.intervalMs
                delay((interval - (SystemClock.elapsedRealtime() - t0)).coerceAtLeast(100))
            }
        }
    }

    // ---------- 앱 선택 ----------

    fun openPicker() {
        _ui.update { it.copy(pickerOpen = true) }
        if (_ui.value.apps.isEmpty()) loadApps(_ui.value.includeSystem)
    }

    fun closePicker() { _ui.update { it.copy(pickerOpen = false) } }

    fun setIncludeSystem(v: Boolean) { loadApps(v) }

    fun selectApp(pkg: String) {
        prefs.edit().putString("pkg", pkg).apply()
        _ui.update { it.copy(pkg = pkg, pickerOpen = false) }
    }

    /** 폰에 설치된 앱 목록을 ADB로 가져옵니다 */
    private fun loadApps(includeSystem: Boolean) {
        val l = link ?: return
        _ui.update { it.copy(appsLoading = true, includeSystem = includeSystem) }
        viewModelScope.launch(Dispatchers.IO) {
            val out = try { l.exec(Cmd.listPackages(includeSystem)) } catch (_: Throwable) { "" }
            val entries = out.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("package:") }
                .map { it.removePrefix("package:").trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .map { pkg -> AppEntry(pkg, resolveAppLabel(pkg)) }
                .sortedWith(compareBy<AppEntry> { it.label == null }.thenBy { (it.label ?: it.pkg).lowercase() })
                .toList()
            _ui.update { it.copy(apps = entries, appsLoading = false) }
        }
    }

    /**
     * 연결된 기기의 패키지 목록은 ADB로 가져옵니다.
     * 표시 이름은 우선 내장 게임 이름표를 사용하고, 같은 기기에서 실행 중인 경우
     * Android PackageManager로 실제 앱 이름을 가져옵니다.
     * 원격 기기에만 설치된 일반 앱은 ADB가 앱 라벨 문자열을 직접 제공하지 않으므로
     * 패키지명을 표시합니다.
     */
    private fun resolveAppLabel(pkg: String): String? {
        KnownApps.label(pkg)?.let { return it }
        return try {
            val pm = getApplication<Application>().packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= 33) {
                pm.getApplicationInfo(pkg, android.content.pm.PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(pkg, 0)
            }
            pm.getApplicationLabel(info).toString().takeIf { it.isNotBlank() && it != pkg }
        } catch (_: Throwable) {
            null
        }
    }

    // ---------- 게임 최적화 ----------

    private fun cleanPkg(): String = _ui.value.pkg.filter { it.isLetterOrDigit() || it == '.' || it == '_' }

    private fun appendLog(s: String) { _ui.update { it.copy(log = (it.log + s).takeLast(14)) } }

    private fun runCmds(title: String, cmds: List<String>) {
        val l = link ?: return
        viewModelScope.launch(Dispatchers.IO) {
            appendLog("▶ $title")
            for (c in cmds) {
                val out = try { l.exec(c).trim() } catch (e: Throwable) { "오류: ${e.message}" }
                appendLog("$ $c\n" + out.take(500).ifBlank { "(출력 없음)" })
            }
        }
    }

    private fun withPkg(title: String, build: (String) -> List<String>) {
        val p = cleanPkg()
        if (p.isEmpty()) { appendLog("먼저 ‘앱 선택’에서 대상 앱을 고르세요."); return }
        runCmds(title, build(p))
    }

    fun optimize() { withPkg("최적화 실행") { Cmd.optimize(it) } }
    fun fpsCap(fps: Int?) { withPkg(if (fps == null) "FPS 제한 해제" else "FPS $fps 제한") { Cmd.fpsCap(it, fps) } }
    fun resetGame() { withPkg("게임 설정 초기화") { Cmd.reset(it) } }
    fun clearLog() { _ui.update { it.copy(log = emptyList()) } }

    override fun onCleared() {
        nsd.stop()
        pollJob?.cancel()
        try { link?.close() } catch (_: Throwable) {}
    }
}
