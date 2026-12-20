package com.yegorkapomidorka.headswap.aa

import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class VideoRangePrefsTest {
    private class MemoryPrefs : ContextWrapper(null) {
        val values = mutableMapOf<String, Any>()
        private val editor = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putString" -> { values[args!![0] as String] = args[1]; proxy }
                "apply" -> null
                else -> error("Unexpected editor ${method.name}")
            }
        } as SharedPreferences.Editor
        private val prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString" -> values[args!![0] as String] ?: args[1]
                "edit" -> editor
                else -> error("Unexpected preferences ${method.name}")
            }
        } as SharedPreferences
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            assertEquals("headswap_dex", name)
            return prefs
        }
    }

    @Test fun legacyValuesStillOverrideThePreset() {
        val ctx = MemoryPrefs()
        ctx.values["video_range_mode"] = "FULL"
        assertFalse(VideoRangePrefs(ctx).effectiveLimitedRange(CarPreset.HONDA_CRV_2026))
        VideoRangePrefs(ctx).videoRangeMode = VideoRangeMode.LIMITED
        assertTrue(VideoRangePrefs(ctx).effectiveLimitedRange(null))
        assertEquals("LIMITED", ctx.values["video_range_mode"])
    }

    @Test fun invalidPreferenceUsesOnlyTheMatchingCarProfile() {
        val ctx = MemoryPrefs()
        ctx.values["video_range_mode"] = "unknown"
        val prefs = VideoRangePrefs(ctx)
        assertTrue(prefs.effectiveLimitedRange(CarPreset.HONDA_CRV_2026))
        assertTrue(prefs.effectiveLimitedRange(CarPreset.HONDA_CRV_2026_HYBRID))
        assertFalse(prefs.effectiveLimitedRange(CarPreset.HONDA_CRV_6))
        assertFalse(prefs.effectiveLimitedRange(null))
    }
}
