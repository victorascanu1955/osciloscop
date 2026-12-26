package com.victor.osciloscop

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

data class OscFrame(
    val dtUs: Long,
    val ch1Pin: FloatArray,
    val ch2Pin: FloatArray
)

class UsbOscReader(
    private val context: Context,
    private val onFrame: (OscFrame) -> Unit,
    private val onStatus: (String, Boolean) -> Unit
) {
    companion object {
        const val ACTION_USB_PERMISSION = "com.victor.osciloscop.USB_PERMISSION"
        const val NUM_SAMPLES = 256
        const val PACKET_BODY_LEN = 4 + 2 * NUM_SAMPLES
        const val VREF = 5.0f
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private var serialPort: UsbSerialPort? = null
    private var wifiSocket: Socket? = null
    private var wifiOut: OutputStream? = null
    private val running = AtomicBoolean(false)
    private var readerThread: Thread? = null

    fun connect(): Boolean {
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
        if (drivers.isEmpty()) {
            onStatus("Niciun Arduino gasit pe OTG", false)
            return false
        }
        val driver = drivers[0]
        val device: UsbDevice = driver.device

        if (!usbManager.hasPermission(device)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
            val intent = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION), flags)
            usbManager.requestPermission(device, intent)
            onStatus("Cere permisiune USB...", false)
            return false
        }

        val connection = usbManager.openDevice(device)
        if (connection == null) {
            onStatus("Nu pot deschide dispozitivul USB", false)
            return false
        }

        return try {
            val port = driver.ports[0]
            port.open(connection)
            port.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            // Esential pentru Arduino Leonardo (ATmega32U4): ridica DTR si RTS
            port.dtr = true
            port.rts = true
            serialPort = port
            startReaderLoop(port)
            val prodName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) device.productName else null
            onStatus("Conectat OTG: ${prodName ?: "Arduino"}", true)
            true
        } catch (e: Exception) {
            onStatus("Eroare USB: ${e.message}", false)
            disconnect()
            false
        }
    }

    fun connectWifi(host: String = "192.168.4.1", port: Int = 8888, onConnected: () -> Unit = {}) {
        disconnect()
        running.set(true)
        onStatus("Conectare Wi-Fi $host:$port...", false)
        readerThread = Thread {
            try {
                val sock = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    var wifiNet: Network? = null
                    for (net in cm.allNetworks) {
                        val caps = cm.getNetworkCapabilities(net)
                        if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            wifiNet = net
                            break
                        }
                    }
                    wifiNet?.socketFactory?.createSocket() ?: Socket()
                } else {
                    Socket()
                }
                sock.connect(InetSocketAddress(host, port), 3000)
                sock.tcpNoDelay = true
                sock.soTimeout = 300
                wifiSocket = sock
                wifiOut = sock.getOutputStream()
                val inp = sock.getInputStream()
                onStatus("Conectat Wi-Fi: $host:$port", true)
                onConnected()

                val rxBuf = ByteArray(4096)
                val stream = ByteArrayOutputStream()
                while (running.get()) {
                    try {
                        val n = inp.read(rxBuf)
                        if (n < 0) {
                            if (running.get()) {
                                onStatus("Wi-Fi deconectat de osciloscop", false)
                                running.set(false)
                            }
                            break
                        }
                        if (n > 0) {
                            stream.write(rxBuf, 0, n)
                            parseFrames(stream)
                        }
                    } catch (_: SocketTimeoutException) {
                        // asteptare normala
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    onStatus("Eroare Wi-Fi: ${e.message}", false)
                    running.set(false)
                }
            } finally {
                try { wifiSocket?.close() } catch (_: Exception) {}
                wifiSocket = null
                wifiOut = null
            }
        }.apply { isDaemon = true; start() }
    }

    fun sendCommand(cmd: ByteArray) {
        val port = serialPort
        val wOut = wifiOut
        if (port == null && wOut == null) return
        Thread {
            try {
                port?.write(cmd, 200)
                wOut?.write(cmd)
                wOut?.flush()
            } catch (_: Exception) {
            }
        }.start()
    }

    fun disconnect() {
        running.set(false)
        readerThread?.interrupt()
        readerThread = null
        try {
            serialPort?.close()
        } catch (_: Exception) {
        }
        serialPort = null
        try {
            wifiSocket?.close()
        } catch (_: Exception) {
        }
        wifiSocket = null
        wifiOut = null
        onStatus("Deconectat", false)
    }

    private fun startReaderLoop(port: UsbSerialPort) {
        running.set(true)
        readerThread = Thread {
            val rxBuf = ByteArray(4096)
            val stream = ByteArrayOutputStream()
            while (running.get()) {
                try {
                    val n = port.read(rxBuf, 100)
                    if (n > 0) {
                        stream.write(rxBuf, 0, n)
                        parseFrames(stream)
                    }
                } catch (e: Exception) {
                    if (running.get()) {
                        onStatus("Conexiune USB intrerupta", false)
                        running.set(false)
                    }
                    break
                }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun parseFrames(stream: ByteArrayOutputStream) {
        var data = stream.toByteArray()
        var idx = 0
        while (idx <= data.size - (2 + PACKET_BODY_LEN)) {
            if (data[idx] == 0xAA.toByte() && data[idx + 1] == 0x55.toByte()) {
                val bodyStart = idx + 2
                val dtUs = (data[bodyStart].toLong() and 0xFFL) or
                    ((data[bodyStart + 1].toLong() and 0xFFL) shl 8) or
                    ((data[bodyStart + 2].toLong() and 0xFFL) shl 16) or
                    ((data[bodyStart + 3].toLong() and 0xFFL) shl 24)

                val ch1 = FloatArray(NUM_SAMPLES)
                val ch2 = FloatArray(NUM_SAMPLES)
                val ch1Off = bodyStart + 4
                val ch2Off = ch1Off + NUM_SAMPLES
                for (i in 0 until NUM_SAMPLES) {
                    ch1[i] = (data[ch1Off + i].toInt() and 0xFF) * (VREF / 255.0f)
                    ch2[i] = (data[ch2Off + i].toInt() and 0xFF) * (VREF / 255.0f)
                }
                onFrame(OscFrame(dtUs, ch1, ch2))
                idx += 2 + PACKET_BODY_LEN
            } else {
                idx++
            }
        }
        if (idx > 0) {
            val remaining = data.copyOfRange(idx, data.size)
            stream.reset()
            stream.write(remaining)
        }
    }
}
