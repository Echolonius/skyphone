package com.skyphone.overlay.service

import android.content.Context
import android.media.*
import android.os.Handler
import android.os.Looper

/** Own the communication route only for the lifetime of this foreground session. */
class VoiceAudio(context: Context, private val interrupted: () -> Unit) : AudioDeviceCallback() {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener({ if (active && it < 0) interrupted() }, handler)
        .build()

    fun start() {
        check(!manager.isMicrophoneMute && manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        active = true
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        manager.registerAudioDeviceCallback(this, handler)
        route()
    }

    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = route()
    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = route()

    private fun route() {
        if (!active) return
        val devices = manager.availableCommunicationDevices
        val preferred = devices.firstOrNull { it.type in setOf(AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID) }
            ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        if (preferred != null && manager.communicationDevice?.id != preferred.id) {
            runCatching { manager.setCommunicationDevice(preferred) }
        }
    }

    fun close() {
        if (!active) return
        active = false
        manager.unregisterAudioDeviceCallback(this)
        runCatching { manager.clearCommunicationDevice() }
        manager.mode = AudioManager.MODE_NORMAL
        manager.abandonAudioFocusRequest(focus)
    }
}
