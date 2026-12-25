package com.artemchep.keyguard.integration.p2p

import com.github.dockerjava.api.model.Capability
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import kotlin.test.assertTrue

/**
 * Linux netem on the disposable coturn container's private network namespace. Only this helper
 * has NET_ADMIN. No rule touches the host, the build daemon, or any other container.
 */
internal class TurnNetworkDelay(coturn: CoturnContainer) :
    GenericContainer<TurnNetworkDelay>(DockerImageName.parse("alpine:3.23")) {
    init {
        withNetworkMode("container:${coturn.containerId}")
        withCreateContainerCmdModifier { it.hostConfig?.withCapAdd(Capability.NET_ADMIN) }
        withCommand(
            "sh",
            "-ec",
            """
            apk add --no-cache iproute2-tc
            tc qdisc add dev eth0 root netem delay 80ms 20ms loss 1% rate 512kbit
            tc qdisc show dev eth0
            exec tail -f /dev/null
            """.trimIndent(),
        )
        waitingFor(Wait.forLogMessage(".*qdisc netem.*\\n", 1))
    }

    fun assertTraffic() {
        val counters = execInContainer("tc", "-s", "qdisc", "show", "dev", "eth0").stdout
        println(counters)
        assertTrue("qdisc netem" in counters && Regex("Sent [1-9][0-9]* bytes").containsMatchIn(counters))
    }
}
