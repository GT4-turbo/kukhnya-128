package ru.kukhnya128

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.util.Log
import android.content.pm.ServiceInfo
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.SystemProxyStatus
import java.io.File

class KukhnyaVpn : VpnService() {
    private val bootGuard = java.util.concurrent.atomic.AtomicBoolean(false)
    private val srvLock = Any()

    companion object {
        const val ACTION_START = "ru.kukhnya128.START"
        const val ACTION_STOP = "ru.kukhnya128.STOP"
        const val EXTRA_LINK = "link"
        const val EXTRA_NAME = "name"
        private const val CH = "kukhnya_vpn"
        private const val NID = 128

        @Volatile var running: Boolean = false
            private set
        @Volatile var lastError: String? = null
            private set
        @Volatile var startedAt: Long = 0L
    }

    private var server: CommandServer? = null
    private var platform: KukhnyaPlatform? = null
    @Volatile private var reloadDone = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                log("Z: ACTION_STOP")
                shutdown()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val link = intent.getStringExtra(EXTRA_LINK).orEmpty()
                val name = intent.getStringExtra(EXTRA_NAME).orEmpty()
                if (link.isEmpty()) {
                    lastError = "нет ключа"
                    stopSelf()
                    return START_NOT_STICKY
                }
                log("A: foreground... len=" + link.length)
                foreground(name.ifEmpty { "Кухня 128" })
                log("B: foreground ok")
                startedAt = System.currentTimeMillis()
                reloadDone = false
                // startOrReloadService блокирует тред, пока ядро не откроет tun:
                // на main thread это ANR и тихая смерть процесса.
                Thread({
                    Thread.currentThread().setUncaughtExceptionHandler { _, e ->
                        log("U: UNCAUGHT " + e.javaClass.name + " : " + (e.message ?: ""))
                        log("U: STACK " + e.stackTraceToString().replace("\n", " | ").take(1800))
                    }
                    runBoot(link)
                }, "kukhnya-boot").start()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun runBoot(link: String) {
        try {
            boot(link)
        } catch (t: Throwable) {
            lastError = t.javaClass.simpleName + ": " + (t.message ?: "")
            log("EX: " + lastError)
            log("EX-cause: " + (t.cause?.let { it.javaClass.simpleName + ": " + it.message } ?: "-"))
            log("EX-tail: " + tail(t))
            running = false
            try { shutdown() } catch (e: Exception) {}
        }
    }

    private fun tail(t: Throwable): String {
        val sb = StringBuilder()
        try {
            for (s in t.stackTrace) {
                if (sb.isNotEmpty()) sb.append(" | ")
                sb.append(s.className.substringAfterLast('.') + "." + s.methodName + ":" + s.lineNumber)
                if (sb.length > 700) break
            }
        } catch (e: Exception) {}
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    private fun log(msg: String) {
        try { Log.i("K128", msg) } catch (e: Exception) {}
        try {
            val f = File(filesDir, "tun.log")
            if (f.length() > 120_000L) f.writeText("")
            val tm = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())
            java.io.FileOutputStream(f, true).use { os ->
                os.write((tm + " " + msg + "\n").toByteArray())
                os.flush()
                os.fd.sync()
            }
        } catch (e: Exception) {}
    }

    private fun dumpSysLog() {
        val cr = File(filesDir, "crash.log")
        val sysf = File(filesDir, "sys.log")
        val pat = Regex("K128|libbox|sing-box|nexthop|gvisor|kukhnya128|fatal|SIGSEGV|SIGABRT|tombstone|Go |go\\.|DEBUG|pthread|Abort|backtrace", RegexOption.IGNORE_CASE)
        val cmds = listOf(
            arrayOf("logcat", "-d", "-b", "crash", "-t", "400"),
            arrayOf("logcat", "-d", "-t", "3000")
        )
        val sb = java.lang.StringBuilder()
        for (a in cmds) {
            try {
                val pr = ProcessBuilder(*a).redirectErrorStream(true).start()
                val lines = pr.inputStream.bufferedReader().readLines()
                pr.waitFor()
                sb.append("===== " + a.joinToString(" ") + " =====\n")
                var n = 0
                for (l in lines) if (pat.containsMatchIn(l)) { sb.append(l).append("\n"); n++ }
                sb.append("===== matched " + n + " of " + lines.size + " =====\n")
            } catch (e: Exception) {
                sb.append("logdump ERR " + e.message + "\n")
            }
        }
        try { cr.appendText("") } catch (e: Exception) {}
        try { sysf.writeText(sb.toString()) } catch (e: Exception) {}
    }

