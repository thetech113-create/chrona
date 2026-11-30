package com.vaishnava.alarm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerMenuPreventionTest {
    @Test
    fun neededOnlyWhenAStoredAlarmHasPreventPowerOffOn() {
        val prefs = mapOf("alarm_1" to false, "alarm_2" to true)
        assertTrue(PowerMenuPreventionService.isUsedBy(listOf(1, 2), prefs))
        assertFalse(PowerMenuPreventionService.isUsedBy(listOf(1), prefs))
    }

    @Test
    fun notNeededWithoutAlarmsOrWhenOnlyADeletedAlarmUsedIt() {
        assertFalse(PowerMenuPreventionService.isUsedBy(emptyList(), mapOf("alarm_2" to true)))
        assertFalse(PowerMenuPreventionService.isUsedBy(listOf(3), mapOf("alarm_2" to true)))
        assertFalse(PowerMenuPreventionService.isUsedBy(listOf(1), emptyMap<String, Any>()))
    }
}
