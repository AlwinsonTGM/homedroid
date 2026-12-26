package dev.homedroid

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Check that the clock inside Alpine agrees with the phone's (issues #258, #203, #311). */
object AlpineClockCore {
    /** Per-probe timeout so a stuck proot (issue #311) falls back instead of hanging forever. */
    const val PROBE_TIMEOUT_MS = 10_000L

    /** Short wait to reap a forcibly destroyed probe process and drain already-buffered output. */
    const val PROBE_KILL_WAIT_MS = 1_000L

    /** Maximum stdout/stderr bytes retained from a probe process. */
    const val PROBE_MAX_OUTPUT_BYTES = 64 * 1024

    /** Outcome of running one proot compatibility probe. */
    enum class ProbeStatus { PASS, FAIL, TIMEOUT }

    /** Captured outcome of [runWithTimeout]. [exitCode] is null on timeout or interruption. */
    data class ProcessResult(val exitCode: Int?, val output: String, val timedOut: Boolean)

    /**
     * Waits for [process] up to [timeoutMs], draining its combined output (caller must set
     * `redirectErrorStream(true)`) on a daemon thread so a hung child holding stdout open
     * cannot block forever. On timeout, forcibly destroys the process and waits briefly to reap it.
     */
    fun runWithTimeout(
        process: Process,
        timeoutMs: Long = PROBE_TIMEOUT_MS,
        killWaitMs: Long = PROBE_KILL_WAIT_MS,
        maxOutputBytes: Int = PROBE_MAX_OUTPUT_BYTES,
    ): ProcessResult {
        require(timeoutMs > 0L) { "timeoutMs must be positive: $timeoutMs" }
        require(killWaitMs >= 0L) { "killWaitMs must be non-negative: $killWaitMs" }
        require(maxOutputBytes >= 0) { "maxOutputBytes must be non-negative: $maxOutputBytes" }
        try {
            process.outputStream.close()
        } catch (_: IOException) {
            // Child may have already exited.
        }
        val out = ByteArrayOutputStream()
        val reader = Thread({
            val buf = ByteArray(4096)
            try {
                val input = process.inputStream
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    synchronized(out) {
                        val remaining = maxOutputBytes - out.size()
                        if (remaining > 0) out.write(buf, 0, minOf(n, remaining))
                    }
                }
            } catch (_: IOException) {
                // The process ended or was destroyed: keep the output read so far (#262).
            }
        }, "proot-probe-out").apply {
            isDaemon = true
            start()
        }
        var timedOut = false
        var exitCode: Int? = null
        try {
            if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                exitCode = process.exitValue()
            } else {
                timedOut = true
                process.destroyForcibly()
                if (killWaitMs > 0L) process.waitFor(killWaitMs, TimeUnit.MILLISECONDS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            process.destroyForcibly()
        } finally {
            if (timedOut) {
                try {
                    process.inputStream.close()
                } catch (_: IOException) {
                }
            }
            // Thread.join(0) waits indefinitely in Java, so always guard joinMs > 0.
            val joinMs = if (timedOut) killWaitMs.coerceAtMost(500L) else 1_000L
            if (!Thread.currentThread().isInterrupted && joinMs > 0L) {
                try {
                    reader.join(joinMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            try {
                process.inputStream.close()
            } catch (_: IOException) {
            }
            try {
                process.errorStream.close()
            } catch (_: IOException) {
            }
        }
        val text = synchronized(out) { String(out.toByteArray(), Charsets.UTF_8) }
        return ProcessResult(exitCode = exitCode, output = text, timedOut = timedOut)
    }

    /**
     * Plain ptrace sees syscalls, but libc can read the clock entirely in the vDSO.
     * On armv7 only, try hiding it if plain ptrace also fails. Keep the old fallback
     * when nothing passes, including when the shell itself cannot start.
     */
    fun selectFlags(armv7: Boolean, probe: (Map<String, String>) -> Boolean): Map<String, String> =
        selectFlagsWithStatus(armv7) { flags -> if (probe(flags)) ProbeStatus.PASS else ProbeStatus.FAIL }

    /**
     * Status-aware variant of [selectFlags]: if plain ptrace times out on armv7 (e.g. a stuck
     * clone/ptrace loop), skip the `PROOT_NO_VDSO` retry because hiding the vDSO only fixes bad
     * clock readings and cannot unhang plain ptrace.
     */
    fun selectFlagsWithStatus(armv7: Boolean, probe: (Map<String, String>) -> ProbeStatus): Map<String, String> {
        if (probe(emptyMap()) == ProbeStatus.PASS) return emptyMap()
        val plain = mapOf("PROOT_NO_SECCOMP" to "1")
        if (!armv7) return plain
        return when (probe(plain)) {
            ProbeStatus.PASS, ProbeStatus.TIMEOUT -> plain
            ProbeStatus.FAIL -> {
                val syscallOnly = plain + ("PROOT_NO_VDSO" to "1")
                if (probe(syscallOnly) == ProbeStatus.PASS) syscallOnly else plain
            }
        }
    }

    /** The guest and host clocks are one clock, so they only differ by seconds; a day is generous. */
    const val MAX_SKEW_SECONDS = 24 * 60 * 60L

    /** The epoch seconds on the last line of [output] that is a plain integer, or null. */
    fun parseEpoch(output: String): Long? =
        output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
            ?.takeIf { line -> line.all { it in '0'..'9' } && line.length <= 18 }
            ?.toLongOrNull()

    /** Whether [guestEpochSeconds] is within [MAX_SKEW_SECONDS] of [hostMillis]. */
    fun isSane(guestEpochSeconds: Long?, hostMillis: Long): Boolean {
        if (guestEpochSeconds == null) return false
        val skew = guestEpochSeconds - hostMillis / 1000
        return skew in -MAX_SKEW_SECONDS..MAX_SKEW_SECONDS
    }

    /** The probe passes when the shell exited cleanly and the guest clock agrees with the host. */
    fun probePassed(exitCode: Int, output: String, hostMillis: Long): Boolean =
        exitCode == 0 && isSane(parseEpoch(output), hostMillis)

    /** Classifies a [ProcessResult] into [ProbeStatus]. */
    fun probeStatus(result: ProcessResult, hostMillis: Long): ProbeStatus = when {
        result.timedOut -> ProbeStatus.TIMEOUT
        result.exitCode != null && probePassed(result.exitCode, result.output, hostMillis) -> ProbeStatus.PASS
        else -> ProbeStatus.FAIL
    }
}
