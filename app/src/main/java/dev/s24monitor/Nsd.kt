package dev.s24monitor

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager

/**
 * 무선 디버깅 서비스를 같은 Wi-Fi에서 찾아 IP/포트를 알려줍니다.
 *
 * - NsdManager.resolveService 는 동시에 하나만 실행할 수 있어서 큐로 한 개씩 처리합니다.
 *   (여러 서비스가 동시에 발견되면 일부가 조용히 실패하던 문제 방지)
 * - 서비스가 사라지면(무선 디버깅을 껐다 켜서 포트가 바뀐 경우 등) 알려줘서
 *   옛날 포트가 계속 남아 있지 않게 합니다.
 */
class Nsd(ctx: Context) {
    private val app = ctx.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var lock: WifiManager.MulticastLock? = null
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()

    private class Job(val info: NsdServiceInfo, val cb: (String, Int) -> Unit)

    private val queue = ArrayDeque<Job>()
    private var resolving = false

    fun start(
        onPair: (String, Int) -> Unit,
        onConnect: (String, Int) -> Unit,
        onPairLost: () -> Unit = {},
        onConnectLost: () -> Unit = {},
    ) {
        stop()
        try {
            lock = wifi.createMulticastLock("s24mon").apply { setReferenceCounted(false); acquire() }
        } catch (_: Throwable) {}
        discover("_adb-tls-pairing._tcp", onPair, onPairLost)
        discover("_adb-tls-connect._tcp", onConnect, onConnectLost)
    }

    private fun discover(type: String, cb: (String, Int) -> Unit, lost: () -> Unit) {
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) { lost() }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) { enqueue(Job(serviceInfo, cb)) }
        }
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l)
            listeners.add(l)
        } catch (_: Throwable) {}
    }

    @Synchronized
    private fun enqueue(j: Job) {
        queue.addLast(j)
        pump()
    }

    @Synchronized
    private fun pump() {
        if (resolving) return
        val j = queue.removeFirstOrNull() ?: return
        resolving = true
        try {
            nsd.resolveService(j.info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { finish() }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val h = serviceInfo.host?.hostAddress
                    // IPv4만 사용 (fe80:: 같은 IPv6는 연결에 쓰기 불편)
                    if (h != null && !h.contains(':')) j.cb(h, serviceInfo.port)
                    finish()
                }
            })
        } catch (_: Throwable) {
            resolving = false
            pump()
        }
    }

    @Synchronized
    private fun finish() {
        resolving = false
        pump()
    }

    @Synchronized
    fun stop() {
        listeners.forEach { try { nsd.stopServiceDiscovery(it) } catch (_: Throwable) {} }
        listeners.clear()
        queue.clear()
        resolving = false
        lock?.let { if (it.isHeld) it.release() }
        lock = null
    }
}