    private fun logInit() {
        try { dumpSysLog() } catch (e: Exception) {}
        try {
            val f = File(filesDir, "tun.log")
            var head = ""
            if (f.exists() && f.length() > 0L) {
                val txt = f.readText()
                val ttail = run {
                    val pi = txt.lastIndexOf("panic:")
                    val rs = txt.lastIndexOf("----- run ")
                    val base = if (pi >= 0) pi else rs
                    val win = if (pi >= 0)
                        txt.substring(maxOf(0, pi - 600), minOf(txt.length, pi + 2600)) +
                            "\n--- ХВОСТ ---\n" + txt.takeLast(2500)
                    else if (rs >= 0) txt.substring(rs)
                    else txt.takeLast(7000)
                    win.takeLast(12000)
                }
                val sysTxt = run {
                    val sf = File(filesDir, "sys.log")
                    if (sf.exists() && sf.length() > 0L) sf.readText().takeLast(3000) else "(sys.log пуст)"
                }
                val c0 = File(filesDir, "crash.log")
                val ctail = if (c0.exists() && c0.length() > 0L) run {
                    val ct = c0.readText()
                    val ci = ct.indexOf("panic:")
                    val cf = ct.indexOf("goroutine 1 [")
                    val st = if (ci >= 0) ci else if (cf >= 0) cf else maxOf(0, ct.length - 4000)
                    ct.substring(st, minOf(ct.length, st + 5000))
                } else "(crash пуст)"
                val hbTxt = run {
                    val hf = File(filesDir, "hb.log")
                    if (hf.exists() && hf.length() > 0L) hf.readText().takeLast(1200) else "(hb пуст)"
                }
                val tailS = "===== TUN.LOG =====\n" + ttail + "\n===== CRASH.LOG =====\n" + ctail + "\n===== SYS.LOG =====\n" + sysTxt + "\n===== HB.LOG =====\n" + hbTxt
                head = txt.substring(0, minOf(txt.length, 60))
                try {
                    val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("k128", tailS))
                } catch (e: Exception) {}
                android.widget.Toast.makeText(this,
                    "Лог прошлого запуска в буфере обмена (там же, где и сейчас)",
                    android.widget.Toast.LENGTH_LONG).show()
            }
            f.appendText("----- run " + System.currentTimeMillis() +
                " (prev: " + head.replace("\n", " ") + ") -----\n")
        } catch (e: Exception) {}
    }

    private fun boot(link: String) {
        logInit()
        if (!bootGuard.compareAndSet(false, true)) {
            log("boot SKIP: duplicate enter")
            return
        }
        log("boot start")
        try { java.io.FileOutputStream(java.io.File(filesDir, "tun.log"), true).use { gf -> android.system.Os.dup2(gf.fd, 2) }; log("stderr -> tun.log") } catch (e: Throwable) { log("dup2 " + e) }
        val dir = filesDir.absolutePath
        File("$dir/base").mkdirs()
        File("$dir/tmp").mkdirs()

        synchronized(srvLock) {
            val prev = server
            if (prev != null) {
                log("0a: closing leftover server before boot")
                server = null
                try { platform?.closeTun() } catch (e: Throwable) {}
        platform = null
                running = false
                try { prev.closeService() } catch (e: Throwable) { log("0a closeService: " + e.message) }
                try { prev.close() } catch (e: Throwable) { log("0a close: " + e.message) }
            }
        }
        try {
            val cdb = File(dir, "cache.db")
            log("0b: cache.db exists=" + cdb.exists() + " size=" + (if (cdb.exists()) cdb.length() else 0L))
        } catch (e: Throwable) {}

        log("0: core=" + Libbox.version() + " go=" + Libbox.goVersion())
        log("1: opts")
        val opts = SetupOptions()
        opts.setBasePath("$dir/base")
        opts.setWorkingPath(dir)
        opts.setTempPath("$dir/tmp")
        opts.setFixAndroidStack(true)
        opts.setDebug(true)
        opts.setLogMaxLines(500)
        log("2: setup...")
        Libbox.setup(opts)
        log("3: setup ok")

        log("4: platform")
        val plat = KukhnyaPlatform(this)
        log("5: platform ok")
        platform = plat

        val handler = object : CommandServerHandler {
            override fun connectSSHAgent(): Int = -1
            override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus()
            override fun serviceReload() { log("H: serviceReload") }
            override fun serviceStop() { log("H: serviceStop"); shutdown() }
            override fun setSystemProxyEnabled(enabled: Boolean) {}
            override fun triggerNativeCrash() {}
            override fun writeDebugMessage(message: String?) {
                if (!message.isNullOrEmpty()) {
                    try {
                        val f = File(filesDir, "tun.log")
                        val tm = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                        f.appendText(tm + " C: " + message + "\n")
                    } catch (e: Exception) {}
                }
            }
        }

        log("6: newCommandServer...")
        val srv = Libbox.newCommandServer(handler, plat)
        log("7: server ok")
        synchronized(srvLock) { server = srv }
        log("8: srv.start...")
        srv.start()
        log("9: srv.start ok")

        log("10: build json (urltest + fallback)")
        val proPrefs = getSharedPreferences("k128_pro", MODE_PRIVATE)
        val parsed = ru.kukhnya128.core.KeyParser.parse(link)
        val proActive = parsed is ru.kukhnya128.core.KeyParser.Result.Ok && !parsed.profile.isExpired()
        val useAdguard = proActive && proPrefs.getBoolean("adguard", false)
        val useSplitRu = proActive && proPrefs.getBoolean("split_ru", false)
        val useSplitAuto = proPrefs.getBoolean("pro_split_auto", true)
        val splitDomains = if (useSplitRu) {
            val autoDomains = if (useSplitAuto) {
                listOf("ru", "su", "рф", "xn--p1ai", "max.ru", "max.im", "vk.com", "vk.me", "userapi.com", "mycdn.me", "gosuslugi.ru", "sberbank.ru", "tbank.ru", "yandex.ru", "yandex.net", "yandex.com")
            } else emptyList()
            val customRaw = proPrefs.getString("pro_split_custom", "") ?: ""
            val customDomains = customRaw.split(",", "\n", ";", " ")
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !it.contains(" ") && it.contains(".") && !it.startsWith("ru.") && !it.startsWith("com.") && !it.startsWith("org.") && !it.startsWith("net.") }
            (autoDomains + customDomains).distinct()
        } else emptyList()
        val jsonUrltest = VlessToJson.build(link, true, useAdguard, useSplitRu, splitDomains)
        val jsonSingle = VlessToJson.build(link, false, useAdguard, useSplitRu, splitDomains)
        log("12: startOrReload...")
        val variants = listOf(
            "v1-urltest-gvisor" to jsonUrltest.replace("\"stack\":\"system\"", "\"stack\":\"gvisor\""),
            "v2-single-gvisor" to jsonSingle.replace("\"stack\":\"system\"", "\"stack\":\"gvisor\""),
            "v3-single-system" to jsonSingle
        )
        var chosen = jsonSingle
        var chosenName = "none"
        for ((nm, js) in variants) {
            try {
                Libbox.parseConfig(js)
                log("12b: OK " + nm)
                if (chosenName == "none") { chosen = js; chosenName = nm }
            } catch (t2: Throwable) {
                log("12c: ERR " + nm + " = " + ((t2.message ?: "").replace("\n", " | ")))
            }
        }
        log("12d: chosen=" + chosenName)
        log("12d2: pid=" + android.os.Process.myPid())
        try {
            val hf = File(filesDir, "hb.log")
            hf.writeText("")
            val hb = Thread {
                var i = 0
                while (i < 120) {
                    try {
                        java.io.FileOutputStream(hf, true).use { os ->
                            os.write((i.toString() + " alive pid=" + android.os.Process.myPid() + "\n").toByteArray())
                            os.flush(); os.fd.sync()
                        }
                    } catch (e: Throwable) {}
                    i++
                    try { Thread.sleep(500) } catch (e: Throwable) {}
                }
            }
            hb.start()
            log("12d3: heartbeat started")
        } catch (t: Throwable) { log("12d3 EX=" + t) }

        Thread {
            try { Thread.sleep(4000) } catch (e: Throwable) {}
            if (!reloadDone) log("12g: 4s - startOrReload still inside")
        }.start()
        Thread {
            try { Thread.sleep(20000) } catch (e: Throwable) {}
            if (!reloadDone) {
                log("12h: 20s - STUCK inside startOrReload (tun not opened)")
                lastError = "ядро не открыло tun (20 c)"
            }
        }.start()

        log("12e: calling startOrReloadService")
        try {
            val ov = io.nekohasekai.libbox.OverrideOptions()
        log("12e2: override options ok")
        srv.startOrReloadService(chosen, ov)
            reloadDone = true
            log("12f: startOrReload returned")
            log("13: tunnel up")
            running = true
            lastError = null
            log("14: running=true")
        bootGuard.set(false)
        } catch (t: Throwable) {
            reloadDone = true
            running = false
            lastError = "ядро: " + (t.message ?: t.javaClass.name)
            log("12X: EX " + t.javaClass.name + " : " + (t.message ?: ""))
            log("12X: STACK " + t.stackTraceToString().replace("\n", " | ").take(1800))
            log("12X: JSON " + chosen.take(700))
            synchronized(srvLock) {
                server = null
                platform = null
                try { srv.closeService() } catch (e: Throwable) {}
                try { srv.close() } catch (e: Throwable) {}
            }
            bootGuard.set(false)
            try { stopForeground(true) } catch (e: Exception) {}
            try { stopSelf() } catch (e: Exception) {}
        }
    }

    private fun shutdown() {
        log("S: shutdown")
        running = false
        synchronized(srvLock) {
            val s = server
            server = null
            try { platform?.closeTun() } catch (e: Throwable) {}
            platform = null
            try { s?.closeService() } catch (e: Exception) { Log.w("K128", "closeService: ${e.message}") }
            try { s?.close() } catch (e: Exception) { Log.w("K128", "close: ${e.message}") }
        }
        bootGuard.set(false)
        try { stopForeground(true) } catch (e: Exception) {}
        stopSelf()
    }

    override fun onDestroy() {
        log("D: onDestroy")
        shutdown()
        super.onDestroy()
    }

    private fun foreground(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CH, "Туннель", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n: Notification = Notification.Builder(this, CH)
            .setContentTitle("Кухня 128")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NID, n)
        }
    }
}
