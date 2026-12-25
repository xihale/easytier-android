package com.easytier.android.ui.components

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
class AppHapticsTest {
    private class RecordingView(
        context: Context,
    ) : View(context) {
        val singleArgConstants = mutableListOf<Int>()
        var twoArgCalls = 0

        override fun performHapticFeedback(feedbackConstant: Int): Boolean {
            singleArgConstants += feedbackConstant
            return true
        }

        override fun performHapticFeedback(
            feedbackConstant: Int,
            flags: Int,
        ): Boolean {
            twoArgCalls++
            return super.performHapticFeedback(feedbackConstant, flags)
        }
    }

    private fun createSubject(): Pair<RecordingView, AppHaptics> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = RecordingView(context)
        return view to AppHaptics(view)
    }

    @Test
    @Config(sdk = [34])
    fun `api 34+ dispatches TOGGLE_ON, TOGGLE_OFF, REJECT, and GESTURE_THRESHOLD_ACTIVATE`() {
        val (view, haptics) = createSubject()

        haptics.toggle(true)
        haptics.toggle(false)
        haptics.reject()
        haptics.heavy()

        assertEquals(
            listOf(
                HapticFeedbackConstants.TOGGLE_ON,
                HapticFeedbackConstants.TOGGLE_OFF,
                HapticFeedbackConstants.REJECT,
                HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE,
            ),
            view.singleArgConstants,
        )
        assertEquals(0, view.twoArgCalls)
    }

    @Test
    @Config(sdk = [33])
    fun `api 30 to 33 uses CLOCK_TICK for toggle and keeps REJECT and GESTURE_THRESHOLD_ACTIVATE`() {
        val (view, haptics) = createSubject()

        haptics.toggle(true)
        haptics.toggle(false)
        haptics.reject()
        haptics.heavy()

        assertEquals(
            listOf(
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.REJECT,
                HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE,
            ),
            view.singleArgConstants,
        )
        assertEquals(0, view.twoArgCalls)
    }

    @Test
    @Config(sdk = [33])
    fun `api 24 to 29 falls back to CLOCK_TICK for toggle and LONG_PRESS for reject and heavy`() {
        val (view, haptics) = createSubject()
        val originalSdkInt = Build.VERSION.SDK_INT
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.Q)
        try {
            haptics.toggle(true)
            haptics.toggle(false)
            haptics.reject()
            haptics.heavy()
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", originalSdkInt)
        }

        assertEquals(
            listOf(
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.CLOCK_TICK,
                HapticFeedbackConstants.LONG_PRESS,
                HapticFeedbackConstants.LONG_PRESS,
            ),
            view.singleArgConstants,
        )
        assertEquals(0, view.twoArgCalls)
    }

    @Test
    @Config(sdk = [34])
    fun `delegates gating directly to 1-arg View performHapticFeedback without reading Settings`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Settings.System.putInt(context.contentResolver, "haptic_feedback_enabled", 0)
        Settings.System.putInt(context.contentResolver, "haptic_feedback_intensity", 0)
        val view = RecordingView(context)
        val haptics = AppHaptics(view)

        haptics.toggle(true)
        haptics.reject()
        haptics.heavy()

        assertEquals(
            listOf(
                HapticFeedbackConstants.TOGGLE_ON,
                HapticFeedbackConstants.REJECT,
                HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE,
            ),
            view.singleArgConstants,
        )
        assertEquals(0, view.twoArgCalls)
    }
}
