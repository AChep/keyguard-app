package com.artemchep.keyguard.common.util

import kotlin.test.Test
import kotlin.test.assertEquals

class UniqueKeyBuilderTest {
    @Test
    fun `duplicate keys receive independent suffixes`() {
        val builder = UniqueKeyBuilder()

        assertEquals(
            listOf(
                "client",
                "other",
                "client#1",
                "other#1",
                "client#2",
            ),
            listOf(
                "client",
                "other",
                "client",
                "other",
                "client",
            ).map(builder::build),
        )
    }

    @Test
    fun `generated keys cannot collide with another base key`() {
        val builder = UniqueKeyBuilder()

        assertEquals(
            listOf(
                "a",
                "a#1",
                "a#1#1",
            ),
            listOf("a", "a", "a#1").map(builder::build),
        )
    }
}
