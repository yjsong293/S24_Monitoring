package dev.s24monitor

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.conscrypt.Conscrypt
import java.io.ByteArrayInputStream\nimport java.io.ByteArrayOutputStream\nimport java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import kotlin.math.sin
import kotlin.random.Random

/** 폰과 주고받는 통로. 실제(ADB)와 데모 두 가지. */
interface PhoneLink {
    suspend fun poll(slow: Boolean): Metrics
    suspend fun exec(cmd: String): String
    fun close()
}

/**
 * libadb-android 와 직접 맞닿는 유일한 파일입니다.
 * 빌드 오류가 나면 이 클래스만 고치면 됩니다.
 */
class AdbShellClient(ctx: Context) {
    companion object {
        private var conscryptReady = false

        /** TLS 1.3(무선 디버깅 연결/페어링에 필요)을 쓰도록 Conscrypt를 맨 앞에 등록 */
        @Synchronized
        fun ensureConscrypt() {
            if (conscryptReady) return
            try { Security.insertProviderAt(Conscrypt.newProvider(), 1) } catch (_: Throwable) {}
            conscryptReady = true
        }

        /** 예외와 원인(cause)을 한 줄씩 풀어서 보여주는 짧은 설명 */
        fun brief(e: Throwable): String {
            val parts = ArrayList<String>()
            var t: Throwable? = e
            var n = 0
            while (t != null && n < 4) {
                parts.add("${t.javaClass.simpleName}: ${t.message ?: "-"}")
                val c = t.cause
                t = if (c === t) null else c
                n++
            }
            return parts.joinToString("\n   ← ")
        }

        /** 해당 IP:포트에 TCP로 닿는지 먼저 확인. 정상이면 null, 아니면 이유 */
        fun tcpProbe(host: String, port: Int, timeoutMs: Int = 3000): String? =
            try {
                Socket().use { it.connect(InetSocketAddress(host, port), timeoutMs) }
                null
            } catch (e: Throwable) {
                brief(e)
            }
    }

    private val prefs = ctx.getSharedPreferences("adb_keys", Context.MODE_PRIVATE)
    private val keys: Pair<PrivateKey, Certificate> = loadOrCreateKeys()

    private val manager = object : AbsAdbConnectionManager() {
        override fun getPrivateKey(): PrivateKey = keys.first
        override fun getCertificate(): Certificate = keys.second
        override fun getDeviceName(): String = "S24Monitor"
    }

    // 키 생성/로딩 순서는 기존 그대로 두고(페어링이 되던 상태 유지), 그 뒤에 Conscrypt 등록
    init { ensureConscrypt() }

    fun pair(host: String, port: Int, code: String): Boolean = manager.pair(host, port, code)

    fun connect(host: String, port: Int): Boolean = manager.connect(host, port)

    /**
     * libadb-android 3.1.1은 원격 명령이 정상 종료되어도 마지막 CLSE 패킷을
     * 처리하는 과정에서 IOException("Stream closed")를 던지는 경우가 있습니다.
     * 이 예외를 일반적인 EOF처럼 처리하되, 그 외의 I/O 오류는 그대로 전달합니다.
     */
    fun shell(cmd: String): String {
        manager.openStream("shell:$cmd").use { stream ->
            val input = stream.openInputStream()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)

            while (true) {
                val count = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    if (e.message?.contains("Stream closed", ignoreCase = true) == true) {
                        -1
                    } else {
                        throw e
                    }
                }

                if (count < 0) break
                if (count > 0) output.write(buffer, 0, count)
            }
            return output.toString(Charsets.UTF_8.name())
        }
    }

    fun disconnect() {
        try { manager.disconnect() } catch (_: Throwable) {}
    }

    private fun loadOrCreateKeys(): Pair<PrivateKey, Certificate> {
        val k = prefs.getString("key", null)
        val c = prefs.getString("cert", null)
        if (k != null && c != null) {
            try {
                val pk = KeyFactory.getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(Base64.decode(k, Base64.NO_WRAP)))
                val cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(ByteArrayInputStream(Base64.decode(c, Base64.NO_WRAP)))
                return pk to cert
            } catch (_: Throwable) { /* 새로 생성 */ }
        }
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()
        val name = X500Name("CN=S24Monitor")
        val now = System.currentTimeMillis()
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val holder = JcaX509v3CertificateBuilder(
            name, BigInteger.valueOf(now),
            Date(now - 86_400_000L), Date(now + 3650L * 86_400_000L),
            name, kp.public
        ).build(signer)
        val cert = JcaX509CertificateConverter().getCertificate(holder)
        prefs.edit()
            .putString("key", Base64.encodeToString(kp.private.encoded, Base64.NO_WRAP))
            .putString("cert", Base64.encodeToString(cert.encoded, Base64.NO_WRAP))
            .apply()
        return kp.private to cert
    }
}

