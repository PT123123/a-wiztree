package com.mediaguardian.core.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGuardianConfigTest {

    @Test
    fun `reserved mounts are recognised at the root and below it`() {
        assertTrue(MediaGuardianConfig.isReservedPath("/proc"))
        assertTrue(MediaGuardianConfig.isReservedPath("/proc/self/mem"))
        assertTrue(MediaGuardianConfig.isReservedPath("/sys/class/power_supply"))
        assertTrue(MediaGuardianConfig.isReservedPath("/storage/self/primary"))
        assertTrue(MediaGuardianConfig.isReservedPath("/storage/emulated/0/lost+found/100"))
    }

    @Test
    fun `an ordinary path is not reserved`() {
        assertFalse(MediaGuardianConfig.isReservedPath("/storage/emulated/0/DCIM/Camera/IMG_1.jpg"))
        assertFalse(MediaGuardianConfig.isReservedPath(""))
    }

    @Test
    fun `a folder that merely starts with a reserved name keeps its files`() {
        // These were all false positives while the guard was a plain substring match.
        assertFalse(MediaGuardianConfig.isReservedPath("/storage/emulated/0/Download/process/x.mp4"))
        assertFalse(MediaGuardianConfig.isReservedPath("/storage/emulated/0/Documents/sysstats.xlsx"))
        assertFalse(MediaGuardianConfig.isReservedPath("/storage/emulated/0/DCIM/procurement/invoice.pdf"))
    }
}
