package com.odeeby.app.service

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AdapterServiceIntentTest {
    @Test
    fun `disconnect intent carries the disconnect action`() {
        val context = RuntimeEnvironment.getApplication()
        val intent = AdapterService.disconnectIntent(context)
        assertEquals("com.odeeby.app.DISCONNECT", intent.action)
        assertEquals(AdapterService::class.java.name, intent.component?.className)
    }
}
