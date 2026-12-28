package com.droiddeck.launcher.core

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeviceReportBootNumberTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun theBootASessionRanInIsReadBackFromItsReport() {
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 41)
        val report = File(folder.root, "device.txt")
        DeviceReport.write(context, report, "steam")
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 42)
        assertEquals(41, DeviceReport.bootNumber(report))
        assertEquals(42, DeviceReport.bootNumber(context))
    }

    @Test fun reportsWithoutABootNumberHaveNone() {
        val report = File(folder.root, "device.txt")
        assertNull(DeviceReport.bootNumber(report))
        report.writeText("Boot number             unknown\n")
        assertNull(DeviceReport.bootNumber(report))
        report.writeText("Model                   Example\n")
        assertNull(DeviceReport.bootNumber(report))
    }
}
