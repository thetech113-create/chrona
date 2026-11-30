package com.vaishnava.alarm

import com.vaishnava.alarm.data.Alarm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerMenuPreventionTest {
    private fun alarm(id: Int, enabled: Boolean = true) =
        Alarm(id = id, hour = 7, minute = 0, isEnabled = enabled, ringtoneUri = null)

    @Test
    fun neededOnlyWhenAnEnabledAlarmHasPreventPowerOffOn() {
        val prefs = mapOf("alarm_1" to false, "alarm_2" to true)
        assertTrue(PowerMenuPreventionService.isUsedBy(listOf(alarm(1), alarm(2)), prefs))
        assertFalse(PowerMenuPreventionService.isUsedBy(listOf(alarm(1)), prefs))
    }

    @Test
    fun notNeededByAFinishedOneTimeAlarm() {
        val prefs = mapOf("alarm_2" to true)
        assertFalse(PowerMenuPreventionService.isUsedBy(listOf(alarm(2, enabled = false)), prefs))
    }

    @Test
    fun notNeededWithoutAlarmsOrWhenOnlyADeletedAlarmUsedIt() {
        assertFalse(PowerMenuPreventionService.isUsedBy(emptyList(), mapOf("alarm_2" to true)))
        assertFalse(PowerMenuPreventionService.isUsedBy(listOf(alarm(3)), mapOf("alarm_2" to true)))
        assertFalse(PowerMenuPreventionService.isUsedBy(listOf(alarm(1)), emptyMap<String, Any>()))
    }

    @Test
    fun staysOnWhileAnAlarmRings() {
        assertFalse(PowerMenuPreventionService.mayTurnOff(ringingAlarmId = 5, alarmStartingUntilMs = 0L, nowMs = 100L))
        assertTrue(PowerMenuPreventionService.mayTurnOff(ringingAlarmId = -1, alarmStartingUntilMs = 0L, nowMs = 100L))
    }

    @Test
    fun staysOnBetweenTheAlarmBroadcastAndItsServiceRinging() {
        assertFalse(PowerMenuPreventionService.mayTurnOff(ringingAlarmId = -1, alarmStartingUntilMs = 10_000L, nowMs = 9_999L))
        assertTrue(PowerMenuPreventionService.mayTurnOff(ringingAlarmId = -1, alarmStartingUntilMs = 10_000L, nowMs = 10_000L))
    }

    @Test
    fun settingsOfAlarmsThatAreGoneAreStale() {
        val keys = setOf("alarm_1", "alarm_2", "other")
        assertEquals(listOf("alarm_1"), PowerMenuPreventionService.staleSettings(keys, setOf(2)))
        assertTrue(PowerMenuPreventionService.staleSettings(keys, setOf(1, 2)).isEmpty())
    }
}
