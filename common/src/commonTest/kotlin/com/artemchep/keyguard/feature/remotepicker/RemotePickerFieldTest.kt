package com.artemchep.keyguard.feature.remotepicker

import com.artemchep.keyguard.common.model.S3Location
import com.artemchep.keyguard.common.model.WebDavLocation
import com.artemchep.keyguard.common.usecase.CheckS3Connection
import com.artemchep.keyguard.common.usecase.CheckWebDavConnection
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.loading.LoadingTask
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.s3.S3PickerResult
import com.artemchep.keyguard.feature.s3.S3SettingsRoute
import com.artemchep.keyguard.feature.s3.s3SettingsStateProducer
import com.artemchep.keyguard.feature.webdav.WebDavPickerResult
import com.artemchep.keyguard.feature.webdav.WebDavSettingsRoute
import com.artemchep.keyguard.feature.webdav.webDavSettingsStateProducer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RemotePickerFieldTest {
    private fun <T> transmitter() = object : RouteResultTransmitter<T> {
        override fun invoke(unit: T) = error("Unexpected settings submission")
    }

    private fun AddStateTestScope.settingsScope() = object : RememberStateFlowScope by this {
        override fun screenExecutor() = LoadingTask(this, screenScope)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> AddStateTestScope.pick(result: T) {
        val intent = intents.single() as NavigationIntent.NavigateToRoute
        (intent.route as RouteResultReceiver<T>).resultTransmitter(result)
    }

    @Test
    fun s3OnlyChangesRevisionOnSelection() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val args = S3SettingsRoute.Args(bucket = "sample-bucket", accessKeyId = "example", secretAccessKey = "demo")
        val state = scope.settingsScope().s3SettingsStateProducer(
            S3SettingsRoute(args),
            transmitter(),
            object : CheckS3Connection {
                override fun invoke(p1: S3Location) = error("Unexpected connection")
            },
        ).first()
        state.path.value = "typed/"
        assertEquals(0, state.pathRevision.value)
        state.onBrowse()
        scope.pick(S3PickerResult("selected/"))
        assertEquals("selected/", state.path.value)
        assertEquals(1, state.pathRevision.value)
    }

    @Test
    fun webDavOnlyChangesRevisionOnSelection() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val state = scope.settingsScope().webDavSettingsStateProducer(
            WebDavSettingsRoute(),
            transmitter(),
            object : CheckWebDavConnection {
                override fun invoke(p1: WebDavLocation) = error("Unexpected connection")
            },
        ).first()
        state.onUrlChange("https://example.org/")
        assertEquals(0, state.urlRevision.value)
        state.onBrowse()
        scope.pick(WebDavPickerResult("https://example.org/selected/"))
        assertEquals("https://example.org/selected/", state.url.value)
        assertEquals(1, state.urlRevision.value)
    }
}
