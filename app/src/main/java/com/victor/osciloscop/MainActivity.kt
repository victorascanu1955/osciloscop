package com.victor.osciloscop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class MainActivity : AppCompatActivity() {

    private lateinit var scopeView: OscilloscopeView
    private lateinit var statusTv: TextView
    private lateinit var measTv: TextView
    private lateinit var usbReader: UsbOscReader

    private var isConnected = false
    private var isDemo = false
    private var isRunning = true

    private val vDivSteps = floatArrayOf(0.2f, 0.5f, 1.0f, 2.0f, 5.0f)
    private var ch1VIdx = 2
    private var ch2VIdx = 2

    private val tbLabels = arrayOf("200us", "500us", "1ms", "2ms", "5ms", "10ms")
    private val tbSecs = floatArrayOf(200e-6f, 500e-6f, 1e-3f, 2e-3f, 5e-3f, 10e-3f)
    private val tbCmds = arrayOf("A", "B", "C", "D", "E", "F")
    private var tbIdx = 1

    private var genEnabled = false
    private val genFreqs = intArrayOf(100, 500, 1000, 2000, 5000, 10000, 20000, 50000, 100000)
    private val genFreqLabels = arrayOf("100Hz", "500Hz", "1kHz", "2kHz", "5kHz", "10kHz", "20kHz", "50kHz", "100kHz")
    private var genFreqIdx = 2
    private val genDuties = intArrayOf(10, 25, 50, 75, 90)
    private var genDutyIdx = 2

    private val handler = Handler(Looper.getMainLooper())
    private var demoPhase = 0f

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbOscReader.ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (granted) {
                        isConnected = usbReader.connect()
                        if (isConnected) syncHardware()
                    } else {
                        statusTv.text = "Permisiune USB refuzata"
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    if (!isConnected && !isDemo) {
                        isConnected = usbReader.connect()
                        if (isConnected) syncHardware()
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
                    ch1Pin[i] = 2.5f + 1.8f * sin(2f * PI.toFloat() * 1000f * t + demoPhase)
                    val s2 = sin(2f * PI.toFloat() * 500f * t + demoPhase)
                    ch2Pin[i] = 2.5f + 1.5f * max(-1f, min(1f, s2 * 12f))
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
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(12, 8, 12, 8)
            fitsSystemWindows = true
        }

        // Top bar
        val topScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnConnect = makeBtn("OTG Connect", "#0369A1")
        val btnDemo = makeBtn("Demo: OFF", "#334155")
        val btnRun = makeBtn("RUN", "#15803D")
        statusTv = TextView(this).apply {
            text = "Neconectat"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setPadding(14, 0, 14, 0)
        }
        measTv = TextView(this).apply {
            text = "CH1: -- | CH2: --"
            setTextColor(Color.parseColor("#38BDF8"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            gravity = Gravity.END
        }

        topBar.addView(btnConnect)
        topBar.addView(btnDemo)
        topBar.addView(btnRun)
        topBar.addView(statusTv)
        topBar.addView(measTv)

        // Oscilloscope canvas
        scopeView = OscilloscopeView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { setMargins(0, 6, 0, 6) }
        }

        // Bottom controls
        val botScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        val botBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnCh1 = makeBtn("CH1: ON", "#166534")
        val btnCh1Ac = makeBtn("CH1: DC", "#1E3A2F")
        val btnCh1Probe = makeBtn("1x", "#334155")
        val btnCh1V = makeBtn("1.0V/div", "#334155")

        val btnCh2 = makeBtn("CH2: ON", "#075985")
        val btnCh2Ac = makeBtn("CH2: DC", "#1B3147")
        val btnCh2Probe = makeBtn("1x", "#334155")
        val btnCh2V = makeBtn("1.0V/div", "#334155")

        val btnTb = makeBtn("500us/div", "#475569")
        val btnTrigSrc = makeBtn("Trig: CH1", "#92400E")
        val btnTrigEdge = makeBtn("Edge: Rise", "#92400E")

        val btnGenD9 = makeBtn("D9: OFF", "#334155")
        val btnGenFreq = makeBtn("1kHz", "#475569")
        val btnGenDuty = makeBtn("50%", "#475569")

        listOf(
            btnCh1, btnCh1Ac, btnCh1Probe, btnCh1V,
            btnCh2, btnCh2Ac, btnCh2Probe, btnCh2V,
            btnTb, btnTrigSrc, btnTrigEdge,
            btnGenD9, btnGenFreq, btnGenDuty
        ).forEach { botBar.addView(it) }

        topScroll.addView(topBar)
        botScroll.addView(botBar)
        root.addView(topScroll)
        root.addView(scopeView)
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
                if (isConnected) syncHardware()
            }
        }

        btnDemo.setOnClickListener {
            isDemo = !isDemo
            btnDemo.text = if (isDemo) "Demo: ON" else "Demo: OFF"
            if (isDemo && isConnected) usbReader.disconnect()
            statusTv.text = if (isDemo) "Mod Demo activ" else "Neconectat"
        }

        btnRun.setOnClickListener {
            isRunning = !isRunning
            btnRun.text = if (isRunning) "RUN" else "STOP"
            btnRun.setBackgroundColor(Color.parseColor(if (isRunning) "#15803D" else "#B91C1C"))
        }

        btnCh1.setOnClickListener {
            scopeView.ch1Enabled = !scopeView.ch1Enabled
            btnCh1.text = if (scopeView.ch1Enabled) "CH1: ON" else "CH1: OFF"
            scopeView.invalidate()
        }
        btnCh1Ac.setOnClickListener {
            scopeView.ch1Ac = !scopeView.ch1Ac
            btnCh1Ac.text = if (scopeView.ch1Ac) "CH1: AC" else "CH1: DC"
            usbReader.sendCommand(if (scopeView.ch1Ac) "1".toByteArray() else "0".toByteArray())
        }
        btnCh1Probe.setOnClickListener {
            scopeView.ch1Probe = if (scopeView.ch1Probe == 1f) 10f else 1f
            btnCh1Probe.text = if (scopeView.ch1Probe == 10f) "10x" else "1x"
            scopeView.invalidate()
        }
        btnCh1V.setOnClickListener {
            ch1VIdx = (ch1VIdx + 1) % vDivSteps.size
            scopeView.ch1VDiv = vDivSteps[ch1VIdx]
            btnCh1V.text = "${vDivSteps[ch1VIdx]}V/div"
            scopeView.invalidate()
        }

        btnCh2.setOnClickListener {
            scopeView.ch2Enabled = !scopeView.ch2Enabled
            btnCh2.text = if (scopeView.ch2Enabled) "CH2: ON" else "CH2: OFF"
            scopeView.invalidate()
        }
        btnCh2Ac.setOnClickListener {
            scopeView.ch2Ac = !scopeView.ch2Ac
            btnCh2Ac.text = if (scopeView.ch2Ac) "CH2: AC" else "CH2: DC"
            usbReader.sendCommand(if (scopeView.ch2Ac) "2".toByteArray() else "3".toByteArray())
        }
        btnCh2Probe.setOnClickListener {
            scopeView.ch2Probe = if (scopeView.ch2Probe == 1f) 10f else 1f
            btnCh2Probe.text = if (scopeView.ch2Probe == 10f) "10x" else "1x"
            scopeView.invalidate()
        }
        btnCh2V.setOnClickListener {
            ch2VIdx = (ch2VIdx + 1) % vDivSteps.size
            scopeView.ch2VDiv = vDivSteps[ch2VIdx]
            btnCh2V.text = "${vDivSteps[ch2VIdx]}V/div"
            scopeView.invalidate()
        }

        btnTb.setOnClickListener {
            tbIdx = (tbIdx + 1) % tbLabels.size
            scopeView.timePerDivSec = tbSecs[tbIdx]
            btnTb.text = "${tbLabels[tbIdx]}/div"
            usbReader.sendCommand(tbCmds[tbIdx].toByteArray())
            scopeView.invalidate()
        }

        btnTrigSrc.setOnClickListener {
            scopeView.trigOnCh1 = !scopeView.trigOnCh1
            btnTrigSrc.text = if (scopeView.trigOnCh1) "Trig: CH1" else "Trig: CH2"
            scopeView.invalidate()
        }
        btnTrigEdge.setOnClickListener {
            scopeView.trigRising = !scopeView.trigRising
            btnTrigEdge.text = if (scopeView.trigRising) "Edge: Rise" else "Edge: Fall"
            scopeView.invalidate()
        }

        btnGenD9.setOnClickListener {
            genEnabled = !genEnabled
            btnGenD9.text = if (genEnabled) "D9: ON" else "D9: OFF"
            btnGenD9.setBackgroundColor(Color.parseColor(if (genEnabled) "#B45309" else "#334155"))
            sendGenCommand()
        }
        btnGenFreq.setOnClickListener {
            genFreqIdx = (genFreqIdx + 1) % genFreqs.size
            btnGenFreq.text = genFreqLabels[genFreqIdx]
            if (genEnabled) sendGenCommand()
        }
        btnGenDuty.setOnClickListener {
            genDutyIdx = (genDutyIdx + 1) % genDuties.size
            btnGenDuty.text = "${genDuties[genDutyIdx]}%"
            if (genEnabled) sendGenCommand()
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
    }

    private fun sendGenCommand() {
        val cmd = if (genEnabled) "G${genFreqs[genFreqIdx]},${genDuties[genDutyIdx]}\n" else "G0\n"
        usbReader.sendCommand(cmd.toByteArray())
    }

    private fun syncHardware() {
        usbReader.sendCommand(if (scopeView.ch1Ac) "1".toByteArray() else "0".toByteArray())
        usbReader.sendCommand(if (scopeView.ch2Ac) "2".toByteArray() else "3".toByteArray())
        usbReader.sendCommand(tbCmds[tbIdx].toByteArray())
        sendGenCommand()
    }

    private fun convertSamples(raw: FloatArray, isAc: Boolean, probe: Float): FloatArray {
        val gain = if (isAc) 1.0f else 2.0f
        return FloatArray(raw.size) { i -> (raw[i] - 2.5f) * gain * probe }
    }

    private fun processFrame(frame: OscFrame) {
        val ch1 = convertSamples(frame.ch1Pin, scopeView.ch1Ac, scopeView.ch1Probe)
        val ch2 = convertSamples(frame.ch2Pin, scopeView.ch2Ac, scopeView.ch2Probe)
        scopeView.updateData(frame.dtUs, ch1, ch2)

        val vpp1 = (ch1.maxOrNull() ?: 0f) - (ch1.minOrNull() ?: 0f)
        val vpp2 = (ch2.maxOrNull() ?: 0f) - (ch2.minOrNull() ?: 0f)
        val ksps = if (frame.dtUs > 0) (ch1.size * 1000f) / frame.dtUs else 0f
        runOnUiThread {
            measTv.text = String.format("CH1 Vpp: %.2fV | CH2 Vpp: %.2fV | %.1f kSPS", vpp1, vpp2, ksps)
        }
    }

    private fun makeBtn(label: String, bgHex: String): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor(bgHex))
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(18, 10, 18, 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(4, 2, 4, 2) }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(demoRunnable)
        unregisterReceiver(usbReceiver)
        usbReader.disconnect()
    }
}