class AdbLink(private val c: AdbShellClient, private val tracker: BatteryTracker) : PhoneLink {
    private val lock = Mutex()
    private var lastStart = 0L
    private var fg: String? = null
    private val hist = ArrayDeque<Map<Int, Int>>()

    suspend fun prepare() { exec(Cmd.ENABLE) }

    override suspend fun exec(cmd: String): String = lock.withLock { c.shell(cmd) }

    override suspend fun poll(slow: Boolean): Metrics {
        val start = SystemClock.elapsedRealtime()
        val raw = lock.withLock { c.shell(Cmd.poll(slow)) }
        val s = Parsers.sections(raw)

        fg = s["TOP"]?.let { Parsers.top(it) }
        val thermal = s["THERMAL"]?.let { Parsers.thermal(it) }
        val layer = Parsers.pickLayer(Parsers.layers(s["SF"].orEmpty()), fg)

        var fps: Float? = null
        if (layer != null && lastStart > 0) {
            val dt = (start - lastStart) / 1000f
            if (dt > 0.2f) fps = (layer.total / dt).coerceIn(0f, 240f)
        }
        lastStart = start
        if (layer != null) {
            hist.addLast(layer.hist)
            while (hist.size > 10) hist.removeFirst()
        } else hist.clear()

        val (gClk, gTmp) = Parsers.gpu(s["GPU"].orEmpty())
        val batt = tracker.track(Parsers.battery(s["BATT"].orEmpty()), start)
        return batt.copy(
            fps = fps,
            fpsLow = Parsers.onePercentLow(hist.toList()),
            fgPkg = fg,
            cpuMhz = Parsers.cpu(s["CPU"].orEmpty()),
            gpuMhz = gClk,
            gpuTemp = gTmp,
            cpuTemp = thermal?.cpuTemp,
            skinTemp = thermal?.skinTemp,
            thermalStatus = thermal?.thermalStatus,
        )
    }

    override fun close() = c.disconnect()
}

/** 폰 없이 화면만 확인하는 데모 */
class DemoLink : PhoneLink {
    private var t = 0
    override suspend fun poll(slow: Boolean): Metrics {
        t++
        val w = sin(t / 6.0).toFloat()
        val v = 4.02f
        val a = 0.68f + w * 0.25f
        return Metrics(
            fps = 114f + w * 4f + Random.nextFloat() * 2f,
            fpsLow = 88f + w * 6f,
            fgPkg = "com.pubg.krmobile",
            cpuTemp = 46f + w * 2.5f,
            cpuMhz = listOf(864, 864, 864, 864, 1632, 1632, 1632, 1728, 1728, (2400 + w * 500).toInt()),
            gpuTemp = 45f + w * 1.5f,
            gpuMhz = (500 + 200 * w).toInt(),
            skinTemp = 38f + w * 0.6f,
            batTemp = 35.5f + w * 0.4f,
            level = 43,
            state = PowerState.CHARGING,
            plugged = true,
            plug = "USB-C 고속 충전기",
            status = 2,
            battV = v, rawA = a, battA = a, battW = v * a,
            chgV = 9f, chgA = 2.77f,
        )
    }
    override suspend fun exec(cmd: String): String =
        if (cmd.startsWith("pm list packages")) {
            listOf(
                "com.pubg.krmobile", "com.kakao.talk", "com.nexon.bluearchive", "com.miHoYo.GenshinImpact",
                "com.supercell.brawlstars", "com.google.android.youtube", "com.netflix.mediaclient",
            ).joinToString("\n") { "package:$it" }
        } else "(데모 모드) $cmd"
    override fun close() {}
}
