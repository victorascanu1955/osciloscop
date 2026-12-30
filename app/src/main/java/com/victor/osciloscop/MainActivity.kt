package com.victor.osciloscop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var scopeView: OscilloscopeView
    private lateinit var statusTv: TextView
    private lateinit var sideScroll: ScrollView
    private lateinit var measOverlay: LinearLayout
    private lateinit var usbReader: UsbOscReader

    private lateinit var measRateTv: TextView
    private lateinit var measDtTv: TextView
    private lateinit var measCh1VppTv: TextView
    private lateinit var measCh1FreqTv: TextView
    private lateinit var measCh2VppTv: TextView
    private lateinit var measCh2FreqTv: TextView

    private lateinit var ovRateTv: TextView
    private lateinit var ovCh1Tv: TextView
    private lateinit var ovCh2Tv: TextView
    private lateinit var ovlCh1Badge: TextView
    private lateinit var ovlCh2Badge: TextView
    private lateinit var btnRun: Button
    private lateinit var btnSingle: Button

    private val rangeLabels = arrayOf("5x", "19.8x", "107.6x", "271.7x")
    private val rangeFactors = floatArrayOf(
        5f,
        1f + 4000f / (1000f * 270f / 1270f),
        1f + 4000f / (1000f * 39f / 1039f),
        1f + 4000f / (1000f * 15f / 1015f)
    )
    private var ch1RangeIdx = 3
    private var ch2RangeIdx = 3

    private var ch1Vref = UsbOscReader.VREF * 0.5f
    private var ch2Vref = UsbOscReader.VREF * 0.5f
    @Volatile private var lastRawFrame: OscFrame? = null

    private var ch1OvlUntilMs = 0L
    private var ch2OvlUntilMs = 0L
    private var ovlBlinkPhase = false

    private var isConnected = false
    private var isDemo = false
    private var isRunning = true
    private var singleArmed = false
    private var showSidePanel = true
    private var showMeasWindow = false

    private val vDivSteps = floatArrayOf(0.2f, 0.5f, 1.0f, 2.0f, 5.0f)
    private var ch1VIdx = 2
    private var ch2VIdx = 2

    private val tbLabels = arrayOf("20us", "50us", "100us", "200us", "500us", "1ms", "2ms", "5ms", "10ms")
    private val tbSecs = floatArrayOf(20e-6f, 50e-6f, 100e-6f, 200e-6f, 500e-6f, 1e-3f, 2e-3f, 5e-3f, 10e-3f)
    private val tbCmds = arrayOf("H", "H", "H", "A", "B", "C", "D", "E", "F")
    private var tbIdx = 4

    private var genEnabled = false
    private var genFreqHz = 1000
    private var genDutyPct = 50

    private val handler = Handler(Looper.getMainLooper())
    private var demoPhase = 0f

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbOscReader.ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        isConnected = usbReader.connect()
                        if (isConnected) onHardwareConnected()
                    } else {
                        statusTv.text = "Permisiune USB refuzata"
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (!isConnected && !isDemo) {
                        isConnected = usbReader.connect()
                        if (isConnected) onHardwareConnected()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    usbReader.disconnect()
                    isConnected = false
                }
            }
        }
    }

    private val demoRunnable = object : Runnable {
        override fun run() {
            if (isDemo && isRunning) {
                demoPhase += 0.25f
                val n = UsbOscReader.NUM_SAMPLES
                val dtUs = 9600L
                val dtSample = (dtUs * 1e-6f) / n
                val ch1Pin = FloatArray(n)
                val ch2Pin = FloatArray(n)
                for (i in 0 until n) {
                    val t = i * dtSample
                    ch1Pin[i] = 1.65f + 1.2f * sin(2f * PI.toFloat() * 1000f * t + demoPhase)
                    val s2 = sin(2f * PI.toFloat() * 500f * t + demoPhase)
                    ch2Pin[i] = 1.65f + 1.1f * max(-1f, min(1f, s2 * 12f))
                }
                processFrame(OscFrame(dtUs, ch1Pin, ch2Pin))
            }
            handler.postDelayed(this, 35)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(dp(6), dp(4), dp(6), dp(4))
            fitsSystemWindows = true
        }

        // Main horizontal split: Left = Oscilloscope (+ floating measure window), Right = Control panel
        val mainRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        val scopeContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }

        scopeView = OscilloscopeView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        scopeContainer.addView(scopeView)

        // Floating measurement window ("Fereastra Masura") over top-left of scope
        measOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#DD0F172A"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
        }
        measOverlay.addView(makeSectionTitle("MASURATORI LIVE", "#38BDF8"))
        ovRateTv = makeMonoText("Rata: -- kSPS | Cadru: -- ms", "#E2E8F0")
        ovCh1Tv = makeMonoText("CH1: --", "#00E676")
        ovCh2Tv = makeMonoText("CH2: --", "#38BDF8")
        measOverlay.addView(ovRateTv)
        measOverlay.addView(ovCh1Tv)
        measOverlay.addView(ovCh2Tv)
        scopeContainer.addView(measOverlay)

        // Permanent virtual OVL LEDs (top-right of scope view)
        val ovlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
        }
        fun makeOvlBadge(label: String): TextView = TextView(this).apply {
            text = "● $label OVL"
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#64748B"))
            setBackgroundColor(Color.parseColor("#CC0F172A"))
            setPadding(dp(7), dp(3), dp(7), dp(3))
        }
        ovlCh1Badge = makeOvlBadge("CH1")
        ovlCh2Badge = makeOvlBadge("CH2").apply {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(6), 0, 0, 0) }
            layoutParams = lp
        }
        ovlRow.addView(ovlCh1Badge)
        ovlRow.addView(ovlCh2Badge)
        scopeContainer.addView(ovlRow)

        // Right control panel (scrollable vertically, like laptop side panel)
        sideScroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true
            setBackgroundColor(Color.parseColor("#131B2E"))
            layoutParams = LinearLayout.LayoutParams(
                sdp(236), LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { setMargins(dp(6), 0, 0, 0) }
        }

        val sidePanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }

        fun makeChannelTopRow(
            btnOn: Button,
            btnAc: Button,
            initialRange: String,
            colorHex: String,
            onStep: (Int) -> String
        ): LinearLayout {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, sdp(2), 0, sdp(2)) }
            }
            btnOn.layoutParams = LinearLayout.LayoutParams(sdp(42), sdp(30)).apply { setMargins(0, 0, sdp(3), 0) }
            btnAc.layoutParams = LinearLayout.LayoutParams(sdp(42), sdp(30)).apply { setMargins(0, 0, sdp(4), 0) }
            val btnPrev = makeBtn("<", "#242B38").apply {
                layoutParams = LinearLayout.LayoutParams(sdp(28), sdp(30)).apply { setMargins(0, 0, sdp(2), 0) }
            }
            val valTv = TextView(this).apply {
                text = initialRange
                textSize = 11f * uiScale
                typeface = Typeface.MONOSPACE
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setTextColor(Color.parseColor(colorHex))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnNext = makeBtn(">", "#242B38").apply {
                layoutParams = LinearLayout.LayoutParams(sdp(28), sdp(30)).apply { setMargins(sdp(2), 0, 0, 0) }
            }
            btnPrev.setOnClickListener { valTv.text = onStep(-1) }
            btnNext.setOnClickListener { valTv.text = onStep(1) }
            row.addView(btnOn)
            row.addView(btnAc)
            row.addView(btnPrev)
            row.addView(valTv)
            row.addView(btnNext)
            return row
        }

        // --- CANAL 1 ---
        sidePanel.addView(makeSectionTitle("CANAL 1 (CH1)", "#00E676"))
        val btnCh1 = makeBtn("ON", "#166534")
        val btnCh1Ac = makeBtn("DC", "#1E3A2F")
        scopeView.ch1Probe = rangeFactors[ch1RangeIdx]

        fun formatVDiv(baseV: Float, probe: Float): String {
            val v = baseV * probe
            return when {
                v >= 1000f -> String.format("%.2fkV", v / 1000f)
                v >= 10f -> String.format("%.0fV", v)
                else -> String.format("%.1fV", v)
            }
        }

        scopeView.ch1VDiv = vDivSteps[ch1VIdx]
        val ch1VRow = makeStepperRow("V/div:", formatVDiv(vDivSteps[ch1VIdx], scopeView.ch1Probe), "#00E676",
            onPrev = { _ ->
                if (ch1VIdx > 0) ch1VIdx--
                scopeView.ch1VDiv = vDivSteps[ch1VIdx]
                scopeView.invalidate()
                formatVDiv(vDivSteps[ch1VIdx], scopeView.ch1Probe)
            },
            onNext = { _ ->
                if (ch1VIdx < vDivSteps.size - 1) ch1VIdx++
                scopeView.ch1VDiv = vDivSteps[ch1VIdx]
                scopeView.invalidate()
                formatVDiv(vDivSteps[ch1VIdx], scopeView.ch1Probe)
            }
        )
        sidePanel.addView(ch1VRow)
        sidePanel.addView(makeChannelTopRow(btnCh1, btnCh1Ac, rangeLabels[ch1RangeIdx], "#00E676") { dir ->
            ch1RangeIdx = (ch1RangeIdx + dir).coerceIn(0, rangeLabels.size - 1)
            scopeView.ch1Probe = rangeFactors[ch1RangeIdx]
            (ch1VRow.getChildAt(2) as? TextView)?.text = formatVDiv(vDivSteps[ch1VIdx], scopeView.ch1Probe)
            syncAttenuators()
            scopeView.invalidate()
            rangeLabels[ch1RangeIdx]
        }, sidePanel.indexOfChild(ch1VRow))

        val ch1PosRow = makeStepperRow("Poz Y:", "0.00d", "#00E676",
            onPrev = { _ ->
                scopeView.ch1PosDiv = max(-4.0f, scopeView.ch1PosDiv - 0.25f)
                scopeView.invalidate()
                String.format("%.2fd", scopeView.ch1PosDiv)
            },
            onNext = { _ ->
                scopeView.ch1PosDiv = min(4.0f, scopeView.ch1PosDiv + 0.25f)
                scopeView.invalidate()
                String.format("%.2fd", scopeView.ch1PosDiv)
            }
        )
        sidePanel.addView(ch1PosRow)

        // --- CANAL 2 ---
        sidePanel.addView(makeSectionTitle("CANAL 2 (CH2)", "#38BDF8"))
        val btnCh2 = makeBtn("ON", "#075985")
        val btnCh2Ac = makeBtn("DC", "#1B3147")
        scopeView.ch2Probe = rangeFactors[ch2RangeIdx]

        scopeView.ch2VDiv = vDivSteps[ch2VIdx]
        val ch2VRow = makeStepperRow("V/div:", formatVDiv(vDivSteps[ch2VIdx], scopeView.ch2Probe), "#38BDF8",
            onPrev = { _ ->
                if (ch2VIdx > 0) ch2VIdx--
                scopeView.ch2VDiv = vDivSteps[ch2VIdx]
                scopeView.invalidate()
                formatVDiv(vDivSteps[ch2VIdx], scopeView.ch2Probe)
            },
            onNext = { _ ->
                if (ch2VIdx < vDivSteps.size - 1) ch2VIdx++
                scopeView.ch2VDiv = vDivSteps[ch2VIdx]
                scopeView.invalidate()
                formatVDiv(vDivSteps[ch2VIdx], scopeView.ch2Probe)
            }
        )
        sidePanel.addView(ch2VRow)
        sidePanel.addView(makeChannelTopRow(btnCh2, btnCh2Ac, rangeLabels[ch2RangeIdx], "#38BDF8") { dir ->
            ch2RangeIdx = (ch2RangeIdx + dir).coerceIn(0, rangeLabels.size - 1)
            scopeView.ch2Probe = rangeFactors[ch2RangeIdx]
            (ch2VRow.getChildAt(2) as? TextView)?.text = formatVDiv(vDivSteps[ch2VIdx], scopeView.ch2Probe)
            syncAttenuators()
            scopeView.invalidate()
            rangeLabels[ch2RangeIdx]
        }, sidePanel.indexOfChild(ch2VRow))

        val ch2PosRow = makeStepperRow("Poz Y:", "0.00d", "#38BDF8",
            onPrev = { _ ->
                scopeView.ch2PosDiv = max(-4.0f, scopeView.ch2PosDiv - 0.25f)
                scopeView.invalidate()
                String.format("%.2fd", scopeView.ch2PosDiv)
            },
            onNext = { _ ->
                scopeView.ch2PosDiv = min(4.0f, scopeView.ch2PosDiv + 0.25f)
                scopeView.invalidate()
                String.format("%.2fd", scopeView.ch2PosDiv)
            }
        )
        sidePanel.addView(ch2PosRow)

        scopeView.onPosChanged = { ch, posDiv ->
            val row = if (ch == 1) ch1PosRow else ch2PosRow
            (row.getChildAt(2) as? TextView)?.text = String.format("%.2fd", posDiv)
        }

        // --- BAZA DE TIMP & TRIGGER ---
        sidePanel.addView(makeSectionTitle("TIMP & TRIGGER", "#F59E0B"))
        val tbRow = makeStepperRow("Timp:", "500us", "#E2E8F0",
            onPrev = { _ ->
                if (tbIdx > 0) tbIdx--
                scopeView.timePerDivSec = tbSecs[tbIdx]
                usbReader.sendCommand(tbCmds[tbIdx].toByteArray())
                scopeView.invalidate()
                tbLabels[tbIdx]
            },
            onNext = { _ ->
                if (tbIdx < tbLabels.size - 1) tbIdx++
                scopeView.timePerDivSec = tbSecs[tbIdx]
                usbReader.sendCommand(tbCmds[tbIdx].toByteArray())
                scopeView.invalidate()
                tbLabels[tbIdx]
            }
        )
        sidePanel.addView(tbRow)

        scopeView.onTimeScaleStep = { delta ->
            val nextIdx = (tbIdx + delta).coerceIn(0, tbLabels.size - 1)
            if (nextIdx != tbIdx) {
                tbIdx = nextIdx
                scopeView.timePerDivSec = tbSecs[tbIdx]
                usbReader.sendCommand(tbCmds[tbIdx].toByteArray())
                (tbRow.getChildAt(2) as? TextView)?.text = tbLabels[tbIdx]
                scopeView.invalidate()
            }
        }

        scopeView.onVertScaleStep = { ch, delta ->
            if (ch == 1) {
                val nextIdx = (ch1VIdx + delta).coerceIn(0, vDivSteps.size - 1)
                if (nextIdx != ch1VIdx) {
                    ch1VIdx = nextIdx
                    scopeView.ch1VDiv = vDivSteps[ch1VIdx]
                    (ch1VRow.getChildAt(2) as? TextView)?.text = "${vDivSteps[ch1VIdx]}V"
                    scopeView.invalidate()
                }
            } else {
                val nextIdx = (ch2VIdx + delta).coerceIn(0, vDivSteps.size - 1)
                if (nextIdx != ch2VIdx) {
                    ch2VIdx = nextIdx
                    scopeView.ch2VDiv = vDivSteps[ch2VIdx]
                    (ch2VRow.getChildAt(2) as? TextView)?.text = "${vDivSteps[ch2VIdx]}V"
                    scopeView.invalidate()
                }
            }
        }

        val btnTrigSrc = makeBtn("Trig: CH1", "#92400E")
        val btnTrigEdge = makeBtn("Rise", "#92400E")
        sidePanel.addView(makeRow(btnTrigSrc, btnTrigEdge))

        val trigLvlRow = makeStepperRow("Nivel:", "0.00V", "#F59E0B",
            onPrev = { _ ->
                scopeView.trigLevelV = max(-5.0f, scopeView.trigLevelV - 0.25f)
                scopeView.invalidate()
                String.format("%.2fV", scopeView.trigLevelV)
            },
            onNext = { _ ->
                scopeView.trigLevelV = min(5.0f, scopeView.trigLevelV + 0.25f)
                scopeView.invalidate()
                String.format("%.2fV", scopeView.trigLevelV)
            }
        )
        sidePanel.addView(trigLvlRow)

        // --- GENERATOR D9 ---
        sidePanel.addView(makeSectionTitle("GENERATOR D9 (0..5V)", "#FBBF24"))
        val btnGenD9 = makeBtn("Gen D9: OFF", "#334155")
        sidePanel.addView(makeRow(btnGenD9))

        val genFreqRow = makeStepperRow("Frecv:", formatGenFreq(genFreqHz), "#FBBF24",
            onPrev = { hold ->
                val step = when {
                    hold <= 5 -> 10
                    hold <= 15 -> 50
                    hold <= 30 -> 250
                    else -> 1000
                }
                genFreqHz = max(10, genFreqHz - step)
                if (genEnabled) sendGenCommand()
                formatGenFreq(genFreqHz)
            },
            onNext = { hold ->
                val step = when {
                    hold <= 5 -> 10
                    hold <= 15 -> 50
                    hold <= 30 -> 250
                    else -> 1000
                }
                genFreqHz = min(100000, genFreqHz + step)
                if (genEnabled) sendGenCommand()
                formatGenFreq(genFreqHz)
            }
        )
        sidePanel.addView(genFreqRow)

        val genDutyRow = makeStepperRow("Duty:", "$genDutyPct%", "#FBBF24",
            onPrev = { hold ->
                val step = if (hold <= 5) 1 else 5
                genDutyPct = max(1, genDutyPct - step)
                if (genEnabled) sendGenCommand()
                "$genDutyPct%"
            },
            onNext = { hold ->
                val step = if (hold <= 5) 1 else 5
                genDutyPct = min(99, genDutyPct + step)
                if (genEnabled) sendGenCommand()
                "$genDutyPct%"
            }
        )
        sidePanel.addView(genDutyRow)

        // --- MASURATORI (in panoul din dreapta, la fel ca pe laptop) ---
        sidePanel.addView(makeSectionTitle("MASURATORI", "#38BDF8"))
        measRateTv = makeMonoText("Rata: -- kSPS", "#E2E8F0")
        measDtTv = makeMonoText("Cadru: -- ms", "#E2E8F0")
        measCh1VppTv = makeMonoText("CH1 Vpp/avg: --", "#00E676")
        measCh1FreqTv = makeMonoText("CH1 Frecv: --", "#00E676")
        measCh2VppTv = makeMonoText("CH2 Vpp/avg: --", "#38BDF8")
        measCh2FreqTv = makeMonoText("CH2 Frecv: --", "#38BDF8")
        listOf(measRateTv, measDtTv, measCh1VppTv, measCh1FreqTv, measCh2VppTv, measCh2FreqTv)
            .forEach { sidePanel.addView(it) }

        sideScroll.addView(sidePanel)
        mainRow.addView(scopeContainer)
        mainRow.addView(sideScroll)

        // Bottom bar ("linia de jos"): quick connection/run/window buttons + status
        val botScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(4), 0, 0) }
        }
        val botBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnConnect = makeBtn("OTG Connect", "#0369A1")
        val btnWifi = makeBtn("Wi-Fi", "#0E7490")
        val btnDemo = makeBtn("Demo: OFF", "#334155")
        btnRun = makeBtn("RUN", "#15803D")
        btnSingle = makeBtn("Single", "#334155")
        val btnMeasWin = makeBtn("Masura", "#1E293B")
        val btnPanel = makeBtn("Panou: ON", "#1E293B")
        statusTv = TextView(this).apply {
            text = "Neconectat"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(dp(10), 0, dp(8), 0)
        }

        botBar.addView(btnConnect)
        botBar.addView(btnWifi)
        botBar.addView(btnDemo)
        botBar.addView(btnRun)
        botBar.addView(btnSingle)
        botBar.addView(btnMeasWin)
        botBar.addView(btnPanel)
        botBar.addView(statusTv)
        botScroll.addView(botBar)

        root.addView(mainRow)
        root.addView(botScroll)
        setContentView(root)

        usbReader = UsbOscReader(
            this,
            onFrame = { frame -> if (isRunning) processFrame(frame) },
            onStatus = { msg, conn ->
                runOnUiThread {
                    isConnected = conn
                    statusTv.text = msg
                    btnConnect.text = if (conn) "Deconecteaza" else "OTG Connect"
                    btnWifi.text = if (conn && msg.contains("Wi-Fi")) "Wi-Fi ON" else "Wi-Fi"
                }
            }
        )

        btnConnect.setOnClickListener {
            if (isConnected) {
                usbReader.disconnect()
            } else {
                isDemo = false
                btnDemo.text = "Demo: OFF"
                isConnected = usbReader.connect()
                if (isConnected) onHardwareConnected()
            }
        }

        btnWifi.setOnClickListener {
            if (isConnected) {
                usbReader.disconnect()
            } else {
                val options = arrayOf(
                    "Hotspot Osciloscop (192.168.4.1)",
                    "Router Acasa (192.168.0.200)",
                    "Alt IP:port..."
                )
                android.app.AlertDialog.Builder(this)
                    .setTitle("Conectare Wi-Fi")
                    .setItems(options) { _, which ->
                        isDemo = false
                        btnDemo.text = "Demo: OFF"
                        when (which) {
                            0 -> usbReader.connectWifi("192.168.4.1", 8888) {
                                runOnUiThread { onHardwareConnected() }
                            }
                            1 -> usbReader.connectWifi("192.168.0.200", 8888) {
                                runOnUiThread { onHardwareConnected() }
                            }
                            2 -> {
                                val input = EditText(this).apply { setText("192.168.0.200:8888") }
                                android.app.AlertDialog.Builder(this)
                                    .setTitle("Introdu IP:port")
                                    .setView(input)
                                    .setPositiveButton("Conecteaza") { _, _ ->
                                        val raw = input.text.toString().trim()
                                        val parts = raw.split(":")
                                        val host = parts.getOrNull(0)?.trim().orEmpty().ifEmpty { "192.168.4.1" }
                                        val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 8888
                                        usbReader.connectWifi(host, port) {
                                            runOnUiThread { onHardwareConnected() }
                                        }
                                    }
                                    .setNegativeButton("Anuleaza", null)
                                    .show()
                            }
                        }
                    }
                    .show()
            }
        }

        btnWifi.setOnLongClickListener {
            val input = EditText(this).apply {
                setText("192.168.4.1:8888")
            }
            android.app.AlertDialog.Builder(this)
                .setTitle("Conectare Wi-Fi (IP:port)")
                .setView(input)
                .setPositiveButton("Conecteaza") { _, _ ->
                    val raw = input.text.toString().trim()
                    val parts = raw.split(":")
                    val host = parts.getOrNull(0)?.trim().orEmpty().ifEmpty { "192.168.4.1" }
                    val port = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 8888
                    isDemo = false
                    btnDemo.text = "Demo: OFF"
                    usbReader.connectWifi(host, port) {
                        runOnUiThread { onHardwareConnected() }
                    }
                }
                .setNegativeButton("Anuleaza", null)
                .show()
            true
        }

        btnDemo.setOnClickListener {
            isDemo = !isDemo
            btnDemo.text = if (isDemo) "Demo: ON" else "Demo: OFF"
            btnDemo.setBackgroundColor(Color.parseColor(if (isDemo) "#0284C7" else "#334155"))
            if (isDemo && isConnected) usbReader.disconnect()
            statusTv.text = if (isDemo) "Mod Demo activ" else "Neconectat"
        }

        btnRun.setOnClickListener {
            singleArmed = false
            btnSingle.setBackgroundColor(Color.parseColor("#334155"))
            isRunning = !isRunning
            btnRun.text = if (isRunning) "RUN" else "STOP"
            btnRun.setBackgroundColor(Color.parseColor(if (isRunning) "#15803D" else "#B91C1C"))
        }

        btnSingle.setOnClickListener {
            singleArmed = true
            isRunning = true
            btnRun.text = "RUN"
            btnRun.setBackgroundColor(Color.parseColor("#15803D"))
            btnSingle.setBackgroundColor(Color.parseColor("#B45309"))
            statusTv.text = "Single: astept trigger..."
        }

        btnMeasWin.setOnClickListener {
            showMeasWindow = !showMeasWindow
            measOverlay.visibility = if (showMeasWindow) View.VISIBLE else View.GONE
            btnMeasWin.setBackgroundColor(Color.parseColor(if (showMeasWindow) "#0369A1" else "#1E293B"))
        }

        btnPanel.setOnClickListener {
            showSidePanel = !showSidePanel
            sideScroll.visibility = if (showSidePanel) View.VISIBLE else View.GONE
            btnPanel.text = if (showSidePanel) "Panou: ON" else "Panou: OFF"
        }

        btnCh1.setOnClickListener {
            scopeView.ch1Enabled = !scopeView.ch1Enabled
            btnCh1.text = if (scopeView.ch1Enabled) "ON" else "OFF"
            btnCh1.setBackgroundColor(Color.parseColor(if (scopeView.ch1Enabled) "#166534" else "#334155"))
            scopeView.invalidate()
        }
        btnCh1Ac.setOnClickListener {
            scopeView.ch1Ac = !scopeView.ch1Ac
            btnCh1Ac.text = if (scopeView.ch1Ac) "AC" else "DC"
            usbReader.sendCommand(if (scopeView.ch1Ac) "1".toByteArray() else "0".toByteArray())
        }

        btnCh2.setOnClickListener {
            scopeView.ch2Enabled = !scopeView.ch2Enabled
            btnCh2.text = if (scopeView.ch2Enabled) "ON" else "OFF"
            btnCh2.setBackgroundColor(Color.parseColor(if (scopeView.ch2Enabled) "#075985" else "#334155"))
            scopeView.invalidate()
        }
        btnCh2Ac.setOnClickListener {
            scopeView.ch2Ac = !scopeView.ch2Ac
            btnCh2Ac.text = if (scopeView.ch2Ac) "AC" else "DC"
            usbReader.sendCommand(if (scopeView.ch2Ac) "2".toByteArray() else "3".toByteArray())
        }

        btnTrigSrc.setOnClickListener {
            scopeView.trigOnCh1 = !scopeView.trigOnCh1
            btnTrigSrc.text = if (scopeView.trigOnCh1) "Trig: CH1" else "Trig: CH2"
            scopeView.invalidate()
        }
        btnTrigEdge.setOnClickListener {
            scopeView.trigRising = !scopeView.trigRising
            btnTrigEdge.text = if (scopeView.trigRising) "Rise" else "Fall"
            scopeView.invalidate()
        }

        btnGenD9.setOnClickListener {
            genEnabled = !genEnabled
            btnGenD9.text = if (genEnabled) "Gen D9: ON" else "Gen D9: OFF"
            btnGenD9.setBackgroundColor(Color.parseColor(if (genEnabled) "#B45309" else "#334155"))
            sendGenCommand()
        }

        val filter = IntentFilter().apply {
            addAction(UsbOscReader.ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }

        handler.post(demoRunnable)
        handler.post(ovlBlinkRunnable)
    }

    private fun formatGenFreq(hz: Int): String {
        return if (hz >= 10000) String.format("%.2fkHz", hz / 1000f) else "${hz}Hz"
    }

    private fun sendGenCommand() {
        val cmd = if (genEnabled) "G$genFreqHz,$genDutyPct\n" else "G0\n"
        usbReader.sendCommand(cmd.toByteArray())
    }

    private fun syncAttenuators() {
        val c1 = arrayOf("p", "q", "r", "s")[ch1RangeIdx]
        val c2 = arrayOf("t", "u", "v", "w")[ch2RangeIdx]
        usbReader.sendCommand(c1.toByteArray())
        usbReader.sendCommand(c2.toByteArray())
    }

    private fun onHardwareConnected() {
        isConnected = true
        syncHardware()
        scheduleAutoZero()
    }

    private fun scheduleAutoZero() {
        handler.postDelayed({ startAutoZero() }, 150L)
    }

    private fun startAutoZero() {
        if (!isConnected) return
        usbReader.sendCommand("zZ".toByteArray())
        handler.postDelayed({ finishAutoZero() }, 200L)
    }

    private fun finishAutoZero() {
        val f = lastRawFrame
        if (f != null) {
            val info = mutableListOf<String>()
            if (f.ch1Pin.isNotEmpty()) {
                val avg1 = f.ch1Pin.average().toFloat()
                if (avg1 in 0.5f..2.8f) {
                    ch1Vref = avg1
                    info.add(String.format("CH1=%.3fV", avg1))
                }
            }
            if (f.ch2Pin.isNotEmpty()) {
                val avg2 = f.ch2Pin.average().toFloat()
                if (avg2 in 0.5f..2.8f) {
                    ch2Vref = avg2
                    info.add(String.format("CH2=%.3fV", avg2))
                }
            }
            if (info.isNotEmpty()) {
                statusTv.text = "Auto-Zero OK: ${info.joinToString(", ")}"
            }
        }
        syncHardware()
    }

    private fun syncHardware() {
        usbReader.sendCommand(if (scopeView.ch1Ac) "1".toByteArray() else "0".toByteArray())
        usbReader.sendCommand(if (scopeView.ch2Ac) "2".toByteArray() else "3".toByteArray())
        syncAttenuators()
        usbReader.sendCommand(tbCmds[tbIdx].toByteArray())
        sendGenCommand()
    }

    private fun convertSamples(raw: FloatArray, isAc: Boolean, probe: Float, mid: Float): FloatArray {
        val dcOffset = if (isAc) 0f else mid
        return FloatArray(raw.size) { i -> (raw[i] - mid) * probe + dcOffset }
    }

    private fun estimateFreqHz(vals: FloatArray, dtUs: Long): Float? {
        if (vals.size < 10 || dtUs <= 0L) return null
        val vmin = vals.minOrNull() ?: return null
        val vmax = vals.maxOrNull() ?: return null
        val vpp = vmax - vmin
        if (vpp < 0.08f) return null
        val mid = 0.5f * (vmin + vmax)
        val hyst = vpp * 0.1f
        val crossings = mutableListOf<Int>()
        var armed = vals[0] < (mid - hyst)
        for (i in 1 until vals.size) {
            if (!armed && vals[i] < (mid - hyst)) {
                armed = true
            } else if (armed && vals[i] >= (mid + hyst)) {
                crossings.add(i)
                armed = false
            }
        }
        if (crossings.size < 2) return null
        val avgSamples = (crossings.last() - crossings.first()).toFloat() / (crossings.size - 1)
        val dtSampleS = (dtUs * 1e-6f) / vals.size
        val period = avgSamples * dtSampleS
        return if (period > 0f) 1f / period else null
    }

    private fun formatFreq(hz: Float?): String {
        if (hz == null) return "--"
        return if (hz >= 1000f) String.format("%.2f kHz", hz / 1000f) else String.format("%.1f Hz", hz)
    }

    private val ovlBlinkRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            ovlBlinkPhase = !ovlBlinkPhase
            fun updateBadge(badge: TextView, enabled: Boolean, untilMs: Long) {
                if (enabled && now < untilMs) {
                    if (ovlBlinkPhase) {
                        badge.setTextColor(Color.parseColor("#FFFFFF"))
                        badge.setBackgroundColor(Color.parseColor("#DC2626"))
                    } else {
                        badge.setTextColor(Color.parseColor("#FCA5A5"))
                        badge.setBackgroundColor(Color.parseColor("#7F1D1D"))
                    }
                } else {
                    badge.setTextColor(Color.parseColor("#64748B"))
                    badge.setBackgroundColor(Color.parseColor("#CC0F172A"))
                }
            }
            updateBadge(ovlCh1Badge, scopeView.ch1Enabled, ch1OvlUntilMs)
            updateBadge(ovlCh2Badge, scopeView.ch2Enabled, ch2OvlUntilMs)
            handler.postDelayed(this, 250)
        }
    }

    private fun processFrame(frame: OscFrame) {
        lastRawFrame = frame
        val nowMs = System.currentTimeMillis()
        if (frame.ch1Pin.any { it <= 0.03f || it >= 3.27f }) ch1OvlUntilMs = nowMs + 450L
        if (frame.ch2Pin.any { it <= 0.03f || it >= 3.27f }) ch2OvlUntilMs = nowMs + 450L
        val ch1 = convertSamples(frame.ch1Pin, scopeView.ch1Ac, scopeView.ch1Probe, ch1Vref)
        val ch2 = convertSamples(frame.ch2Pin, scopeView.ch2Ac, scopeView.ch2Probe, ch2Vref)

        var singleCaptured = false
        if (singleArmed) {
            val trigSrc = if (scopeView.trigOnCh1) ch1 else ch2
            if (!scopeView.hasTriggerHit(trigSrc, scopeView.trigRising, scopeView.trigLevelV)) {
                return
            }
            singleArmed = false
            isRunning = false
            singleCaptured = true
        }

        scopeView.updateData(frame.dtUs, ch1, ch2)

        val vpp1 = (ch1.maxOrNull() ?: 0f) - (ch1.minOrNull() ?: 0f)
        val avg1 = ch1.average().toFloat()
        val f1 = estimateFreqHz(ch1, frame.dtUs)

        val vpp2 = (ch2.maxOrNull() ?: 0f) - (ch2.minOrNull() ?: 0f)
        val avg2 = ch2.average().toFloat()
        val f2 = estimateFreqHz(ch2, frame.dtUs)

        val ksps = if (frame.dtUs > 0) (ch1.size * 1000f) / frame.dtUs else 0f
        val dtMs = frame.dtUs / 1000f

        runOnUiThread {
            if (singleCaptured) {
                btnRun.text = "STOP"
                btnRun.setBackgroundColor(Color.parseColor("#B91C1C"))
                btnSingle.setBackgroundColor(Color.parseColor("#334155"))
                statusTv.text = "Single: captura blocata"
            }
            measRateTv.text = String.format("Rata: %.1f kSPS", ksps)
            measDtTv.text = String.format("Cadru: %.2f ms", dtMs)
            measCh1VppTv.text = String.format("CH1 Vpp/avg: %.2fV / %.2fV", vpp1, avg1)
            measCh1FreqTv.text = "CH1 Frecv: ${formatFreq(f1)}"
            measCh2VppTv.text = String.format("CH2 Vpp/avg: %.2fV / %.2fV", vpp2, avg2)
            measCh2FreqTv.text = "CH2 Frecv: ${formatFreq(f2)}"

            if (showMeasWindow) {
                ovRateTv.text = String.format("Rata: %.1f kSPS | Cadru: %.2f ms", ksps, dtMs)
                ovCh1Tv.text = String.format("CH1: %.2f Vpp | avg %.2fV | %s", vpp1, avg1, formatFreq(f1))
                ovCh2Tv.text = String.format("CH2: %.2f Vpp | avg %.2fV | %s", vpp2, avg2, formatFreq(f2))
            }
        }
    }

    private val uiScale: Float
        get() = if (resources.configuration.smallestScreenWidthDp >= 600) 1.30f else 1.0f

    private fun sdp(v: Int): Int = dp((v * uiScale).toInt())

    private fun dp(v: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics
        ).toInt()
    }

    private fun makeSectionTitle(title: String, colorHex: String): TextView {
        return TextView(this).apply {
            text = title
            textSize = 11f * uiScale
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor(colorHex))
            setPadding(0, sdp(6), 0, sdp(2))
        }
    }

    private fun makeMonoText(initial: String, colorHex: String): TextView {
        return TextView(this).apply {
            text = initial
            textSize = 11f * uiScale
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor(colorHex))
            setPadding(0, sdp(1), 0, sdp(1))
        }
    }

    private fun makeRow(vararg views: View): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(2), 0, dp(2)) }
            views.forEach { v ->
                v.layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(dp(2), 0, dp(2), 0) }
                addView(v)
            }
        }
    }

    private fun makeStepperRow(
        label: String,
        initialValue: String,
        valueColorHex: String,
        onPrev: (Int) -> String,
        onNext: (Int) -> String
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(2), 0, dp(2)) }
        }
        val lbl = TextView(this).apply {
            text = label
            textSize = 11f * uiScale
            setTextColor(Color.parseColor("#CBD5E1"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnPrev = makeBtn("<", "#242B38").apply {
            layoutParams = LinearLayout.LayoutParams(sdp(34), sdp(30)).apply { setMargins(sdp(2), 0, sdp(2), 0) }
        }
        val valTv = TextView(this).apply {
            text = initialValue
            textSize = 11f * uiScale
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(valueColorHex))
            layoutParams = LinearLayout.LayoutParams(sdp(64), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val btnNext = makeBtn(">", "#242B38").apply {
            layoutParams = LinearLayout.LayoutParams(sdp(34), sdp(30)).apply { setMargins(sdp(2), 0, 0, 0) }
        }
        attachAutoRepeat(btnPrev) { hold -> valTv.text = onPrev(hold) }
        attachAutoRepeat(btnNext) { hold -> valTv.text = onNext(hold) }

        row.addView(lbl)
        row.addView(btnPrev)
        row.addView(valTv)
        row.addView(btnNext)
        return row
    }

    private fun attachAutoRepeat(btn: Button, step: (Int) -> Unit) {
        btn.isClickable = false
        btn.isFocusable = false
        var holdCount = 0
        var active = false
        val repeatRunnable = object : Runnable {
            override fun run() {
                if (!active) return
                holdCount++
                step(holdCount)
                handler.postDelayed(this, 75L)
            }
        }
        btn.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    active = true
                    holdCount = 1
                    handler.removeCallbacks(repeatRunnable)
                    step(holdCount)
                    handler.postDelayed(repeatRunnable, 280L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    active = false
                    holdCount = 0
                    v.isPressed = false
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    handler.removeCallbacks(repeatRunnable)
                    true
                }
                else -> true
            }
        }
    }

    private fun makeBtn(label: String, bgHex: String): Button {
        return Button(this).apply {
            text = label
            textSize = 11f * uiScale
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(bgHex))
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(sdp(8), sdp(5), sdp(8), sdp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(sdp(2), sdp(1), sdp(2), sdp(1)) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(demoRunnable)
        handler.removeCallbacks(ovlBlinkRunnable)
        unregisterReceiver(usbReceiver)
        usbReader.disconnect()
    }
}
