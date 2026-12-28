package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AddPrivilegedAppRequest
import com.artemchep.keyguard.common.model.DPrivilegedApp
import com.artemchep.keyguard.common.service.gpmprivapps.UserPrivilegedAppRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class AddPrivilegedAppImplTest {
    private val repository = FakeUserPrivilegedAppRepository()

    private val addPrivilegedApp = AddPrivilegedAppImpl(repository)

    @Test
    fun `saves every certificate of an app`() = runTest {
        addPrivilegedApp(request("com.example.browser", "AA", "BB")).bind()

        assertEquals(
            listOf(
                "com.example.browser" to "AA",
                "com.example.browser" to "BB",
            ),
            repository.saved,
        )
    }

    @Test
    fun `saves only the certificates that are not on the list`() = runTest {
        addPrivilegedApp(request("com.example.browser", "AA")).bind()
        addPrivilegedApp(request("com.example.browser", "AA")).bind()
        addPrivilegedApp(request("com.example.browser", "AA", "BB")).bind()

        assertEquals(
            listOf(
                "com.example.browser" to "AA",
                "com.example.browser" to "BB",
            ),
            repository.saved,
        )
    }

    @Test
    fun `saves a certificate that another app has`() = runTest {
        addPrivilegedApp(request("com.example.browser", "AA")).bind()
        addPrivilegedApp(request("com.example.browser.beta", "AA")).bind()

        assertEquals(
            listOf(
                "com.example.browser" to "AA",
                "com.example.browser.beta" to "AA",
            ),
            repository.saved,
        )
    }

    private fun request(
        packageName: String,
        vararg certFingerprints: String,
    ) = AddPrivilegedAppRequest(
        packageName = packageName,
        certFingerprintsSha256 = certFingerprints.toList(),
    )
}

private class FakeUserPrivilegedAppRepository : UserPrivilegedAppRepository {
    private val apps = MutableStateFlow(emptyList<DPrivilegedApp>())

    val saved: List<Pair<String, String>>
        get() = apps.value.map { app -> app.packageName to app.certFingerprintSha256 }

    override fun get(): Flow<List<DPrivilegedApp>> = apps

    override fun put(model: DPrivilegedApp): IO<Unit> = ioEffect {
        apps.update { it + model }
    }

    override fun removeAll(): IO<Unit> = error("Not used in this test.")

    override fun removeByIds(ids: Set<String>): IO<Unit> = error("Not used in this test.")
}
