package com.yegorkapomidorka.headswap.aa

import com.yegorkapomidorka.headswap.R

/**
 * Настройка «Подсказки навигатора» («Звук и микрофон», h1318, ADR 0071), два режима.
 * VR = речь AA в канал 5 без NAVI=1, как ответ помощника Baidu: музыка останавливается и для навигатора, и для Алисы.
 * TTS = канал 4, MODULE_STATUS NAVI=1: ГУ приглушает музыку под навигатор, для Алисы останавливает.
 */
enum class NavChannel(val titleRes: Int, val subRes: Int) {
    VR(R.string.navch_vr, R.string.navch_vr_sub),
    TTS(R.string.navch_tts, R.string.navch_tts_sub);

    companion object {
        /** TTS: на HSAE (h1455) и CN7 (h1452) VR-поток ставит музыку на паузу или рвёт её, ADR 0066. Старый MIX в AA работал как TTS. */
        val DEFAULT = TTS

        /** По имени из prefs; неизвестное/пустое = по умолчанию. */
        fun parse(key: String?): NavChannel = values().firstOrNull { it.name == key } ?: DEFAULT
    }
}
