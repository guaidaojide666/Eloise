package com.eloise.app.core.call

import android.content.Context
import android.media.*
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CallRoute(val id: Int, val type: Int, val label: String)
data class CallRouteState(val active: Boolean = false, val routes: List<CallRoute> = emptyList(),
    val currentId: Int? = null, val label: String = "系统输出", val notice: String? = null)

@Suppress("DEPRECATION")
class CallAudioRoutes(context: Context, private val interrupted: () -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(CallRouteState())
    val state = _state.asStateFlow()
    private var previousMode = AudioManager.MODE_NORMAL
    private var previousSpeaker = false
    private var focus: AudioFocusRequest? = null
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { refresh() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { refresh() }
    }
    private var modernListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private fun label(type: Int) = when(type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "听筒"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "扬声器"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "蓝牙耳机"
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET -> "有线耳机"
        else -> "外接音频设备"
    }
    fun refresh() {
        if(!_state.value.active) return
        runCatching {
            if(Build.VERSION.SDK_INT >= 31) {
                val available = audio.availableCommunicationDevices
                val current = audio.communicationDevice
                _state.value = _state.value.copy(routes = available.map { CallRoute(it.id, it.type, label(it.type)) },
                    currentId = current?.id, label = current?.let { label(it.type) } ?: "系统输出")
            } else {
                _state.value = _state.value.copy(routes = listOf(CallRoute(-1, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, "听筒／耳机"),
                    CallRoute(-2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "扬声器")),
                    currentId = if(audio.isSpeakerphoneOn) -2 else -1, label = if(audio.isSpeakerphoneOn)"扬声器" else "听筒／耳机")
            }
        }.onFailure { _state.value = _state.value.copy(notice = "无法读取音频设备，可继续使用系统输出。") }
    }
    fun begin() {
        check(!_state.value.active)
        check(audio.mode == AudioManager.MODE_NORMAL) { "系统正在使用通话音频，请稍后重试" }
        previousMode = audio.mode; previousSpeaker = audio.isSpeakerphoneOn
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener({ change -> if(change < 0 && _state.value.active) interrupted() }, handler).build()
        check(audio.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { "暂时无法获取通话音频，请关闭其他占用音频的应用后重试" }
        focus = request; _state.value = CallRouteState(active = true)
        try {
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            audio.registerAudioDeviceCallback(devices, handler)
            if(Build.VERSION.SDK_INT >= 31) {
                modernListener = AudioManager.OnCommunicationDeviceChangedListener { refresh() }.also {
                    audio.addOnCommunicationDeviceChangedListener({ task -> handler.post(task) }, it)
                }
                val available = audio.availableCommunicationDevices
                val preferred = available.firstOrNull { it.type in listOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET) }
                    ?: available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                    ?: available.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if(preferred != null) select(preferred.id)
            } else audio.isSpeakerphoneOn = false
            refresh()
        } catch(t: Exception) { end(); throw t }
    }
    fun select(id: Int) {
        if(!_state.value.active) return
        runCatching {
            if(Build.VERSION.SDK_INT >= 31) {
                val device = audio.availableCommunicationDevices.firstOrNull { it.id == id } ?: error("音频设备已断开")
                check(audio.setCommunicationDevice(device)) { "设备未接受音频切换" }
            } else audio.isSpeakerphoneOn = id == -2
            _state.value = _state.value.copy(notice = null); refresh()
        }.onFailure { _state.value = _state.value.copy(notice = "音频切换未成功，请重试或选择其他输出。") }
    }
    fun end() {
        if(!_state.value.active && focus == null) return
        _state.value = CallRouteState()
        runCatching { audio.unregisterAudioDeviceCallback(devices) }
        if(Build.VERSION.SDK_INT >= 31) {
            modernListener?.let { runCatching { audio.removeOnCommunicationDeviceChangedListener(it) } }; modernListener = null
            runCatching { audio.clearCommunicationDevice() }
        } else runCatching { audio.isSpeakerphoneOn = previousSpeaker }
        runCatching { audio.mode = previousMode }
        focus?.let { runCatching { audio.abandonAudioFocusRequest(it) } }; focus = null
    }
}
