package com.audiorouter.ui

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.view.WindowManager.LayoutParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Small settings that are easy to lose, and that only show on a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ScreensTest {
    private val app = RuntimeEnvironment.getApplication()

    /** Without it, Android pushes the whole screen up as well, and the message box lands in the middle. */
    @Test
    fun theKeyboardDoesntPushTheScreenUp() {
        val main = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(LayoutParams.SOFT_INPUT_ADJUST_RESIZE, main.softInputMode and LayoutParams.SOFT_INPUT_MASK_ADJUST)
    }

    /** Which flag really shows a screen that's further back depends on the Android version (see [screenIntent]). */
    @Test
    fun screensComeToTheFrontOnEveryAndroid() {
        val real = Build.VERSION.SDK_INT
        try {
            for (sdk in listOf(26, 29, 30, 37)) {
                ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", sdk)
                val needed = if (sdk >= 30) Intent.FLAG_ACTIVITY_REORDER_TO_FRONT else Intent.FLAG_ACTIVITY_CLEAR_TOP
                for (intent in listOf(CallActivity.intent(app), CallActivity.intent(app, answer = true), MainActivity.chatIntent(app, "ben"))) {
                    assertNotEquals("Android $sdk: $intent", 0, intent.flags and needed)
                    assertNotEquals(0, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
                    assertNotEquals(0, intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            }
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", real)
        }
    }
}
