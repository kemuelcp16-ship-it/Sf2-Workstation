package com.meuestudio.sf2player

import android.content.Context
import android.content.pm.ActivityInfo
import android.hardware.usb.UsbManager
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.getcapacitor.BridgeActivity

class MainActivity : BridgeActivity() {
    private var midiManager: MidiManager? = null
    private var openPort: MidiOutputPort? = null
    private var connectedDeviceName: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )

        val webView: WebView = this.bridge.webView
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        webView.addJavascriptInterface(MidiBridge(), "AndroidMIDI")

        midiManager = getSystemService(Context.MIDI_SERVICE) as? MidiManager
        setupMidiListener()
    }

    private fun setupMidiListener() {
        val manager = midiManager ?: return
        val handler = Handler(Looper.getMainLooper())

        manager.registerDeviceCallback(object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(device: MidiDeviceInfo) {
                connectToDevice(device)
            }

            override fun onDeviceRemoved(device: MidiDeviceInfo) {
                connectedDeviceName = ""
                notifyWebMidiStatus("MIDI: Controlador desconectado.")
            }
        }, handler)

        val devices = manager.devices
        if (devices.isNotEmpty()) {
            connectToDevice(devices[0])
        }
    }

    private fun connectToDevice(deviceInfo: MidiDeviceInfo) {
        val manager = midiManager ?: return
        if (deviceInfo.outputPortCount == 0) return

        val props = deviceInfo.properties
        val name = props.getString(MidiDeviceInfo.PROPERTY_NAME)
            ?: props.getString(MidiDeviceInfo.PROPERTY_PRODUCT)
            ?: "Controlador USB MIDI"

        manager.openDevice(deviceInfo, { device ->
            if (device == null) {
                notifyWebMidiStatus("MIDI: Falha ao abrir dispositivo.")
                return@openDevice
            }
            try {
                openPort?.close()
                val port = device.openOutputPort(0)
                if (port != null) {
                    openPort = port
                    connectedDeviceName = name
                    notifyWebMidiStatus("MIDI: $name")
                    port.connect(object : MidiReceiver() {
                        override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                            var i = offset
                            val end = offset + count
                            while (i < end) {
                                val status = msg[i].toInt() and 0xFF
                                if (status >= 0xF0) {
                                    i++
                                    continue
                                }
                                val cmd = status and 0xF0
                                if (cmd == 0xC0 || cmd == 0xD0) {
                                    if (i + 1 < end) {
                                        val d1 = msg[i + 1].toInt() and 0xFF
                                        sendMidiToWeb(status, d1, 0)
                                        i += 2
                                    } else {
                                        break
                                    }
                                } else {
                                    if (i + 2 < end) {
                                        val d1 = msg[i + 1].toInt() and 0xFF
                                        val d2 = msg[i + 2].toInt() and 0xFF
                                        sendMidiToWeb(status, d1, d2)
                                        i += 3
                                    } else {
                                        break
                                    }
                                }
                            }
                        }
                    })
                }
            } catch (e: Exception) {
                notifyWebMidiStatus("Erro MIDI: ${e.message}")
            }
        }, Handler(Looper.getMainLooper()))
    }

    private fun sendMidiToWeb(status: Int, data1: Int, data2: Int) {
        runOnUiThread {
            bridge?.webView?.evaluateJavascript(
                "if(window.onNativeMidi) window.onNativeMidi($status, $data1, $data2);",
                null
            )
        }
    }

    private fun notifyWebMidiStatus(text: String) {
        val safeText = text.replace("'", "\\'")
        runOnUiThread {
            bridge?.webView?.evaluateJavascript(
                "if(window.onNativeMidiStatus) window.onNativeMidiStatus('$safeText');",
                null
            )
        }
    }

    inner class MidiBridge {
        @JavascriptInterface
        fun scanDevices(): String {
            val manager = midiManager ?: return "MIDI não suportado."
            val devices = manager.devices
            if (devices.isEmpty()) {
                val usbManager = getSystemService(Context.USB_SERVICE) as? UsbManager
                val usbCount = usbManager?.deviceList?.size ?: 0
                return if (usbCount > 0) {
                    "USB ativo ($usbCount), sem porta MIDI"
                } else {
                    "MIDI: Nenhum controlador"
                }
            }
            connectToDevice(devices[0])
            return if (connectedDeviceName.isNotEmpty()) {
                "MIDI: $connectedDeviceName"
            } else {
                "Conectando controlador..."
            }
        }
    }
}
