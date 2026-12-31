package ru.kukhnya128
import java.net.URL
import java.net.HttpURLConnection
import java.io.FileOutputStream
import android.provider.Settings

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import ru.kukhnya128.core.KeyParser
import ru.kukhnya128.core.ProfileStore
import ru.kukhnya128.core.StateMachine
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

class MainActivity : Activity() {

    private class Palette(
        val bg: Int,
        val surface: Int,
        val surface2: Int,
        val border: Int,
        val text: Int,
        val muted: Int,
        val accent: Int,
        val accentDim: Int,
        val warn: Int,
        val danger: Int,
        val btnBg: Int,
        val btnText: Int,
        val btnStopBg: Int,
        val btnStopText: Int,
        val rowActive: Int,
    )

    private lateinit var pal: Palette
    private lateinit var listBox: LinearLayout
    private lateinit var statusDot: View
    private lateinit var statusTitle: TextView
    private lateinit var metricsView: TextView
    private lateinit var connBtn: TextView

    private var snap = ProfileStore.Snapshot(emptyList(), null)
    private var state = StateMachine.State(StateMachine.Phase.EMPTY)
    private var errShown: String? = null
    private var handshakeStartedAt: Long = 0L

    private val handler = Handler(Looper.getMainLooper())
    private var tickerActive = false
    private var lastRx = -1L
    private var lastTx = -1L
    private var lastSampleMs = 0L
    private var rxSpeed = 0L
    private var txSpeed = 0L

    @Volatile private var pingToken = 0
    @Volatile private var lastPingMs = -1

