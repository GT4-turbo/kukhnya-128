package ru.kukhnya128

import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefix
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState

class Strings(private val items: List<String>) : StringIterator {
    private var i = 0
    override fun hasNext(): Boolean = i < items.size
    override fun len(): Int = items.size - i
    override fun next(): String = items[i++]
}

class Routes(private val items: List<RoutePrefix>) : RoutePrefixIterator {
    private var i = 0
    override fun hasNext(): Boolean = i < items.size
    override fun next(): RoutePrefix = items[i++]
}

class Strs(private val items: List<String>) : StringIterator {
    private var i = 0
    override fun hasNext(): Boolean = i < items.size
    override fun len(): Int = items.size - i
    override fun next(): String = items[i++]
}

class Ifaces(private val items: List<NetworkInterface>) : NetworkInterfaceIterator {
    private var i = 0
    override fun hasNext(): Boolean = i < items.size
    override fun next(): NetworkInterface = items[i++]
}

class KukhnyaPlatform(private val service: VpnService) : PlatformInterface {

    @Volatile
    private var tunPfd: ParcelFileDescriptor? = null

    @Volatile
    var tunFd: Int = -1
        private set

    companion object {
        @Volatile
        var logFile: java.io.File? = null

        @Volatile
        var enableIfaces: Boolean = false

        fun plog(m: String) {
            val tm = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            android.util.Log.i("K128", "P: " + m)
            try {
                val f = logFile ?: return
                f.appendText(tm + " P: " + m)
                f.appendText(System.lineSeparator())
            } catch (e: Throwable) {}
        }
    }

    init {
        try {
            logFile = java.io.File(service.filesDir, "tun.log")
        } catch (e: Throwable) {}
        try {
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                plog("UNCAUGHT " + t.name + ": " + e)
                try { prev?.uncaughtException(t, e) } catch (x: Throwable) {}
            }
        } catch (x: Throwable) {}
    }

    private fun log(m: String) {
        plog(m)
    }

