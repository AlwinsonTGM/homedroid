package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlpineClockCoreTest {
    private val now = 1_797_276_438_000L

    @Test
    fun parsesTheLastIntegerLine() {
        assertEquals(1_797_276_438L, AlpineClockCore.parseEpoch("1797276438\n"))
        assertEquals(1_797_276_438L, AlpineClockCore.parseEpoch("warning: something\n  1797276438  \n\n"))
    }

    @Test
    fun rejectsOutputThatIsNotAnEpoch() {
        assertNull(AlpineClockCore.parseEpoch(""))
        assertNull(AlpineClockCore.parseEpoch("Sun Jan  0 00:00:00  1900\n"))
        assertNull(AlpineClockCore.parseEpoch("-62135596800\n"))
        assertNull(AlpineClockCore.parseEpoch("1797276438\nsh: date: not found\n"))
        assertNull(AlpineClockCore.parseEpoch("99999999999999999999\n"))
    }

    @Test
    fun acceptsAClockThatAgreesWithTheHost() {
        assertTrue(AlpineClockCore.isSane(now / 1000, now))
        assertTrue(AlpineClockCore.isSane(now / 1000 + 3600, now))
        assertTrue(AlpineClockCore.isSane(now / 1000 - AlpineClockCore.MAX_SKEW_SECONDS, now))
    }

    @Test
    fun rejectsTheBrokenClocks32BitPhonesReported() {
        // Implausible epoch reported by `busybox date +%s` on the Galaxy A13.
        assertFalse(AlpineClockCore.isSane(9_248_423_356_800L, now))
        assertFalse(AlpineClockCore.isSane(0L, now))
        assertFalse(AlpineClockCore.isSane(null, now))
        assertFalse(AlpineClockCore.isSane(now / 1000 + AlpineClockCore.MAX_SKEW_SECONDS + 1, now))
    }

    @Test
    fun probeNeedsACleanExitAndASaneClock() {
        val good = "${now / 1000}\n"
        assertTrue(AlpineClockCore.probePassed(0, good, now))
        assertFalse(AlpineClockCore.probePassed(1, good, now))
        assertFalse(AlpineClockCore.probePassed(0, "9248423356800\n", now))
        assertFalse(AlpineClockCore.probePassed(0, "", now))
    }

    private val accelerated = emptyMap<String, String>()
    private val plain = mapOf("PROOT_NO_SECCOMP" to "1")
    private val syscallOnly = plain + ("PROOT_NO_VDSO" to "1")
    private val modes = listOf(accelerated, plain, syscallOnly)

    @Test
    fun armRetriesOnlyUntilTheGuestClockWorks() {
        for ((index, working) in modes.withIndex()) {
            val tried = mutableListOf<Map<String, String>>()
            val selected = AlpineClockCore.selectFlags(armv7 = true) { flags ->
                tried.add(flags)
                val epoch = if (flags == working) now / 1000 else 9_248_423_356_800L
                AlpineClockCore.probePassed(0, "$epoch\n", now)
            }
            assertEquals(modes.take(index + 1), tried)
            assertEquals(working, selected)
        }
    }

    @Test
    fun failedRetriesKeepPlainPtraceAndOtherAbisNeverRetry() {
        for (armv7 in listOf(true, false)) {
            val tried = mutableListOf<Map<String, String>>()
            val selected = AlpineClockCore.selectFlags(armv7) { flags ->
                tried.add(flags)
                false
            }
            assertEquals(plain, selected)
            assertEquals(if (armv7) modes else listOf(accelerated), tried)
        }
    }

    @Test
    fun timeoutStatusSkipsVdsoRetryOnArmv7AndStopsImmediatelyOnOtherAbis() {
        val nonArmTried = mutableListOf<Map<String, String>>()
        assertEquals(
            plain,
            AlpineClockCore.selectFlagsWithStatus(armv7 = false) { flags ->
                nonArmTried.add(flags)
                AlpineClockCore.ProbeStatus.TIMEOUT
            },
        )
        assertEquals(listOf(accelerated), nonArmTried)

        val bothTimeoutTried = mutableListOf<Map<String, String>>()
        assertEquals(
            plain,
            AlpineClockCore.selectFlagsWithStatus(armv7 = true) { flags ->
                bothTimeoutTried.add(flags)
                AlpineClockCore.ProbeStatus.TIMEOUT
            },
        )
        assertEquals(listOf(accelerated, plain), bothTimeoutTried)

        val failThenTimeoutTried = mutableListOf<Map<String, String>>()
        assertEquals(
            plain,
            AlpineClockCore.selectFlagsWithStatus(armv7 = true) { flags ->
                failThenTimeoutTried.add(flags)
                if (flags == accelerated) AlpineClockCore.ProbeStatus.FAIL else AlpineClockCore.ProbeStatus.TIMEOUT
            },
        )
        assertEquals(listOf(accelerated, plain), failThenTimeoutTried)

        val timeoutThenPassTried = mutableListOf<Map<String, String>>()
        assertEquals(
            plain,
            AlpineClockCore.selectFlagsWithStatus(armv7 = true) { flags ->
                timeoutThenPassTried.add(flags)
                if (flags == accelerated) AlpineClockCore.ProbeStatus.TIMEOUT else AlpineClockCore.ProbeStatus.PASS
            },
        )
        assertEquals(listOf(accelerated, plain), timeoutThenPassTried)

        val timeoutFailPassTried = mutableListOf<Map<String, String>>()
        assertEquals(
            syscallOnly,
            AlpineClockCore.selectFlagsWithStatus(armv7 = true) { flags ->
                timeoutFailPassTried.add(flags)
                when (flags) {
                    accelerated -> AlpineClockCore.ProbeStatus.TIMEOUT
                    plain -> AlpineClockCore.ProbeStatus.FAIL
                    else -> AlpineClockCore.ProbeStatus.PASS
                }
            },
        )
        assertEquals(modes, timeoutFailPassTried)
    }

    @Test
    fun probeStatusDistinguishesTimeoutPassAndFail() {
        val good = "${now / 1000}\n"
        assertEquals(
            AlpineClockCore.ProbeStatus.PASS,
            AlpineClockCore.probeStatus(AlpineClockCore.ProcessResult(0, good, timedOut = false), now),
        )
        assertEquals(
            AlpineClockCore.ProbeStatus.TIMEOUT,
            AlpineClockCore.probeStatus(AlpineClockCore.ProcessResult(null, good, timedOut = true), now),
        )
        assertEquals(
            AlpineClockCore.ProbeStatus.TIMEOUT,
            AlpineClockCore.probeStatus(AlpineClockCore.ProcessResult(0, good, timedOut = true), now),
        )
        assertEquals(
            AlpineClockCore.ProbeStatus.FAIL,
            AlpineClockCore.probeStatus(AlpineClockCore.ProcessResult(null, good, timedOut = false), now),
        )
        assertEquals(
            AlpineClockCore.ProbeStatus.FAIL,
            AlpineClockCore.probeStatus(AlpineClockCore.ProcessResult(1, good, timedOut = false), now),
        )
        assertEquals(
            AlpineClockCore.ProbeStatus.FAIL,
            AlpineClockCore.probeStatus(AlpineClockCore.ProcessResult(0, "9248423356800\n", timedOut = false), now),
        )
    }

    @Test
    fun runWithTimeoutCapturesFastSuccessOutputAndExitCode() {
        val procTrue = ProcessBuilder("/bin/true").redirectErrorStream(true).start()
        val resTrue = AlpineClockCore.runWithTimeout(procTrue, timeoutMs = 5_000L)
        assertFalse(resTrue.timedOut)
        assertEquals(0, resTrue.exitCode)
        assertEquals("", resTrue.output)
        assertFalse(procTrue.isAlive)

        val procEcho = ProcessBuilder("/bin/sh", "-c", "echo ${now / 1000}")
            .redirectErrorStream(true)
            .start()
        val resEcho = AlpineClockCore.runWithTimeout(procEcho, timeoutMs = 5_000L)
        assertFalse(resEcho.timedOut)
        assertEquals(0, resEcho.exitCode)
        assertEquals("${now / 1000}\n", resEcho.output)
        assertEquals(AlpineClockCore.ProbeStatus.PASS, AlpineClockCore.probeStatus(resEcho, now))

        val procErr = ProcessBuilder("/bin/sh", "-c", "echo boom >&2; exit 7")
            .redirectErrorStream(true)
            .start()
        val resErr = AlpineClockCore.runWithTimeout(procErr, timeoutMs = 5_000L)
        assertFalse(resErr.timedOut)
        assertEquals(7, resErr.exitCode)
        assertEquals("boom\n", resErr.output)
        assertEquals(AlpineClockCore.ProbeStatus.FAIL, AlpineClockCore.probeStatus(resErr, now))
    }

    @Test
    fun runWithTimeoutKillsAndReapsHangingSubprocess() {
        val proc = ProcessBuilder("/bin/sh", "-c", "sleep 30")
            .redirectErrorStream(true)
            .start()
        val startMs = System.nanoTime() / 1_000_000
        val res = AlpineClockCore.runWithTimeout(proc, timeoutMs = 250L, killWaitMs = 1_000L)
        val elapsedMs = System.nanoTime() / 1_000_000 - startMs
        assertTrue(res.timedOut)
        assertNull(res.exitCode)
        assertFalse("expected hanging process to be terminated", proc.isAlive)
        assertTrue("expected timeout well under 5s, took ${elapsedMs}ms", elapsedMs < 5_000L)
        assertEquals(AlpineClockCore.ProbeStatus.TIMEOUT, AlpineClockCore.probeStatus(res, now))
    }

    @Test
    fun runWithTimeoutRetainsPartialOutputBeforeHang() {
        val proc = ProcessBuilder("/bin/sh", "-c", "echo before-hang; exec sleep 30")
            .redirectErrorStream(true)
            .start()
        val res = AlpineClockCore.runWithTimeout(proc, timeoutMs = 250L, killWaitMs = 1_000L)
        assertTrue(res.timedOut)
        assertNull(res.exitCode)
        assertFalse(proc.isAlive)
        assertTrue("expected partial output before hang, got: ${res.output}", res.output.contains("before-hang"))
    }

    @Test
    fun runWithTimeoutReturnsPromptlyWhenGrandchildKeepsStdoutOpen() {
        val proc = ProcessBuilder("/bin/sh", "-c", "(sleep 3) & echo ${now / 1000}")
            .redirectErrorStream(true)
            .start()
        val startMs = System.nanoTime() / 1_000_000
        val res = AlpineClockCore.runWithTimeout(proc, timeoutMs = 2_000L, killWaitMs = 300L)
        val elapsedMs = System.nanoTime() / 1_000_000 - startMs
        assertFalse(res.timedOut)
        assertEquals(0, res.exitCode)
        assertTrue("expected elapsed < 2500ms, got ${elapsedMs}ms", elapsedMs < 2_500L)
        assertEquals("${now / 1000}\n", res.output)
    }

    @Test
    fun runWithTimeoutCapsRetainedOutputWhileDraining() {
        val proc = ProcessBuilder("/bin/sh", "-c", "head -c 512 /dev/zero | tr '\\0' 'a'")
            .redirectErrorStream(true)
            .start()
        val res = AlpineClockCore.runWithTimeout(proc, timeoutMs = 5_000L, maxOutputBytes = 64)
        assertFalse(res.timedOut)
        assertEquals(0, res.exitCode)
        assertEquals(64, res.output.length)
        assertTrue(res.output.all { it == 'a' })
    }

    @Test
    fun runWithTimeoutValidatesArguments() {
        val proc = ProcessBuilder("/bin/true").redirectErrorStream(true).start()
        try {
            try {
                AlpineClockCore.runWithTimeout(proc, timeoutMs = 0L)
                throw AssertionError("expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
            }
            try {
                AlpineClockCore.runWithTimeout(proc, timeoutMs = 1_000L, killWaitMs = -1L)
                throw AssertionError("expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
            }
            try {
                AlpineClockCore.runWithTimeout(proc, timeoutMs = 1_000L, maxOutputBytes = -1)
                throw AssertionError("expected IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
            }
        } finally {
            proc.destroyForcibly()
            proc.waitFor()
        }
    }
}