    private val REQ_VPN = 4711
    private val REQ_IMG = 4712
    private val REQ_FILE = 4713
    private val REQ_CAM = 4714
    private val REQ_CAM_PERM = 4715
    private val HANDSHAKE_WAIT_MS = 22_000L

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!tickerActive) return
            when (state.phase) {
                StateMachine.Phase.HANDSHAKE -> {
                    val cur = selectedProfile()
                    if (KukhnyaVpn.running) {
                        if (cur != null) {
                            state = StateMachine.reduce(state, StateMachine.Event.HandshakeOk, cur)
                            ProfileStore.setConnectedId(this@MainActivity, snap.selected?.id)
                        } else {
                            state = StateMachine.State(StateMachine.Phase.ONLINE)
                        }
                        resetSpeedCounters()
                        startPingLoop()
                        renderBottom()
                        renderList()
                    } else {
                        val err = KukhnyaVpn.lastError
                        val timedOut = System.currentTimeMillis() - handshakeStartedAt > HANDSHAKE_WAIT_MS
                        if (!err.isNullOrBlank() || timedOut) {
                            val msg = err ?: "ядро не ответило"
                            errShown = msg
                            ProfileStore.setConnectedId(this@MainActivity, null)
                            state = if (cur != null) {
                                StateMachine.reduce(state, StateMachine.Event.Disconnect, cur)
                            } else {
                                StateMachine.State(StateMachine.Phase.EMPTY)
                            }
                            renderBottom()
                            renderList()
                            Toast.makeText(this@MainActivity, "Не подключилось: $msg", Toast.LENGTH_LONG).show()
                        }
                    }
                    handler.postDelayed(this, 500L)
                }
                StateMachine.Phase.ONLINE -> {
                    if (!KukhnyaVpn.running) {
                        stopPingLoop()
                        ProfileStore.setConnectedId(this@MainActivity, null)
                        val cur = selectedProfile()
                        state = if (cur != null) {
                            StateMachine.reduce(state, StateMachine.Event.Disconnect, cur)
                        } else {
                            StateMachine.State(StateMachine.Phase.EMPTY)
                        }
                        renderBottom()
                        renderList()
                        val err = KukhnyaVpn.lastError
                        if (!err.isNullOrBlank() && err != errShown) {
                            errShown = err
                            Toast.makeText(this@MainActivity, "Туннель: $err", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        sampleSpeed()
                        renderMetrics()
                        handler.postDelayed(this, 1000L)
                    }
                }
                else -> {
                    tickerActive = false
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pal = loadPalette()
        applySystemBars()
        buildUi()
        reloadProfiles()
        syncFromService()
        renderAll()
        checkAppUpdate(silent = true)
    }

    override fun onResume() {
        super.onResume()
        reloadProfiles()
        syncFromService()
        renderAll()
        if (state.phase == StateMachine.Phase.HANDSHAKE || state.phase == StateMachine.Phase.ONLINE) {
            startTicker()
            if (state.phase == StateMachine.Phase.ONLINE) startPingLoop()
        }
    }

    override fun onPause() {
        stopTicker()
        stopPingLoop()
        super.onPause()
    }

    override fun onDestroy() {
        stopTicker()
        stopPingLoop()
        super.onDestroy()
    }

    private fun isDark(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun dlgTheme(): Int =
        if (isDark()) android.R.style.Theme_DeviceDefault_Dialog_Alert
        else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert

    private fun loadPalette(): Palette = Palette(
        bg = getColor(R.color.k_bg),
        surface = getColor(R.color.k_surface),
        surface2 = getColor(R.color.k_surface2),
        border = getColor(R.color.k_border),
        text = getColor(R.color.k_text),
        muted = getColor(R.color.k_muted),
        accent = getColor(R.color.k_accent),
        accentDim = getColor(R.color.k_accent_dim),
        warn = getColor(R.color.k_warn),
        danger = getColor(R.color.k_danger),
        btnBg = getColor(R.color.k_btn_bg),
        btnText = getColor(R.color.k_btn_text),
        btnStopBg = getColor(R.color.k_btn_stop_bg),
        btnStopText = getColor(R.color.k_btn_stop_text),
        rowActive = getColor(R.color.k_row_active),
    )

    @Suppress("DEPRECATION")
    private fun applySystemBars() {
        try {
            window.statusBarColor = pal.surface
            window.navigationBarColor = pal.surface
            var flags = window.decorView.systemUiVisibility
            flags = if (!isDark()) {
                flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            } else {
                flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags = if (!isDark()) {
                    flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                } else {
                    flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                }
            }
            window.decorView.systemUiVisibility = flags
        } catch (_: Throwable) {}
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun round(color: Int, radiusDp: Int, strokeColor: Int = Color.TRANSPARENT, strokeDp: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = dp(radiusDp).toFloat()
        d.setColor(color)
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor)
        return d
    }

    private fun circle(fill: Int, strokeColor: Int = Color.TRANSPARENT, strokeDp: Float = 0f): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.OVAL
        d.setColor(fill)
        if (strokeDp > 0f) {
            val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, strokeDp, resources.displayMetrics).toInt().coerceAtLeast(1)
            d.setStroke(px, strokeColor)
        }
        return d
    }

    private fun divider(): View {
        val v = View(this)
        v.setBackgroundColor(pal.border)
        v.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        return v
    }

    private fun buildUi() {
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(pal.bg)
        root.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        // Верхняя панель: [выход], название, [i], [+]
        val topbar = LinearLayout(this)
        topbar.orientation = LinearLayout.HORIZONTAL
        topbar.gravity = Gravity.CENTER_VERTICAL
        topbar.setBackgroundColor(pal.surface)
        topbar.setPadding(dp(8), dp(6), dp(10), dp(6))
        topbar.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56))

        val exitBtn = android.widget.ImageView(this)
        exitBtn.setImageResource(R.drawable.ic_exit)
        exitBtn.setColorFilter(pal.text)
        exitBtn.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
        exitBtn.setPadding(dp(10), dp(10), dp(10), dp(10))
        exitBtn.contentDescription = "Выход"
        exitBtn.setOnClickListener {
            try {
                val i = Intent(this, KukhnyaVpn::class.java).apply { action = KukhnyaVpn.ACTION_STOP }
                startService(i)
            } catch (_: Throwable) {}
            finishAndRemoveTask()
            kotlin.system.exitProcess(0)
        }
        val exitLp = LinearLayout.LayoutParams(dp(42), dp(42))
        exitLp.rightMargin = dp(6)
        topbar.addView(exitBtn, exitLp)

        val title = TextView(this)
        title.text = "Кухня 128 VPN клиент"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        title.setTextColor(pal.text)
        title.typeface = Typeface.DEFAULT_BOLD
        topbar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val proBtn = TextView(this)
        proBtn.text = "ПРО"
        proBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        proBtn.setTextColor(pal.text)
        proBtn.typeface = Typeface.DEFAULT_BOLD
        proBtn.gravity = Gravity.CENTER
        proBtn.setPadding(dp(8), dp(4), dp(8), dp(4))
        proBtn.setOnClickListener { showProDialog() }
        topbar.addView(proBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)))

        val infoBtn = TextView(this)
        infoBtn.text = "i"
        infoBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        infoBtn.setTextColor(pal.text)
        infoBtn.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        infoBtn.gravity = Gravity.CENTER
        infoBtn.setOnClickListener { showInfoDialog() }
        topbar.addView(infoBtn, LinearLayout.LayoutParams(dp(42), dp(42)))

        val plusBtn = TextView(this)
        plusBtn.text = "+"
        plusBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
        plusBtn.setTextColor(pal.text)
        plusBtn.gravity = Gravity.CENTER
        plusBtn.setOnClickListener { showAddMenu(plusBtn) }
        topbar.addView(plusBtn, LinearLayout.LayoutParams(dp(42), dp(42)))

        root.addView(topbar)
        root.addView(divider())

        // Основное окно: только список строк профилей
        val scroll = ScrollView(this)
        scroll.isFillViewport = true
        listBox = LinearLayout(this)
        listBox.orientation = LinearLayout.VERTICAL
        scroll.addView(listBox, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(divider())

        // Нижняя строка: статус + пинг/скорость + кнопка
        val bottom = LinearLayout(this)
        bottom.orientation = LinearLayout.HORIZONTAL
        bottom.gravity = Gravity.CENTER_VERTICAL
        bottom.setBackgroundColor(pal.surface)
        bottom.setPadding(dp(16), dp(12), dp(14), dp(14))

        val statusBlock = LinearLayout(this)
        statusBlock.orientation = LinearLayout.VERTICAL

        val statusLine = LinearLayout(this)
        statusLine.orientation = LinearLayout.HORIZONTAL
        statusLine.gravity = Gravity.CENTER_VERTICAL

        statusDot = View(this)
        val dotLp = LinearLayout.LayoutParams(dp(9), dp(9))
        dotLp.rightMargin = dp(8)
        statusLine.addView(statusDot, dotLp)

        statusTitle = TextView(this)
        statusTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        statusTitle.setTextColor(pal.text)
        statusTitle.typeface = Typeface.DEFAULT_BOLD
        statusTitle.setSingleLine(true)
        statusLine.addView(statusTitle)
        statusBlock.addView(statusLine)

        metricsView = TextView(this)
        metricsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        metricsView.setTextColor(pal.muted)
        metricsView.setSingleLine(true)
        metricsView.ellipsize = TextUtils.TruncateAt.END
        val mlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        mlp.topMargin = dp(3)
        statusBlock.addView(metricsView, mlp)

        val sbLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        sbLp.rightMargin = dp(10)
        bottom.addView(statusBlock, sbLp)

        connBtn = TextView(this)
        connBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        connBtn.typeface = Typeface.DEFAULT_BOLD
        connBtn.gravity = Gravity.CENTER
        connBtn.setPadding(dp(16), dp(11), dp(16), dp(11))
        connBtn.setOnClickListener { onConnectClick() }
        bottom.addView(connBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        root.addView(bottom)
        setContentView(root)
    }

    private fun reloadProfiles() {
        snap = ProfileStore.load(this)
    }

    private fun parseProfile(item: ProfileStore.Item?): KeyParser.Profile? {
        if (item == null) return null
        val r = KeyParser.parse(item.raw)
        return if (r is KeyParser.Result.Ok) r.profile else null
    }

    private fun selectedProfile(): KeyParser.Profile? = parseProfile(snap.selected)

    private fun activeItem(): ProfileStore.Item? {
        val cid = ProfileStore.getConnectedId(this)
        return if (cid != null) snap.items.firstOrNull { it.id == cid } ?: snap.selected else snap.selected
    }

    private fun syncFromService() {
        val pr = selectedProfile()
        if (KukhnyaVpn.running) {
            state = StateMachine.State(
                phase = StateMachine.Phase.ONLINE,
                port = parseProfile(activeItem())?.ports?.firstOrNull()
            )
            resetSpeedCounters()
            return
        }
        if (state.phase == StateMachine.Phase.HANDSHAKE) return
        if (state.phase == StateMachine.Phase.ONLINE) {
            ProfileStore.setConnectedId(this, null)
            val err = KukhnyaVpn.lastError
            if (!err.isNullOrBlank() && err != errShown) {
                errShown = err
                Toast.makeText(this, "Туннель: $err", Toast.LENGTH_LONG).show()
            }
        }
        state = if (pr == null) {
            StateMachine.State(StateMachine.Phase.EMPTY)
        } else {
            StateMachine.reduce(
                StateMachine.State(StateMachine.Phase.IDLE),
                StateMachine.Event.ExpiryCheck,
                pr
            )
        }
    }

    private fun renderAll() {
        renderList()
        renderBottom()
    }

    private fun renderList() {
        listBox.removeAllViews()
        if (snap.items.isEmpty()) {
            val empty = LinearLayout(this)
            empty.orientation = LinearLayout.VERTICAL
            empty.gravity = Gravity.CENTER
            empty.setPadding(dp(24), dp(48), dp(24), dp(48))
            val t1 = TextView(this)
            t1.text = "Профилей пока нет"
            t1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            t1.setTextColor(pal.muted)
            t1.gravity = Gravity.CENTER
            empty.addView(t1)
            val t2 = TextView(this)
            t2.text = "Нажмите «+» сверху"
            t2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            t2.setTextColor(pal.muted)
            t2.gravity = Gravity.CENTER
            val lp2 = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp2.topMargin = dp(6)
            empty.addView(t2, lp2)
            listBox.addView(empty, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ))
            return
        }

        val selId = snap.selected?.id
        for (item in snap.items) {
            val selected = item.id == selId
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(18), dp(15), dp(18), dp(15))
            if (selected) row.setBackgroundColor(pal.rowActive)

            val radioOuter = LinearLayout(this)
            radioOuter.gravity = Gravity.CENTER
            radioOuter.background = circle(
                fill = Color.TRANSPARENT,
                strokeColor = if (selected) pal.accent else pal.muted,
                strokeDp = 1.8f
            )
            if (selected) {
                val inner = View(this)
                inner.background = circle(pal.accent)
                radioOuter.addView(inner, LinearLayout.LayoutParams(dp(8), dp(8)))
            }
            val rLp = LinearLayout.LayoutParams(dp(17), dp(17))
            rLp.rightMargin = dp(13)
            row.addView(radioOuter, rLp)

            val parsed = (KeyParser.parse(item.raw) as? KeyParser.Result.Ok)?.profile
            val cc = parsed?.country?.trim()?.uppercase()
            val flag = if (cc != null && cc.length == 2 && cc[0] in 'A'..'Z' && cc[1] in 'A'..'Z') {
                String(Character.toChars(0x1F1E6 + (cc[0] - 'A'))) +
                    String(Character.toChars(0x1F1E6 + (cc[1] - 'A')))
            } else ""

            val rawL = item.raw.lowercase()
            val protoParts = mutableListOf("VLESS")
            when {
                "type=grpc" in rawL -> protoParts.add("gRPC")
                "type=ws" in rawL -> protoParts.add("WS")
                "type=xhttp" in rawL -> protoParts.add("xHTTP")
                "type=tcp" in rawL -> protoParts.add("TCP")
            }
            if ("security=reality" in rawL) protoParts.add("Reality")
            else if ("security=tls" in rawL) protoParts.add("TLS")

            val textCol = LinearLayout(this)
            textCol.orientation = LinearLayout.VERTICAL

            val name = TextView(this)
            name.text = if (flag.isNotEmpty() && !item.name.contains(flag)) "$flag ${item.name}" else item.name
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            name.setTextColor(pal.text)
            name.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            name.setSingleLine(true)
            name.ellipsize = TextUtils.TruncateAt.END
            textCol.addView(name)

            val sub = TextView(this)
            sub.text = protoParts.joinToString(" · ")
            sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            sub.setTextColor(pal.muted)
            sub.setSingleLine(true)
            sub.ellipsize = TextUtils.TruncateAt.END
            val subLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            subLp.topMargin = dp(2)
            textCol.addView(sub, subLp)

            row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            val isOnline = state.phase == StateMachine.Phase.ONLINE && item.id == ProfileStore.getConnectedId(this)
            val isExpired = parsed?.isExpired() == true
            val days = parsed?.daysLeft()

            val badge = TextView(this)
            badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            badge.typeface = Typeface.DEFAULT_BOLD
            when {
                isOnline -> {
                    badge.text = "● Онлайн"
                    badge.setTextColor(pal.accent)
                }
                isExpired -> {
                    badge.text = "Истёк"
                    badge.setTextColor(Color.parseColor("#E5534B"))
                }
                days != null -> {
                    badge.text = if (days > 0) "${days} дн." else "<1 дн."
                    badge.setTextColor(if (days <= 3) Color.parseColor("#E69F00") else pal.muted)
                }
                else -> {
                    badge.text = "∞"
                    badge.setTextColor(pal.muted)
                }
            }
            val bLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            bLp.leftMargin = dp(10)
            row.addView(badge, bLp)

            row.setOnClickListener {
                if (state.phase == StateMachine.Phase.ONLINE && item.id != ProfileStore.getConnectedId(this)) {
                    Toast.makeText(this, "Сначала отключите текущий профиль", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (state.phase == StateMachine.Phase.HANDSHAKE) return@setOnClickListener
                ProfileStore.select(this, item.id)
                reloadProfiles()
                val pr = selectedProfile()
                state = if (pr == null) StateMachine.State(StateMachine.Phase.EMPTY)
                else StateMachine.reduce(StateMachine.State(StateMachine.Phase.IDLE), StateMachine.Event.ExpiryCheck, pr)
                renderAll()
            }

            row.setOnLongClickListener {
                confirmDelete(item)
                true
            }

            listBox.addView(row)
            listBox.addView(divider())
        }
    }

    private fun renderBottom() {
        when (state.phase) {
            StateMachine.Phase.ONLINE -> {
                statusDot.background = circle(pal.accent)
                statusTitle.text = "Подключено"
                connBtn.text = "Отключить"
                connBtn.setTextColor(pal.btnStopText)
                connBtn.background = round(pal.btnStopBg, 11, pal.border, 1)
            }
            StateMachine.Phase.HANDSHAKE -> {
                statusDot.background = circle(pal.warn)
                statusTitle.text = "Подключаюсь…"
                connBtn.text = "Стоп"
                connBtn.setTextColor(pal.btnStopText)
                connBtn.background = round(pal.btnStopBg, 11, pal.border, 1)
            }
            StateMachine.Phase.KEY_EXPIRED -> {
                statusDot.background = circle(pal.danger)
                statusTitle.text = "Ключ истёк"
                connBtn.text = "Подключить"
                connBtn.setTextColor(pal.btnStopText)
                connBtn.background = round(pal.btnStopBg, 11, pal.border, 1)
            }
            StateMachine.Phase.NO_NET -> {
                statusDot.background = circle(pal.muted)
                statusTitle.text = "Нет сети"
                connBtn.text = "Подключить"
                connBtn.setTextColor(pal.btnText)
                connBtn.background = round(pal.btnBg, 11)
            }
            else -> {
                statusDot.background = circle(pal.muted)
                statusTitle.text = "Отключено"
                connBtn.text = "Подключить"
                connBtn.setTextColor(pal.btnText)
                connBtn.background = round(pal.btnBg, 11)
            }
        }
        renderMetrics()
    }

    private fun renderMetrics() {
        metricsView.text = when (state.phase) {
            StateMachine.Phase.ONLINE -> {
                val pingPart = if (lastPingMs >= 0) "$lastPingMs мс" else "— мс"
                "$pingPart · ↓ ${fmtSpeed(rxSpeed)} · ↑ ${fmtSpeed(txSpeed)}"
            }
            StateMachine.Phase.HANDSHAKE -> snap.selected?.name ?: ""
            StateMachine.Phase.KEY_EXPIRED -> "Нужен новый ключ"
            else -> snap.selected?.name ?: "Добавьте профиль через «+»"
        }
    }

    private fun onConnectClick() {
        when (state.phase) {
            StateMachine.Phase.ONLINE, StateMachine.Phase.HANDSHAKE -> {
                stopTunnel()
                stopPingLoop()
                stopTicker()
                ProfileStore.setConnectedId(this, null)
                val pr = selectedProfile()
                state = if (pr != null) StateMachine.reduce(state, StateMachine.Event.Disconnect, pr)
                else StateMachine.State(StateMachine.Phase.EMPTY)
                renderBottom()
            }
            else -> {
                val item = snap.selected
                val pr = parseProfile(item)
                if (item == null || pr == null) {
                    Toast.makeText(this, "Сначала добавьте профиль через «+»", Toast.LENGTH_SHORT).show()
                    return
                }
                if (pr.isExpired()) {
                    state = StateMachine.State(StateMachine.Phase.KEY_EXPIRED)
                    renderBottom()
                    Toast.makeText(this, "Срок действия ключа закончился", Toast.LENGTH_LONG).show()
                    return
                }
                val ask = android.net.VpnService.prepare(this)
                if (ask != null) {
                    startActivityForResult(ask, REQ_VPN)
                } else {
                    startTunnel(item, pr)
                }
            }
        }
    }

    private fun startTunnel(item: ProfileStore.Item, pr: KeyParser.Profile) {
        errShown = null
        handshakeStartedAt = System.currentTimeMillis()
        ProfileStore.setConnectedId(this, item.id)
        state = StateMachine.reduce(state, StateMachine.Event.Connect, pr, true)
        renderBottom()

        val i = Intent(this, KukhnyaVpn::class.java)
        i.action = KukhnyaVpn.ACTION_START
        i.putExtra(KukhnyaVpn.EXTRA_LINK, item.raw)
        i.putExtra(KukhnyaVpn.EXTRA_NAME, item.name)
        startForegroundService(i)
        startTicker()
    }

    private fun stopTunnel() {
        val i = Intent(this, KukhnyaVpn::class.java)
        i.action = KukhnyaVpn.ACTION_STOP
        try {
            startService(i)
        } catch (e: Exception) {
            Toast.makeText(this, "Стоп: " + e.message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAddMenu(anchor: View) {
        val pm = PopupMenu(this, anchor)
        pm.menu.add(0, 1, 0, "Из буфера")
        pm.menu.add(0, 2, 1, "QR-код")
        pm.menu.add(0, 3, 2, "Из файла") // MAIN_S01_GUARD
        pm.setOnMenuItemClickListener { mi ->
            when (mi.itemId) {
                1 -> importFromClipboard()
                2 -> openCameraForQr() // MAIN_S02_GUARD
                3 -> pickKeyFile()
            }
            true
        }
        pm.show()
    }

    private fun extractAllVless(rawText: String): List<String> = KeyParser.extractAll(rawText)

    private fun askConstellationDialog() {
        val input = EditText(this)
        input.hint = "https://... или несколько ключей"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.setTextColor(pal.text)
        input.setHintTextColor(pal.muted)
        val box = LinearLayout(this)
        box.setPadding(dp(20), dp(10), dp(20), 0)
        box.addView(input, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        AlertDialog.Builder(this, dlgTheme())
            .setTitle("Загрузка списком")
            .setView(box)
            .setPositiveButton("Загрузить") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) {
                    fetchConstellationUrl(raw)
                } else {
                    val links = extractAllVless(raw)
                    if (links.isEmpty()) {
                        Toast.makeText(this, "Ключи не найдены", Toast.LENGTH_LONG).show()
                    } else {
                        val n = ProfileStore.addConstellation(this, links)
                        reloadProfiles()
                        renderAll()
                        Toast.makeText(this, "Созвездие: добавлено $n серв.", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun fetchConstellationUrl(urlStr: String) {
        Toast.makeText(this, "Загружаю список...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val conn = java.net.URL(urlStr).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                conn.setRequestProperty("User-Agent", "Kukhnya128/1.0")
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val links = extractAllVless(body)
                handler.post {
                    if (links.isEmpty()) {
                        Toast.makeText(this, "В списке нет поддерживаемых ключей", Toast.LENGTH_LONG).show()
                    } else {
                        val n = ProfileStore.addConstellation(this, links)
                        reloadProfiles()
                        renderAll()
                        Toast.makeText(this, "Список загружен: +$n", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                handler.post {
                    Toast.makeText(this, "Ошибка загрузки списка: " + (e.message ?: "сбой"), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun importFromClipboard() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val txt = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
            if (txt.startsWith("http://") || txt.startsWith("https://")) {
                fetchConstellationUrl(txt)
                return
            }
            val lines = txt.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            if (lines.size > 1) {
                importKeyList(lines)
                return
            }
            val link = KeyParser.extractFirst(txt)
            if (!link.isNullOrBlank() && saveKey(link)) return
        } catch (_: Exception) {}
        askKeyDialog()
    }

    private fun askKeyDialog() {
        val input = EditText(this)
        input.hint = "vless://, vmess://, trojan://, ss://, hy2://, tuic://, wireguard://"
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        input.setTextColor(pal.text)
        input.setHintTextColor(pal.muted)
        val box = LinearLayout(this)
        box.setPadding(dp(20), dp(10), dp(20), 0)
        box.addView(input, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        AlertDialog.Builder(this, dlgTheme())
            .setTitle("Вставить ключ")
            .setView(box)
            .setPositiveButton("Добавить") { _, _ ->
                val raw = input.text.toString().trim()
                if (raw.startsWith("http://") || raw.startsWith("https://")) {
                    fetchConstellationUrl(raw)
                } else {
                    val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                    if (lines.size > 1) importKeyList(lines) else saveKey(raw)
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // QR_CAMERA_MENU_GUARD
    private fun showQrSourceDialog() {
        val items = arrayOf("Камера", "Картинка / файл")
        android.app.AlertDialog.Builder(this)
            .setTitle("Сканировать QR")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openCameraForQr()
                    1 -> pickQrImage()
                }
            }
            .show()
    }

    private fun openCameraForQr() {
        if (android.os.Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.CAMERA), REQ_CAM_PERM)
            return
        }
        launchCameraIntent()
    }

    private fun launchCameraIntent() {
        try {
            val i = Intent(this, QrScannerActivity::class.java)
            startActivityForResult(i, REQ_CAM)
        } catch (t: Throwable) {
            Toast.makeText(this, "Камера не открылась: " + t.message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAM_PERM) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                launchCameraIntent()
            } else {
                Toast.makeText(this, "Нужен доступ к камере", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun pickQrImage() {
        try {
            val i = Intent(Intent.ACTION_GET_CONTENT)
            i.type = "image/*"
            i.addCategory(Intent.CATEGORY_OPENABLE)
            startActivityForResult(Intent.createChooser(i, "Выберите QR-картинку"), REQ_IMG)
        } catch (t: Throwable) {
            Toast.makeText(this, "Не открыть: " + t.message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickKeyFile() {
        try {
            val i = Intent(Intent.ACTION_GET_CONTENT)
            i.type = "*/*"
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "application/octet-stream", "image/*"))
            startActivityForResult(Intent.createChooser(i, "Файл с ключом"), REQ_FILE)
        } catch (t: Throwable) {
            Toast.makeText(this, "Не открыть: " + t.message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun importFromUri(u: Uri) {
        try {
            val bytes = if (u.scheme == "file") File(u.path ?: "").readBytes()
            else contentResolver.openInputStream(u)?.use { it.readBytes() }
            if (bytes == null) {
                Toast.makeText(this, "Файл не читается", Toast.LENGTH_SHORT).show()
                return
            }
            val text = try { String(bytes, Charsets.UTF_8).trim() } catch (_: Throwable) { "" }
            if (text.startsWith("http://") || text.startsWith("https://")) {
                fetchConstellationUrl(text)
                return
            }
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            if (lines.size > 1) {
                importKeyList(lines)
                return
            }
            val key = QrScan.fromBytes(bytes)
            if (key.isNullOrBlank()) {
                Toast.makeText(this, "Ключ или QR не найден", Toast.LENGTH_SHORT).show()
            } else {
                saveKey(key)
            }
        } catch (t: Throwable) {
            Toast.makeText(this, "Ошибка чтения: " + t.message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun importKeyList(lines: List<String>) {
        var added = 0
        var errors = 0
        var badStreak = 0
        var aborted = false
        for (line in lines.take(20)) {
            val item = ProfileStore.addOrSelect(this, line)
            if (item != null) {
                added++
                badStreak = 0
            } else {
                errors++
                badStreak++
                if (badStreak >= 5) {
                    aborted = true
                    break
                }
            }
        }
        if (added > 0) {
            reloadProfiles()
            if (state.phase != StateMachine.Phase.ONLINE && state.phase != StateMachine.Phase.HANDSHAKE) {
                val pr = selectedProfile()
                state = if (pr != null) StateMachine.reduce(StateMachine.State(StateMachine.Phase.IDLE), StateMachine.Event.ExpiryCheck, pr)
                else StateMachine.State(StateMachine.Phase.EMPTY)
            }
            renderAll()
        }
        val msg = when {
            aborted && added == 0 -> "Прервано: 5 ошибок подряд, ключи не найдены"
            aborted -> "Прервано (5 ошибок подряд): добавлено $added, ошибок $errors"
            errors > 0 -> "Добавлено: $added, ошибок: $errors"
            else -> "Добавлено: $added"
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun saveKey(raw: String): Boolean {
        val item = ProfileStore.addOrSelect(this, raw)
        if (item == null) {
            Toast.makeText(this, "Неправильный ключ", Toast.LENGTH_LONG).show()
            return false
        }
        reloadProfiles()
        if (state.phase != StateMachine.Phase.ONLINE && state.phase != StateMachine.Phase.HANDSHAKE) {
            val pr = selectedProfile()
            state = if (pr != null) StateMachine.reduce(StateMachine.State(StateMachine.Phase.IDLE), StateMachine.Event.ExpiryCheck, pr)
            else StateMachine.State(StateMachine.Phase.EMPTY)
        }
        renderAll()
        Toast.makeText(this, "Добавлено: " + item.name, Toast.LENGTH_SHORT).show()
        return true
    }

    private fun confirmDelete(item: ProfileStore.Item) {
        AlertDialog.Builder(this, dlgTheme())
            .setTitle("Удалить профиль?")
            .setMessage(item.name)
            .setPositiveButton("Удалить") { _, _ ->
                if (ProfileStore.getConnectedId(this) == item.id && KukhnyaVpn.running) {
                    stopTunnel()
                    stopPingLoop()
                    stopTicker()
                }
                snap = ProfileStore.remove(this, item.id)
                syncFromService()
                renderAll()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun showProDialog() {
        val prefs = getSharedPreferences("k128_pro", MODE_PRIVATE)
        val scroll = android.widget.ScrollView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val swAd = android.widget.Switch(this).apply {
            text = "Анти-реклама (AdGuard DoH)"
            isChecked = prefs.getBoolean("adguard", false)
            setPadding(0, dp(8), 0, dp(8))
        }
        val swRu = android.widget.Switch(this).apply {
            text = "Раздельное туннелирование (РФ напрямую)"
            isChecked = prefs.getBoolean("split_ru", false)
            setPadding(0, dp(8), 0, dp(8))
        }
        val splitBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), 0, dp(4))
            visibility = if (swRu.isChecked) View.VISIBLE else View.GONE
        }
        val swAuto = android.widget.Switch(this).apply {
            text = "Авто-пакет РФ (.ru/.рф, банки, VK, MAX)"
            isChecked = prefs.getBoolean("pro_split_auto", true)
            setPadding(0, dp(6), 0, dp(6))
        }
        val tvCustom = TextView(this).apply {
            text = "Свои исключения (домены и пакеты через запятую или с новой строки):"
            textSize = 12f
            setPadding(0, dp(6), 0, dp(4))
        }
        val etCustom = android.widget.EditText(this).apply {
            hint = "ozon.ru, com.example.app"
            setText(prefs.getString("pro_split_custom", ""))
            minLines = 2
            maxLines = 4
            isSingleLine = false
            textSize = 13f
        }
        splitBox.addView(swAuto)
        splitBox.addView(tvCustom)
        splitBox.addView(etCustom)
        swRu.setOnCheckedChangeListener { _, checked ->
            splitBox.visibility = if (checked) View.VISIBLE else View.GONE
        }
        box.addView(swAd)
        box.addView(swRu)
        box.addView(splitBox)
        scroll.addView(box)
        android.app.AlertDialog.Builder(this)
            .setTitle("ПРО")
            .setView(scroll)
            .setPositiveButton("Сохранить") { _, _ ->
                prefs.edit()
                    .putBoolean("adguard", swAd.isChecked)
                    .putBoolean("split_ru", swRu.isChecked)
                    .putBoolean("pro_split_auto", swAuto.isChecked)
                    .putString("pro_split_custom", etCustom.text.toString().trim())
                    .apply()
                Toast.makeText(this, "Сохранено. Переподключитесь для применения.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun makeQrBitmap(content: String, sizePx: Int): android.graphics.Bitmap? {
        return try {
            val hints = mapOf(
                com.google.zxing.EncodeHintType.MARGIN to 2,
                com.google.zxing.EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(
                content, com.google.zxing.BarcodeFormat.QR_CODE, sizePx, sizePx, hints
            )
            val bmp = android.graphics.Bitmap.createBitmap(sizePx, sizePx, android.graphics.Bitmap.Config.ARGB_8888)
            for (y in 0 until sizePx) {
                for (x in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                }
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    private fun shareChannel() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Кухня-128")
            putExtra(
                Intent.EXTRA_TEXT,
                "Кухня-128 — лёгкий клиент на базе sing-box.\nКанал и обновления: https://t.me/kukhnya128"
            )
        }
        startActivity(Intent.createChooser(intent, "Поделиться"))
    }

    private fun showInfoDialog() {
        val channelUrl = "https://t.me/kukhnya128"
        val msg =
            "Кухня-128 © 2026\n\n" +
            "Бесплатный лёгкий клиент на базе sing-box.\n" +
            "Канал обновлений и поддержки:\n$channelUrl\n\n" +
            "Отсканируй QR-код, чтобы открыть канал @kukhnya128."

        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
        }
        val tv = TextView(this).apply {
            text = msg
            textSize = 14f
        }
        box.addView(tv)

        makeQrBitmap(channelUrl, (200 * dp).toInt())?.let { bmp ->
            val iv = android.widget.ImageView(this).apply {
                setImageBitmap(bmp)
                setPadding(0, (14 * dp).toInt(), 0, (4 * dp).toInt())
            }
            box.addView(iv)
        }

        AlertDialog.Builder(this)
            .setTitle("О приложении")
            .setView(box)
            .setPositiveButton("Понятно", null)
            .setNegativeButton("Поделиться") { _, _ -> shareChannel() }
            .setNeutralButton("Обновления") { _, _ -> checkAppUpdate(silent = false) }
            .show()
    }

    private fun copyLogToClipboard() {
        try {
            val f = File(filesDir, "tun.log")
            val txt = if (f.exists() && f.length() > 0L) f.readText().takeLast(12000) else "(tun.log пуст)"
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("k128-log", txt))
            Toast.makeText(this, "Лог скопирован", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось: " + e.message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) {
            if (requestCode == REQ_VPN) {
                Toast.makeText(this, "Без разрешения VPN туннель не поднять", Toast.LENGTH_LONG).show()
            }
            return
        }
        when (requestCode) {
            REQ_VPN -> {
                val item = snap.selected ?: return
                val pr = parseProfile(item) ?: return
                startTunnel(item, pr)
            }
            REQ_CAM -> {
                if (resultCode == RESULT_OK) {
                    val raw = data?.getStringExtra(QrScannerActivity.EXTRA_QR_TEXT)
                    val key = if (!raw.isNullOrBlank()) QrScan.extractKey(raw) else null
                    if (key.isNullOrBlank()) {
                        Toast.makeText(this, "В QR-коде не найден ключ", Toast.LENGTH_SHORT).show()
                    } else {
                        saveKey(key)
                    }
                }
            }
            REQ_IMG, REQ_FILE -> {
                data?.data?.let { importFromUri(it) }
            }
        }
    }

    private fun startTicker() {
        if (tickerActive) return
        tickerActive = true
        handler.post(tickRunnable)
    }

    private fun stopTicker() {
        tickerActive = false
        handler.removeCallbacks(tickRunnable)
    }

    private fun readCounters(): Pair<Long, Long> {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        if (rx >= 0L && tx >= 0L) return rx to tx
        return TrafficStats.getTotalRxBytes().coerceAtLeast(0L) to TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
    }

    private fun resetSpeedCounters() {
        val (rx, tx) = readCounters()
        lastRx = rx
        lastTx = tx
        lastSampleMs = System.currentTimeMillis()
        rxSpeed = 0L
        txSpeed = 0L
    }

    private fun sampleSpeed() {
        val now = System.currentTimeMillis()
        val (rx, tx) = readCounters()
        val dt = now - lastSampleMs
        if (lastRx >= 0L && dt > 200L) {
            val dr = (rx - lastRx).coerceAtLeast(0L)
            val dtBytes = (tx - lastTx).coerceAtLeast(0L)
            rxSpeed = (dr * 1000L) / dt
            txSpeed = (dtBytes * 1000L) / dt
        }
        lastRx = rx
        lastTx = tx
        lastSampleMs = now
    }

    private fun fmtSpeed(bps: Long): String = when {
        bps < 1024L -> "0 КБ/с"
        bps < 1024L * 1024L -> "${bps / 1024L} КБ/с"
        else -> String.format(Locale.US, "%.1f МБ/с", bps / 1048576.0)
    }

    private fun startPingLoop() {
        val pr = parseProfile(activeItem()) ?: return
        val host = pr.address
        val port = pr.ports.firstOrNull() ?: 443
        val tok = ++pingToken
        Thread({
            while (pingToken == tok && KukhnyaVpn.running) {
                val ms = tcpPing(host, port)
                if (pingToken != tok) break
                lastPingMs = ms
                handler.post { if (state.phase == StateMachine.Phase.ONLINE) renderMetrics() }
                try { Thread.sleep(4500L) } catch (_: InterruptedException) { break }
            }
        }, "k128-ping").apply { isDaemon = true }.start()
    }

    private fun stopPingLoop() {
        pingToken++
        lastPingMs = -1
    }

    private fun tcpPing(host: String, port: Int): Int {
        return try {
            val t0 = System.nanoTime()
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 2500)
            }
            ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        } catch (_: Throwable) {
            -1
        }
    }

    private fun checkAppUpdate(silent: Boolean = false) {
        val checking = if (silent) null else AlertDialog.Builder(this)
            .setTitle("Обновления")
            .setMessage("Проверка новой версии...")
            .setCancelable(false)
            .show()
        Thread {
            try {
                val conn = URL("https://k128-net.site:8445/version.json").openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val obj = org.json.JSONObject(body)
                val remoteCode = obj.optInt("versionCode", 0)
                val remoteName = obj.optString("versionName", "")
                val apkUrl = obj.optString("url", "")
                val notes = obj.optString("notes", "")
                val pInfo = packageManager.getPackageInfo(packageName, 0)
                val localCode = if (android.os.Build.VERSION.SDK_INT >= 28) pInfo.longVersionCode.toInt() else @Suppress("DEPRECATION") pInfo.versionCode
                runOnUiThread {
                    checking?.dismiss()
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (remoteCode > localCode && apkUrl.isNotEmpty()) {
                        if (silent) {
                            val otaPrefs = getSharedPreferences("kukhnya_ota", MODE_PRIVATE)
                            if (otaPrefs.getInt("last_prompt_code", 0) >= remoteCode) return@runOnUiThread
                            otaPrefs.edit().putInt("last_prompt_code", remoteCode).apply()
                        }
                        val msg = buildString {
                            append("Доступна новая версия: $remoteName\n")
                            if (notes.isNotEmpty()) append("\n$notes")
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Доступно обновление")
                            .setMessage(msg)
                            .setPositiveButton("Установить") { _, _ -> downloadAndInstallApk(apkUrl, remoteName) }
                            .setNegativeButton("Позже", null)
                            .show()
                    } else if (!silent) {
                        AlertDialog.Builder(this)
                            .setTitle("Обновления")
                            .setMessage("У вас установлена актуальная версия (${pInfo.versionName}).")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    checking?.dismiss()
                    if (!silent && !isFinishing && !isDestroyed) {
                        AlertDialog.Builder(this)
                            .setTitle("Ошибка проверки")
                            .setMessage("Не удалось проверить обновления: ${e.message}")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
        }.start()
    }

    private fun downloadAndInstallApk(apkUrl: String, versionName: String) {
        if (android.os.Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Разрешение на установку")
                .setMessage("Разрешите установку приложений из этого источника, затем повторите обновление.")
                .setPositiveButton("Настройки") { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                }
                .setNegativeButton("Отмена", null)
                .show()
            return
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Загрузка $versionName")
            .setMessage("Скачивание APK...")
            .setCancelable(false)
            .show()
        Thread {
            try {
                val conn = URL(apkUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.instanceFollowRedirects = true
                val tmpFile = java.io.File(cacheDir, "update.apk.part")
                val outFile = java.io.File(cacheDir, "update.apk")
                try {
                    val code = conn.responseCode
                    if (code != HttpURLConnection.HTTP_OK) {
                        throw java.io.IOException("HTTP $code")
                    }
                    val expectedLen = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                    var totalRead = 0L
                    conn.inputStream.use { inp ->
                        FileOutputStream(tmpFile).use { out ->
                            val buf = ByteArray(65536)
                            while (true) {
                                val n = inp.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                totalRead += n
                            }
                            out.fd.sync()
                        }
                    }
                    if (totalRead <= 0L || (expectedLen > 0L && totalRead != expectedLen)) {
                        tmpFile.delete()
                        throw java.io.IOException("Неполная загрузка ($totalRead / $expectedLen)")
                    }
                    val pkgInfo = packageManager.getPackageArchiveInfo(tmpFile.absolutePath, 0)
                    if (pkgInfo == null) {
                        tmpFile.delete()
                        throw java.io.IOException("Повреждённый APK")
                    }
                    if (outFile.exists()) outFile.delete()
                    if (!tmpFile.renameTo(outFile)) {
                        tmpFile.copyTo(outFile, overwrite = true)
                        tmpFile.delete()
                    }
                } finally {
                    conn.disconnect()
                }
                runOnUiThread {
                    dlg.dismiss()
                    val apkUri = Uri.parse("content://$packageName.apkprovider/update.apk")
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(apkUri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    dlg.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle("Ошибка загрузки")
                        .setMessage("Не удалось скачать APK: ${e.message}")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }.start()
    }

}
