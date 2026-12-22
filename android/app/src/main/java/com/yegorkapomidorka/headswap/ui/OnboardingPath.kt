package com.yegorkapomidorka.headswap.ui


object OnboardingPath {
    /** Android Auto: прежние десять шагов. */
    val AA = listOf(
        StepId.AA_DEV, StepId.AA_UNKNOWN, StepId.AUTOSTART, StepId.NOTIF, StepId.BACKGROUND,
        StepId.MIC, StepId.BLUETOOTH, StepId.LOCATION, StepId.FIRST, StepId.CAR,
    )

    fun queue(showAll: Boolean, isDone: (StepId) -> Boolean, keep: StepId? = null): List<StepId> =
        AA.filter { showAll || it == keep || !isDone(it) }

    /** «Шаг n из N» для шага [id] в списке [ids]; нет в списке - первый. */
    fun progress(ids: List<StepId>, id: StepId): Pair<Int, Int> = (ids.indexOf(id) + 1).coerceAtLeast(1) to ids.size
}