private fun detachFd(pfd: ParcelFileDescriptor): Int {
        try {
            val m = ParcelFileDescriptor::class.java.getMethod("detachFd")
            return m.invoke(pfd) as Int
        } catch (e: Exception) {
            return pfd.fd
        }
    }
    fun closeTun() {
        val fd = tunFd
        tunFd = -1
        if (fd >= 0) {
            try {
                ParcelFileDescriptor.adoptFd(fd).close()
                log("closeTun ok fd=" + fd)
            } catch (e: Throwable) {
                log("closeTun ERR fd=" + fd + " " + e)
            }
        }
        try {
            tunPfd?.close()
        } catch (e: Throwable) {
        } finally {
            tunPfd = null
        }
    }

    override fun openTun(options: TunOptions): Int {
        log("P: CB openTun")
        log("openTun mtu=" + options.mtu + " autoRoute=" + options.autoRoute)
        try {
            val b = service.Builder()
            b.setSession("Кухня")
            b.setMtu(if (options.mtu > 0) options.mtu else 1400)
            try { b.setMetered(false) } catch (e: Throwable) {}
            b.addAddress("172.19.0.1", 30)
            log("step: disallow...")
            b.addDisallowedApplication(service.packageName)
            val proPrefs = service.getSharedPreferences("k128_pro", android.content.Context.MODE_PRIVATE)
            if (proPrefs.getBoolean("split_ru", false)) {
                val pkgs = mutableListOf<String>()
                if (proPrefs.getBoolean("pro_split_auto", true)) {
                    pkgs.addAll(VlessToJson.AUTO_RU_PACKAGES)
                }
                val (_, customPkgs) = VlessToJson.parseCustomEntries(proPrefs.getString("pro_split_custom", "") ?: "")
                pkgs.addAll(customPkgs)
                pkgs.distinct().forEach { pkg ->
                    try {
                        b.addDisallowedApplication(pkg)
                        log("openTun disallow=" + pkg)
                    } catch (_: Exception) {
                        // Пакет не установлен
                    }
                }
            }
            var dnsCount = 0
            var routes = 0
            if (options.autoRoute) {
                try {
                    val d = options.dnsServerAddress
                    while (d.hasNext()) {
                        val a = d.next()
                        try { b.addDnsServer(a); dnsCount++; log("add core dns " + a) } catch (e: Throwable) { log("dns add err " + a + " " + e.message) }
                    }
                } catch (e: Throwable) { log("dnsread " + e.message) }
                if (dnsCount == 0) { try { b.addDnsServer("1.1.1.1"); dnsCount++ } catch (e: Throwable) {} }
                try {
                    val r4 = options.inet4RouteAddress
                    while (r4.hasNext()) {
                        val r = r4.next()
                        try { b.addRoute(r.address(), r.prefix()); routes++ } catch (e: Throwable) { log("route4 " + e.message) }
                    }
                } catch (e: Throwable) { log("route4read " + e.message) }
                if (routes == 0) { try { b.addRoute("0.0.0.0", 0); routes++; log("fallback route") } catch (e: Throwable) {} }
            }
            log("openTun autoRoute=" + options.autoRoute + " dns=" + dnsCount + " routes=" + routes)
            log("step: establish...")
            val pfd = b.establish()
            log("step: establish returned")
            if (pfd == null) { log("openTun establish NULL"); return -1 }
            tunPfd = null
            log("step: detachFd...")
            val fd = pfd.detachFd()
            log("step: detachFd done")
            tunFd = fd
            log("openTun ok fd=" + fd)
            return fd
        } catch (e: Throwable) {
            log("openTun EX " + e)
            return -1
        }
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        log("P: CB autoDetectInterfaceControl")
        log("protect fd=" + fd)
        try { val ok = service.protect(fd); log("protect fd=" + fd + " ok=" + ok) } catch (e: Exception) { log("protect EX fd=" + fd + " " + e.message) }
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        log("P: CB getInterfaces")
        val out = java.util.ArrayList<NetworkInterface>()
        try {
            val c = cm()
            @Suppress("DEPRECATION")
            val networks = c.allNetworks
            for (network in networks) {
                try {
                    val lp = c.getLinkProperties(network) ?: continue
                    val caps = c.getNetworkCapabilities(network) ?: continue
                    if (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) continue
                    val name = lp.interfaceName ?: continue
                    if (name.startsWith("tun") || name.startsWith("ppp")) continue
                    val ni = java.net.NetworkInterface.getByName(name) ?: continue
                    val bi = NetworkInterface()
                    bi.name = name
                    bi.index = ni.index
                    try { bi.mtu = ni.mtu } catch (e: Throwable) { bi.mtu = 1500 }
                    val addrs = java.util.ArrayList<String>()
                    for (ia in ni.interfaceAddresses) {
                        val h = ia.address?.hostAddress ?: continue
                        addrs.add(h.substringBefore('%') + "/" + ia.networkPrefixLength)
                    }
                    bi.addresses = Strings(addrs)
                    val dns = java.util.ArrayList<String>()
                    for (da in lp.dnsServers) {
                        val h = da?.hostAddress ?: continue
                        dns.add(h.substringBefore('%'))
                    }
                    if (dns.isNotEmpty()) bi.setDNSServer(Strings(dns))
                    val gw = java.util.ArrayList<String>()
                    for (rt in lp.routes) {
                        if (rt.destination.prefixLength == 0) {
                            val g = rt.gateway ?: continue
                            if (!g.isAnyLocalAddress) {
                                val h = g.hostAddress ?: continue
                                gw.add(h.substringBefore('%'))
                            }
                        }
                    }
                    if (gw.isNotEmpty()) bi.setGateway(Strings(gw))
                    var fl = 0
                    if (caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        fl = android.system.OsConstants.IFF_UP or android.system.OsConstants.IFF_RUNNING
                    }
                    try {
                        if (ni.isLoopback) fl = fl or android.system.OsConstants.IFF_LOOPBACK
                        if (ni.isPointToPoint) fl = fl or android.system.OsConstants.IFF_POINTOPOINT
                        if (ni.supportsMulticast()) fl = fl or android.system.OsConstants.IFF_MULTICAST
                    } catch (e: Throwable) {}
                    bi.flags = fl
                    bi.type = when {
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> io.nekohasekai.libbox.Libbox.InterfaceTypeWIFI
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> io.nekohasekai.libbox.Libbox.InterfaceTypeCellular
                        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> io.nekohasekai.libbox.Libbox.InterfaceTypeEthernet
                        else -> io.nekohasekai.libbox.Libbox.InterfaceTypeOther
                    }
                    bi.metered = !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    out.add(bi)
                } catch (e: Throwable) { log("iface skip " + e.message) }
            }
        } catch (e: Throwable) { log("getInterfaces ERR=" + e) }
        log("getInterfaces -> " + out.size)
        return Ifaces(out)
    }
    override fun includeAllNetworks(): Boolean = false
    override fun clearDNSCache() {}
    override fun checkPlatformShell() {}
    override fun usePlatformAutoDetectInterfaceControl(): Boolean {
        log("plat useAutoDetect")
        return true
    }
    override fun usePlatformBridge(): Boolean = false
    override fun usePlatformShell(): Boolean = false
    override fun underAppStore(): Boolean = false
    override fun underNetworkExtension(): Boolean = false
    override fun registerMyInterface(name: String) {}
    override fun sendNotification(notification: Notification) {}
    override fun cancelNotification(key: String, id: Int) {}
    private var ifMon: Any? = null

    private fun cm(): android.net.ConnectivityManager =
        service.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager

    private fun reportIface(network: android.net.Network, listener: InterfaceUpdateListener) {
        try {
            val lp = cm().getLinkProperties(network)
            val name = lp?.interfaceName
            if (name == null) { log("ifmon no name"); return }
            if (name.startsWith("tun") || name.startsWith("ppp")) {
                log("ifmon skip vpn " + name); return
            }
            val caps = try { cm().getNetworkCapabilities(network) } catch (e: Throwable) { null }
            if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                log("ifmon skip vpn-transport " + name); return
            }
            val isExpensive = caps != null && !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            val kind = when {
                caps == null -> "unknown"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
                else -> "other"
            }
            var idx = 0
            try { idx = java.net.NetworkInterface.getByName(name)?.index ?: 0 } catch (e: Exception) {}
            log("ifmon up=" + name + " idx=" + idx + " kind=" + kind + " exp=" + isExpensive)
            listener.updateDefaultInterface(name, idx, isExpensive, false)
        } catch (e: Exception) { log("ifmon rep ERR=" + e.message) }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        log("P: CB startDefaultInterfaceMonitor")
        log("ifmon start")
        try {
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { reportIface(network, listener) }
                override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) { reportIface(network, listener) }
                override fun onLost(network: android.net.Network) {
                    log("ifmon lost")
                    val an = try { cm().activeNetwork } catch (e: Exception) { null }
                    if (an != null) {
                        reportIface(an, listener)
                    } else {
                        try { listener.updateDefaultInterface("", -1, false, false) } catch (e: Exception) {}
                    }
                }
            }
            ifMon = cb
            val h = android.os.Handler(android.os.Looper.getMainLooper())
            cm().registerDefaultNetworkCallback(cb, h)
            val an = cm().activeNetwork
            if (an != null) h.post { reportIface(an, listener) } else log("ifmon active=null")
        } catch (e: Exception) { log("ifmon ERR=" + e.message) }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        log("P: CB closeDefaultInterfaceMonitor")
        log("ifmon close")
        try {
            val c = ifMon as? android.net.ConnectivityManager.NetworkCallback
            if (c != null) cm().unregisterNetworkCallback(c)
        } catch (e: Exception) {}
        ifMon = null
    }
    override fun startNeighborMonitor(listener: NeighborUpdateListener) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListener) {}
    override fun localDNSTransport(): LocalDNSTransport? = null
    override fun lookupSFTPServer(): String? = null
    override fun lookupUser(username: String): PlatformUser? = null
    override fun openShellSession(user: PlatformUser, command: String, args: StringIterator, cwd: String, mode: Int, timeout: Int): ShellSession? = null
    override fun readSystemSSHHostKey(): String? = null
    override fun readWIFIState(): WIFIState? = null
    override fun tailscaleHostname(): String? = null
    override fun createBridge(options: BridgeOptions): BridgeSession = throw UnsupportedOperationException("bridge не поддерживается")
    override fun findConnectionOwner(ipProtocol: Int, sourceAddress: String?, sourcePort: Int, destinationAddress: String?, destinationPort: Int): ConnectionOwner {
        if (sourceAddress.isNullOrEmpty() || destinationAddress.isNullOrEmpty()) {
            throw IllegalStateException("android: empty address")
        }
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            throw UnsupportedOperationException("android: getConnectionOwnerUid requires API 29+")
        }
        val uid = try {
            cm().getConnectionOwnerUid(
                ipProtocol,
                java.net.InetSocketAddress(sourceAddress, sourcePort),
                java.net.InetSocketAddress(destinationAddress, destinationPort)
            )
        } catch (e: Exception) {
            log("owner ERR " + e.javaClass.simpleName + ": " + e.message)
            throw e
        }
        if (uid == android.os.Process.INVALID_UID) {
            throw IllegalStateException("android: connection owner not found")
        }
        val pkgs = try {
            service.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val o = ConnectionOwner()
        o.userId = uid
        o.userName = pkgs.firstOrNull() ?: ""
        o.processPath = ""
        o.setAndroidPackageNames(Strings(pkgs))
        return o
    }
}
