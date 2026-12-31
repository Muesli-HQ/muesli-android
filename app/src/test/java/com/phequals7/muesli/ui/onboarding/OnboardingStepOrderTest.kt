package com.phequals7.muesli.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Test

class OnboardingStepOrderTest {

    @Test
    fun everythingOrderHasModelBeforeKeyboard() {
        assertEquals(
            listOf(
                OnboardingStep.PROFILE,
                OnboardingStep.MICROPHONE,
                OnboardingStep.MODEL,
                OnboardingStep.KEYBOARD,
                OnboardingStep.TEST,
                OnboardingStep.SUMMARY,
            ),
            OnboardingStep.forUseCase(OnboardingUseCase.EVERYTHING),
        )
    }

    @Test
    fun keyboardOrderHasModelBeforeKeyboardWithoutSummary() {
        assertEquals(
            listOf(
                OnboardingStep.PROFILE,
                OnboardingStep.MICROPHONE,
                OnboardingStep.MODEL,
                OnboardingStep.KEYBOARD,
                OnboardingStep.TEST,
            ),
            OnboardingStep.forUseCase(OnboardingUseCase.KEYBOARD),
        )
    }

    @Test
    fun useCaseEntriesContainFourTiles() {
        assertEquals(
            listOf(
                OnboardingUseCase.VOICE_NOTES,
                OnboardingUseCase.KEYBOARD,
                OnboardingUseCase.MEETINGS,
                OnboardingUseCase.EVERYTHING,
            ),
            OnboardingUseCase.entries,
        )
    }

    @Test
    fun legacyCopyIdFallsBackToEverything() {
        assertEquals(OnboardingUseCase.EVERYTHING, OnboardingUseCase.fromId("copy"))
    }

    @Test
    fun voiceNotesSkipsKeyboardAndSummary() {
        assertEquals(
            listOf(
                OnboardingStep.PROFILE,
                OnboardingStep.MICROPHONE,
                OnboardingStep.MODEL,
                OnboardingStep.TEST,
            ),
            OnboardingStep.forUseCase(OnboardingUseCase.VOICE_NOTES),
        )
    }

    @Test
    fun meetingsSkipsKeyboardAndTestAndShowsSummary() {
        assertEquals(
            listOf(
                OnboardingStep.PROFILE,
                OnboardingStep.MICROPHONE,
                OnboardingStep.MODEL,
                OnboardingStep.SUMMARY,
            ),
            OnboardingStep.forUseCase(OnboardingUseCase.MEETINGS),
        )
    }
}
