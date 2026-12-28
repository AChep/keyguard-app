package com.artemchep.keyguard.feature.auth.nativeaccount

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeVaultTrafficTest {
    private val plans = listOf(NativeVaultPlan.Private, NativeVaultPlan.Shared)

    private fun NativeVaultPlan.run(
        relayStorage: Boolean,
        onFrame: (NativeVaultTraffic) -> Unit,
    ) = NativeVaultTraffic(this).apply {
        restart(relayStorage)
        repeat(FRAMES) {
            advance(FRAME_SECONDS)
            onFrame(this)
        }
    }

    @Test
    fun `with relay storage everybody comes online but never two at a time`() {
        plans.forEach { plan ->
            val seen = mutableSetOf<Int>()
            var nobody = false
            plan.run(relayStorage = true) { traffic ->
                assertTrue(traffic.online.size <= 1, "${traffic.online} are online together")
                seen += traffic.online
                nobody = nobody || traffic.online.isEmpty()
            }
            assertEquals(plan.order.toSet(), seen)
            assertTrue(nobody)
        }
    }

    @Test
    fun `changes reach the relay and leave it only while their member is online`() {
        plans.forEach { plan ->
            var flights = 0
            plan.run(relayStorage = true) { traffic ->
                flights += traffic.flights.size
                traffic.flights.forEach { assertTrue(it.member in traffic.online) }
            }
            assertTrue(flights > 0)
        }
    }

    @Test
    fun `the relay hands every change to all of its recipients and then deletes it`() {
        plans.forEach { plan ->
            val delivered = mutableMapOf<NativeVaultTraffic.HeldChange, MutableSet<Int>>()
            val deleted = mutableSetOf<NativeVaultTraffic.HeldChange>()
            var previous = emptyList<NativeVaultTraffic.HeldChange>()
            plan.run(relayStorage = true) { traffic ->
                traffic.flights.filterNot { it.toRelay }.forEach {
                    delivered.getOrPut(it.change) { mutableSetOf() } += it.member
                }
                deleted += previous - traffic.held.toSet()
                previous = traffic.held.toList()
            }
            val posts = plan.posts.map { it.collection to it.recipients }.toSet()
            assertTrue(deleted.isNotEmpty())
            deleted.forEach { assertTrue(it.collection to delivered[it].orEmpty().toSet() in posts) }
        }
    }

    @Test
    fun `changes that the relay holds have a slot each`() {
        plans.forEach { plan ->
            plan.run(relayStorage = true) { traffic ->
                val slots = traffic.held.filter { it.recipients.isNotEmpty() }.map { it.slot }
                assertEquals(slots.distinct(), slots)
            }
        }
    }

    @Test
    fun `without relay storage changes wait for the member who is offline`() {
        plans.forEach { plan ->
            var waited = false
            var wasMoving = emptySet<NativeVaultTraffic.DirectChange>()
            val traffic = plan.run(relayStorage = false) { traffic ->
                val moving = traffic.direct.filter { it.moving }.toSet()
                (moving - wasMoving).forEach { change ->
                    val link = plan.links[change.link]
                    assertTrue(link.from in traffic.online && link.to in traffic.online)
                }
                wasMoving = moving
                if (traffic.waiting > 0) {
                    waited = true
                    assertEquals(plan.order.toSet() - plan.far, traffic.online)
                }
            }
            assertTrue(waited)
            assertTrue(traffic.held.isEmpty() && traffic.flights.isEmpty())
        }
    }

    @Test
    fun `the still picture shows one member online and what the relay holds`() {
        plans.forEach { plan ->
            val traffic = NativeVaultTraffic(plan)
            traffic.settle(relayStorage = true)
            assertEquals(1, traffic.online.size)
            assertEquals(2, traffic.held.count { it.held && it.shown == 1f })
            traffic.settle(relayStorage = false)
            assertEquals(plan.order.toSet(), traffic.online)
            assertTrue(traffic.held.isEmpty())
        }
    }

    private companion object {
        const val FRAME_SECONDS = 1 / 60f

        /** Several rounds of every cycle. */
        const val FRAMES = 60 * 60
    }
}
