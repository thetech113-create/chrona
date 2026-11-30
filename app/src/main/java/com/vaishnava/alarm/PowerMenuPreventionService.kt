package com.vaishnava.alarm

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.vaishnava.alarm.data.Alarm

/**
 * Aggressive power menu prevention: Auto-dismiss SystemUI overlays during active alarms.
 *
 * Strategy: Whenever alarm is ringing AND SystemUI appears, immediately send BACK.
 * No cooldown—GLOBAL_ACTION_BACK is idempotent and safe to call repeatedly.
 */
class PowerMenuPreventionService : AccessibilityService() {

    companion object {
        private const val TAG = "PowerMenuPrevention"
        private const val POWER_OFF_PREFS_NAME = "prevent_power_off_prefs"

        @Volatile
        private var running: PowerMenuPreventionService? = null

        // startForegroundService() has to become a running alarm within this time.
        private const val ALARM_START_WINDOW_MS = 10_000L
        // Time to finish setting up an alarm (missions, face) after the service was switched on for it.
        private const val SETUP_WINDOW_MS = 10 * 60_000L

        // In memory on purpose: an id left on disk by a killed process would look like a ringing alarm.
        @Volatile
        private var ringingAlarmId = -1

        @Volatile
        private var alarmStartingUntilMs = 0L

        @Volatile
        private var setupUntilMs = 0L

        // The check was wanted while the service was on but not connected yet (cold start).
        @Volatile
        private var checkWhenConnected = false

        /** An alarm was asked to start; its service is not ringing it yet. */
        fun onAlarmStarting() {
            alarmStartingUntilMs = SystemClock.elapsedRealtime() + ALARM_START_WINDOW_MS
        }

        fun onAlarmRinging(alarmId: Int) {
            ringingAlarmId = alarmId
            alarmStartingUntilMs = 0L
        }

        fun onAlarmStopped() {
            ringingAlarmId = -1
            alarmStartingUntilMs = 0L
        }

        /** The user is setting up an alarm that needs the service and is not stored yet. */
        fun holdForSetup(context: android.content.Context) {
            setupUntilMs = SystemClock.elapsedRealtime() + SETUP_WINDOW_MS
            val appContext = context.applicationContext
            // Nothing saved by then: check again.
            Handler(Looper.getMainLooper()).postDelayed({ turnOffIfUnused(appContext) }, SETUP_WINDOW_MS + 1_000L)
        }

        /** The alarm was saved, or its setup was given up. */
        fun endSetup(context: android.content.Context) {
            setupUntilMs = 0L
            turnOffIfUnused(context)
        }

        /** Whether any enabled alarm has Prevent Power Off switched on. A finished one-time alarm is disabled. */
        fun isUsedBy(alarms: List<Alarm>, powerOffPrefs: Map<String, *>): Boolean =
            alarms.any { it.isEnabled && powerOffPrefs["alarm_${it.id}"] == true }

        fun isNeeded(context: android.content.Context, alarms: List<Alarm>): Boolean =
            isUsedBy(alarms, context.getSharedPreferences(POWER_OFF_PREFS_NAME, MODE_PRIVATE).all)

        fun mayTurnOff(ringingAlarmId: Int, alarmStartingUntilMs: Long, nowMs: Long): Boolean =
            ringingAlarmId == -1 && nowMs >= alarmStartingUntilMs

        /**
         * Switches the service off with Android's own disableSelf(). Only the user can switch it
         * back on, from system settings. Does nothing (false) while an alarm is starting or ringing.
         */
        fun turnOff(): Boolean {
            val service = running ?: return false
            if (!mayTurnOff(ringingAlarmId, alarmStartingUntilMs, SystemClock.elapsedRealtime())) return false
            service.disableSelf()
            return true
        }

        /** Keeps the service off when no enabled alarm uses it: UPI apps block payments while it is on. */
        fun turnOffIfUnused(context: android.content.Context, alarms: List<Alarm>? = null) {
            if (running == null) {
                checkWhenConnected = isAccessibilityEnabled(context)
                return
            }
            if (SystemClock.elapsedRealtime() < setupUntilMs) return
            // Unreadable (before the first unlock) counts as needed.
            val needed = runCatching {
                isNeeded(context, alarms ?: AlarmStorage(context.applicationContext).getAlarms())
            }.getOrDefault(true)
            if (!needed) turnOff()
        }

        /** Settings of alarms that are not stored any more. Ids are used again, so they must not stay. */
        fun staleSettings(keys: Set<String>, alarmIds: Set<Int>): List<String> =
            keys.filter { it.removePrefix("alarm_").toIntOrNull()?.let { id -> id !in alarmIds } ?: false }

        /** The stored alarm list changed. */
        fun onAlarmsSaved(context: android.content.Context, alarms: List<Alarm>) {
            runCatching {
                val prefs = context.getSharedPreferences(POWER_OFF_PREFS_NAME, MODE_PRIVATE)
                val stale = staleSettings(prefs.all.keys, alarms.mapTo(mutableSetOf()) { it.id })
                if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach { remove(it) } }.apply()
            }
            turnOffIfUnused(context, alarms)
        }

