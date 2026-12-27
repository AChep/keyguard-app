package com.artemchep.keyguard.util.planeta

import com.artemchep.keyguard.util.planeta.internal.PlanetaRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlanetaSpecTest {
    @Test
    fun optionsDefaultToDarkTheme() {
        assertEquals(PlanetaTheme.Dark, PlanetaOptions().theme)
    }

    @Test
    fun optionsCanSelectLightTheme() {
        val options = PlanetaOptions(theme = PlanetaTheme.Light)

        assertEquals(PlanetaTheme.Light, options.theme)
    }

    @Test
    fun sameFingerprintProducesSameSpec() {
        val first = PlanetaSpec.fromFingerprint("vault:item:01:5fe934")
        val second = PlanetaSpec.fromFingerprint("vault:item:01:5fe934")

        assertEquals(first, second)

        // People recognise a key by its planet, so a release must not redraw it. The later a
        // value is generated, the more of the draw order it covers; the ring comes last.
        assertEquals(0x79BA40EFF51704ADL, first.seed)
        assertEquals(PlanetaSurface.Volcanic, first.surface)
        assertEquals(31_813, first.spinDurationMillis)
        assertEquals(5, first.bands.size)
        assertEquals(36, first.features.size)
        assertEquals(10, first.clouds.size)
        assertEquals(1, first.orbitals.size)
        assertNotNull(first.ring)
    }

    @Test
    fun differentFingerprintsChangeGeneratedPlanet() {
        val first = PlanetaSpec.fromFingerprint("vault:item:01:5fe934")
        val second = PlanetaSpec.fromFingerprint("vault:item:02:5fe934")

        assertNotEquals(first.seed, second.seed)
        assertNotEquals(first, second)
    }

    @Test
    fun randomValuesFillTheirRangesAndStayInside() {
        val random = PlanetaRandom(seed = 1234567L)
        // The published SplitMix64 sequence of this seed.
        assertEquals(
            listOf(
                6457827717110365317uL,
                3203168211198807973uL,
                9817491932198370423uL,
                4593380528125082431uL,
                16408922859458223821uL,
            ),
            List(5) { random.nextLong().toULong() },
        )

        val ints = mutableSetOf<Int>()
        val floats = mutableListOf<Float>()
        repeat(1000) {
            val fraction = random.nextFloat()
            assertTrue(fraction >= 0f && fraction < 1f, "$fraction")
            ints += random.nextInt(-2, 3)
            floats += random.nextFloat(-24f, 24f)
        }
        assertEquals(setOf(-2, -1, 0, 1, 2), ints)
        assertTrue(floats.min() in -24f..-23f, "${floats.min()}")
        assertTrue(floats.max() in 23f..24f, "${floats.max()}")
    }
}
