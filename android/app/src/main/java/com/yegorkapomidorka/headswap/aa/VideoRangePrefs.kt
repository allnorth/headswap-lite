// Ported from SadykovIV/headswap_desk (GPL-3.0), author Ildar Sadykov.
package com.yegorkapomidorka.headswap.aa

import android.content.Context

/** AUTO = по пресету машины; LIMITED/FULL - ручной выбор, работает на любой машине. */
enum class VideoRangeMode { AUTO, LIMITED, FULL }

class VideoRangePrefs(context: Context) {
    // Keep the original file and key so upgrades retain the user's choice.
    private val prefs = context.getSharedPreferences("headswap_dex", Context.MODE_PRIVATE)

    /**
     * Final H.264 color range. AUTO follows the selected car preset: the CR-V 2026 head unit
     * alternates between two composition paths that treat full-range streams differently
     * (~1.7 Hz brightness pulsing), so only those presets switch to limited range.
     * A manual LIMITED/FULL choice still applies to any car.
     */
    var videoRangeMode: VideoRangeMode
        get() = VideoRangeMode.entries.firstOrNull { it.name == prefs.getString("video_range_mode", null) }
            ?: VideoRangeMode.AUTO
        set(value) { prefs.edit().putString("video_range_mode", value.name).apply() }

    fun effectiveLimitedRange(car: CarPreset?): Boolean = when (videoRangeMode) {
        VideoRangeMode.AUTO -> car?.settings?.limitedRange == true
        VideoRangeMode.LIMITED -> true
        VideoRangeMode.FULL -> false
    }
}
