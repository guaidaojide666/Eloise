package com.eloise.app.core.call

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.os.PowerManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

fun shouldUseProximity(callActive: Boolean, enabled: Boolean, routeType: Int?, supported: Boolean): Boolean =
    callActive && enabled && supported && routeType == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE

data class CallProximityState(val supported: Boolean = false, val armed: Boolean = false, val notice: String? = null)

/** The OS, rather than a black overlay, controls the display and blocks accidental screen touches. */
class CallProximityScreen(context: Context, private val scope: CoroutineScope) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val supported = power.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK) &&
        context.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_PROXIMITY) != null
    private val _state = MutableStateFlow(CallProximityState(supported))
    val state = _state.asStateFlow()
    private var lock: PowerManager.WakeLock? = null
    private var renewal: Job? = null
    fun update(active: Boolean, enabled: Boolean, routeType: Int?) {
        val arm = shouldUseProximity(active, enabled, routeType, supported)
        if(!arm) { release(); return }
        if(_state.value.armed) return
        try {
            val wake = power.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "Eloise:call-proximity")
                .apply { setReferenceCounted(false); acquire(120_000) }
            lock = wake; _state.value = CallProximityState(supported, armed = true)
            renewal = scope.launch {
                while(isActive) {
                    delay(60_000)
                    try { wake.acquire(120_000) } catch(e: Exception) {
                        release(); _state.value = CallProximityState(supported, notice = "贴耳熄屏暂不可用，通话可继续。"); break
                    }
                }
            }
        } catch(e: Exception) {
            release(); _state.value = CallProximityState(supported, notice = "设备未能启用贴耳熄屏，通话可继续。")
        }
    }
    fun release() {
        renewal?.cancel(); renewal = null
        lock?.let { if(it.isHeld) runCatching { it.release() } }; lock = null
        _state.value = CallProximityState(supported)
    }
    val isHeld: Boolean get() = lock?.isHeld == true
}
