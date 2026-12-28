package com.artemchep.keyguard

import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.startup.LaunchAtLoginStatus
import com.artemchep.keyguard.util.launchatlogin.LaunchAtLoginStatus as NativeStatus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MacosLaunchAtLoginServiceTest {
    @Test
    fun refreshOnlyReadsAndStartupRepairRegistersOnlyStale() = runTest {
        var status = NativeStatus.UNKNOWN
        val writes = mutableListOf<Boolean>()
        val service = MacosLaunchAtLoginService(
            readStatus = { status },
            writeEnabled = { writes += it; NativeStatus.ENABLED },
            showSettings = {},
            logRepository = LogRepositoryBridge(emptyList()),
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        assertEquals(null, service.state.value.status)
        NativeStatus.entries.forEach {
            status = it
            service.refresh()
            assertEquals(LaunchAtLoginStatus.valueOf(it.name), service.state.value.status)
            service.repairStale()
            val expected = if (it == NativeStatus.STALE) NativeStatus.ENABLED else it
            assertEquals(LaunchAtLoginStatus.valueOf(expected.name), service.state.value.status)
        }
        assertEquals(listOf(true), writes)
    }

    @Test
    fun turningOffAndOpeningSettingsReachTheSystem() = runTest {
        val writes = mutableListOf<Boolean>()
        var opened = 0
        val service = MacosLaunchAtLoginService(
            readStatus = { NativeStatus.ENABLED },
            writeEnabled = { writes += it; NativeStatus.DISABLED },
            showSettings = { opened++ },
            logRepository = LogRepositoryBridge(emptyList()),
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        service.setEnabled(false)
        assertEquals(listOf(false), writes)
        assertEquals(LaunchAtLoginStatus.DISABLED, service.state.value.status)
        service.openSettings()
        assertEquals(1, opened)
    }
}
