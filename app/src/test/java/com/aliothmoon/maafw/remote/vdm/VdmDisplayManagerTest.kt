package com.aliothmoon.maafw.remote.vdm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VdmDisplayManagerTest {

    @Test
    fun `association command omits profile before Android 15`() {
        assertEquals(
            "cmd companiondevice associate 0 com.android.shell 02:4D:41:12:34:56",
            VdmDisplayManager.buildAssociateCommand("02:4D:41:12:34:56", 34),
        )
    }

    @Test
    fun `association command carries app streaming profile on Android 15`() {
        assertEquals(
            "cmd companiondevice associate 0 com.android.shell 02:4D:41:12:34:56 " +
                "android.app.role.COMPANION_DEVICE_APP_STREAMING false",
            VdmDisplayManager.buildAssociateCommand("02:4D:41:12:34:56", 35),
        )
    }

    @Test
    fun `profile migration only applies from Android 15`() {
        assertFalse(VdmDisplayManager.requiresProfileMigration(null, 34))
        assertFalse(
            VdmDisplayManager.requiresProfileMigration(
                "android.app.role.COMPANION_DEVICE_APP_STREAMING",
                35,
            )
        )
        assertTrue(VdmDisplayManager.requiresProfileMigration("legacy", 35))
    }

    @Test
    fun `association address is stable and locally administered`() {
        val first = VdmDisplayManager.associationAddress("com.aliothmoon.maafw.maaend", 0)
        val second = VdmDisplayManager.associationAddress("com.aliothmoon.maafw.maaend", 0)
        assertEquals(first, second)
        assertTrue(first.startsWith("02:4D:41:"))
    }

    @Test
    fun `display flags are named for logs`() {
        val flags = (1 shl 7) or (1 shl 8) or (1 shl 9) or (1 shl 10) or (1 shl 11) or (1 shl 12)
        assertEquals(
            "[TRUSTED, OWN_DISPLAY_GROUP, ALWAYS_UNLOCKED, TOUCH_FEEDBACK_DISABLED, OWN_FOCUS, STEAL_TOP_FOCUS_DISABLED]",
            VdmDisplayManager.describeDisplayFlags(flags),
        )
        assertEquals("[TOUCH_FEEDBACK_DISABLED]", VdmDisplayManager.describeDisplayFlags(1 shl 10))
        assertEquals("[]", VdmDisplayManager.describeDisplayFlags(0))
    }
}
