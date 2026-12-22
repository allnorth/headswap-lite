package com.yegorkapomidorka.headswap.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingPathTest {
    @Test fun startupUsesOnlyTheOriginalAaChecklist() {
        val path = OnboardingPath.queue(false, { false })
        assertEquals(10, path.size)
        assertEquals(Readiness.STEPS.map { it.id }, path)
        assertEquals(StepId.AA_DEV, path.first())
        assertEquals(StepId.CAR, path.last())
        path.forEachIndexed { index, id ->
            assertEquals(id, Readiness.info(id).id)
            assertEquals(index + 1 to 10, OnboardingPath.progress(path, id))
        }
    }

    @Test fun completedStepsAreSkippedUnlessExplicitlyRequested() {
        assertEquals(emptyList<StepId>(), OnboardingPath.queue(false, { true }))
        assertEquals(listOf(StepId.MIC), OnboardingPath.queue(false, { true }, StepId.MIC))
        assertEquals(OnboardingPath.AA, OnboardingPath.queue(true, { true }))
    }
}
