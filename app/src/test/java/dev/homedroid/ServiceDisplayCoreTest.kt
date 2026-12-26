package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceDisplayCoreTest {
    private data class FakeDaemon(val name: String, val state: String)

    @Test fun hidesInternalSshdOnlyWhenSshIsDisabled() {
        val daemons = listOf(
            FakeDaemon("sshd", "RUNNING"),
            FakeDaemon("caddy", "RUNNING"),
            FakeDaemon("jellyfin", "BACKOFF"),
        )

        assertEquals(
            listOf("caddy", "jellyfin"),
            ServiceDisplayCore.visible(daemons, sshEnabled = false) { it.name }.map { it.name },
        )
        assertEquals(
            listOf("sshd", "caddy", "jellyfin"),
            ServiceDisplayCore.visible(daemons, sshEnabled = true) { it.name }.map { it.name },
        )
        assertFalse(ServiceDisplayCore.isVisible("sshd", sshEnabled = false))
        assertTrue(ServiceDisplayCore.isVisible("sshd", sshEnabled = true))
        assertTrue(ServiceDisplayCore.isVisible("caddy", sshEnabled = false))
        assertTrue(ServiceDisplayCore.isVisible("sshd-helper", sshEnabled = false))
    }

    @Test fun summaryExcludesDisabledSshdFromTotalsRunningAndRetrying() {
        val daemons = listOf(
            FakeDaemon("sshd", "BACKOFF"),
            FakeDaemon("caddy", "RUNNING"),
            FakeDaemon("tailscaled", "STARTING"),
        )

        assertEquals(
            ServiceDisplayCore.Summary(total = 2, running = 1, retrying = 0),
            ServiceDisplayCore.summarize(daemons, sshEnabled = false, { it.name }, { it.state }),
        )
        assertEquals(
            ServiceDisplayCore.Summary(total = 3, running = 1, retrying = 1),
            ServiceDisplayCore.summarize(daemons, sshEnabled = true, { it.name }, { it.state }),
        )
    }

    @Test fun onlyInternalSshdWhenDisabledSummarizesAsZeroServices() {
        val onlyLoopbackSshd = listOf(FakeDaemon("sshd", "RUNNING"))

        assertEquals(
            ServiceDisplayCore.Summary(total = 0, running = 0, retrying = 0),
            ServiceDisplayCore.summarize(onlyLoopbackSshd, sshEnabled = false, { it.name }, { it.state }),
        )
        assertEquals(
            ServiceDisplayCore.Summary(total = 1, running = 1, retrying = 0),
            ServiceDisplayCore.summarize(onlyLoopbackSshd, sshEnabled = true, { it.name }, { it.state }),
        )
    }

    @Test fun emptyListSummarizesAsZero() {
        assertEquals(
            ServiceDisplayCore.Summary(total = 0, running = 0, retrying = 0),
            ServiceDisplayCore.summarize(emptyList<FakeDaemon>(), sshEnabled = true, { it.name }, { it.state }),
        )
        assertEquals(
            ServiceDisplayCore.Summary(total = 0, running = 0, retrying = 0),
            ServiceDisplayCore.summarize(emptyList<FakeDaemon>(), sshEnabled = false, { it.name }, { it.state }),
        )
    }

    @Test fun displayStateMatchesDashboardBadgeSemanticsForDisabledSshd() {
        assertEquals(ServiceDisplayCore.State.OFF, ServiceDisplayCore.displayState("sshd", "RUNNING", sshEnabled = false))
        assertEquals(ServiceDisplayCore.State.OFF, ServiceDisplayCore.displayState("sshd", "STARTING", sshEnabled = false))
        assertEquals(ServiceDisplayCore.State.OFF, ServiceDisplayCore.displayState("sshd", "BACKOFF", sshEnabled = false))
        assertEquals(ServiceDisplayCore.State.STOPPED, ServiceDisplayCore.displayState("sshd", "STOPPED", sshEnabled = false))

        assertEquals(ServiceDisplayCore.State.RUNNING, ServiceDisplayCore.displayState("sshd", "RUNNING", sshEnabled = true))
        assertEquals(ServiceDisplayCore.State.STARTING, ServiceDisplayCore.displayState("sshd", " starting ", sshEnabled = true))
        assertEquals(ServiceDisplayCore.State.RETRYING, ServiceDisplayCore.displayState("sshd", "backoff", sshEnabled = true))
        assertEquals(ServiceDisplayCore.State.STOPPED, ServiceDisplayCore.displayState("sshd", "stopped", sshEnabled = true))
        assertEquals(ServiceDisplayCore.State.STOPPED, ServiceDisplayCore.displayState("caddy", "unknown", sshEnabled = false))
        assertEquals(ServiceDisplayCore.State.RUNNING, ServiceDisplayCore.displayState("caddy", "RUNNING", sshEnabled = false))
    }

    @Test fun restartCountsHiddenForDisabledSshdOnly() {
        assertFalse(ServiceDisplayCore.showRestarts("sshd", sshEnabled = false))
        assertTrue(ServiceDisplayCore.showRestarts("sshd", sshEnabled = true))
        assertTrue(ServiceDisplayCore.showRestarts("caddy", sshEnabled = false))
    }
}
