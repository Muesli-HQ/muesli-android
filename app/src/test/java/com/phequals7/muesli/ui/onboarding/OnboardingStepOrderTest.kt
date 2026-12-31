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
    fun voiceNotesAndCopySkipKeyboardAndSummary() {
        val expected = listOf(
            OnboardingStep.PROFILE,
            OnboardingStep.MICROPHONE,
            OnboardingStep.MODEL,
            OnboardingStep.TEST,
        )
        assertEquals(expected, OnboardingStep.forUseCase(OnboardingUseCase.VOICE_NOTES))
        assertEquals(expected, OnboardingStep.forUseCase(OnboardingUseCase.COPY))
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