        /** A new alarm must not take over the setting of an older alarm with the same id. */
        fun forgetAlarm(context: android.content.Context, alarmId: Int) {
            runCatching {
                context.getSharedPreferences(POWER_OFF_PREFS_NAME, MODE_PRIVATE).edit().remove("alarm_$alarmId").apply()
            }
        }

        /**
         * Whether the user has switched this service on in Accessibility settings.
         * Nothing here can enable it - only the user can, from system settings.
         */
        fun isAccessibilityEnabled(context: android.content.Context): Boolean {
            return try {
                val component = android.content.ComponentName(
                    context.packageName,
                    PowerMenuPreventionService::class.java.name
                )
                val expectedLong = component.flattenToString()
                val expectedShort = component.flattenToShortString()

                val enabled = android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false

                enabled.split(':').any { entry ->
                    val trimmed = entry.trim()
                    trimmed.equals(expectedLong, ignoreCase = true) ||
                        trimmed.equals(expectedShort, ignoreCase = true)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Accessibility check failed: ${e.message}")
                false
            }
        }
    }

    override fun onServiceConnected() {
        running = this
        if (checkWhenConnected) {
            checkWhenConnected = false
            turnOffIfUnused(this)
        }
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event == null) return

            // Only while an alarm is ringing
            val alarmId = ringingAlarmId
            if (alarmId == -1) return

            // Check if this alarm has power-off prevention enabled
            val preventEnabled = try {
                isPreventPowerOffEnabled(alarmId)
            } catch (e: Exception) {
                Log.w(TAG, "Prevent check exception: ${e.message}")
                false
            }
            if (!preventEnabled) return

            val pkg = event.packageName?.toString() ?: ""

            // If SystemUI appears while alarm is active AND prevention enabled, dismiss it
            if (pkg.contains("systemui")) {
                try {
                    val result = performGlobalAction(GLOBAL_ACTION_BACK)
                    if (result) {
                        Log.d(TAG, "SystemUI dismissed (prevent enabled for alarm $alarmId)")
                    } else {
                        Log.w(TAG, "BACK action not queued")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "BACK failed: ${e.message}")
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Event handler crash: ${t.message}", t)
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Service interrupted (accessibility disabled?)")
    }

    private fun isPreventPowerOffEnabled(alarmId: Int): Boolean {
        if (alarmId == -1) return false

        return try {
            // Query the alarm from database to check preventPowerOff flag
            // This requires accessing the app's database—use AlarmDataService if available
            val prefs = getSharedPreferences(POWER_OFF_PREFS_NAME, MODE_PRIVATE)
            prefs.getBoolean("alarm_$alarmId", false)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to check prevent setting: ${e.message}")
            false
        }
    }
}
