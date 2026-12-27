package com.artemchep.keyguard.buildplugins.cargo

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class RemapPathPrefixEnvironmentTest {
    @Test
    fun `keeps a path with whitespace whole`() {
        val repository = File("/work/my keyguard").absoluteFile
        val cargoHome = File("/home/builder/Build Tools/cargo").absoluteFile
        assertEquals(
            listOf(
                "--remap-path-prefix=${repository.path}=/keyguard",
                "--remap-path-prefix=${cargoHome.path}=/cargo",
            ),
            remapPathPrefixEnvironment(listOf(repository to "/keyguard", cargoHome to "/cargo"))
                .getValue("CARGO_ENCODED_RUSTFLAGS")
                .split('\u001f'),
        )
    }
}
