package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LoginCredentialsFormTest {
    @Test
    fun submitRevalidatesCurrentValuesAndSsoOnlyNeedsEmail() = runTest {
        val form = LoginCredentialsForm(AddStateTestScope(backgroundScope), BitwardenLoginRoute.Args())
        val env = ServerEnv()
        form.email.onChange("  user@example.org  ")
        assertEquals("user@example.org", form.captureEmail())
        assertNull(form.capture(env))
        form.password.onChange("previous")
        form.validate(env)
        form.password.onChange("current")
        val input = assertNotNull(form.capture(env))
        assertEquals("current", input.password)
        assertEquals("user@example.org", input.email)
        form.email.onChange("invalid")
        assertNull(form.capture(env))
        assertNull(form.captureEmail())
    }

    @Test
    fun clientSecretIsOnlySentForTheChallengedIdentityEndpointAndCredentials() = runTest {
        val args = BitwardenLoginRoute.Args(email = "user@example.org", password = "current")
        val form = LoginCredentialsForm(AddStateTestScope(backgroundScope), args)
        val eu = ServerEnv(region = ServerEnv.Region.EU)
        val us = ServerEnv(region = ServerEnv.Region.US)
        val input = assertNotNull(form.capture(eu))
        form.requireClientSecret(input, eu)
        assertNull(form.capture(eu))
        form.clientSecret.onChange("verification")
        assertEquals("verification", form.capture(eu)?.clientSecret)
        assertNull(assertNotNull(form.capture(us)).clientSecret)
        assertNull(form.validate(us).clientSecret)
        form.password.onChange("another")
        assertNull(assertNotNull(form.capture(eu)).clientSecret)
        form.requireClientSecret(assertNotNull(form.capture(us)), us)
        assertNull(form.capture(us))
    }
}
