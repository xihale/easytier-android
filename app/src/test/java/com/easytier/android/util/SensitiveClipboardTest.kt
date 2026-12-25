package com.easytier.android.util

import android.content.ClipDescription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class SensitiveClipboardTest {
    @Test
    @Config(sdk = [34])
    fun `api 33+ attaches ClipDescription EXTRA_IS_SENSITIVE`() {
        val clip = SensitiveClipboard.createSensitiveClipData("toml", "network_secret = \"s3cr3t\"")
        assertEquals("network_secret = \"s3cr3t\"", clip.getItemAt(0).text.toString())
        val extras = clip.description.extras
        assertNotNull(extras)
        assertTrue(extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }

    @Test
    @Config(sdk = [32])
    fun `api 24 to 32 attaches compat EXTRA_IS_SENSITIVE key`() {
        val clip = SensitiveClipboard.createSensitiveClipData("logs", "secret log line")
        assertEquals("secret log line", clip.getItemAt(0).text.toString())
        val extras = clip.description.extras
        assertNotNull(extras)
        assertTrue(extras!!.getBoolean(SensitiveClipboard.EXTRA_IS_SENSITIVE_COMPAT))
    }
}
