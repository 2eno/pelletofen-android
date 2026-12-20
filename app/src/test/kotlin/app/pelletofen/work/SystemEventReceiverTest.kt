package app.pelletofen.work

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SystemEventReceiverTest {
    private val runs = mutableListOf<String>()
    private var ensured = 0

    private fun send(action: String?) = SystemEventReceiver.handle(action, { runs += it }, { ensured++ })

    @Test
    fun `spoofed or unknown actions do nothing`() {
        send("com.evil.SPOOF")
        send(null)
        assertEquals(0, runs.size)
        assertEquals(0, ensured)
    }

    @Test
    fun `boot and time set still schedule`() {
        send(Intent.ACTION_BOOT_COMPLETED)
        send(Intent.ACTION_TIME_CHANGED)
        assertEquals(listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED), runs)
        assertEquals(2, ensured)
    }

    @Test
    fun `time change right after boot is not dropped`() {
        send(Intent.ACTION_BOOT_COMPLETED)
        send(Intent.ACTION_TIME_CHANGED)
        send(Intent.ACTION_TIMEZONE_CHANGED)
        assertEquals(3, runs.size)
        assertEquals(3, ensured)
    }

    @Test
    fun `receiver is exported but requires a signature permission for senders`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getReceiverInfo(ComponentName(context, SystemEventReceiver::class.java), 0)
        assertEquals(true, info.exported)
        assertEquals("${context.packageName}.permission.SYSTEM_EVENTS", info.permission)
        val perm = context.packageManager.getPermissionInfo(info.permission, 0)
        assertNotNull(perm)
        assertEquals(android.content.pm.PermissionInfo.PROTECTION_SIGNATURE, perm.protectionLevel)
    }
}
