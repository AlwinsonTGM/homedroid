package dev.homedroid

/**
 * Pure visibility and display-state rules for supervised daemons in user-facing service views
 * (Overview, standby view, service sheet, and home-screen widgets).
 *
 * `sshd` also serves the dashboard's loopback web terminal when SSH & SFTP is off
 * (`Services.enabled`), so the process stays supervised on `127.0.0.1:0` even while
 * [sshEnabled] is false. Match the web dashboard's module semantics: never present that
 * internal loopback helper as a running or retrying "SSH & SFTP" service.
 */
object ServiceDisplayCore {
    const val SSHD = "sshd"

    enum class State { RUNNING, STARTING, STOPPED, RETRYING, OFF }

    data class Summary(
        val total: Int,
        val running: Int,
        val retrying: Int,
    )

    /** Whether [name] should be listed and counted in user-facing service views. */
    fun isVisible(name: String, sshEnabled: Boolean): Boolean =
        name != SSHD || sshEnabled

    /** Filters [items] to user-facing services only, preserving input order. */
    fun <T> visible(items: List<T>, sshEnabled: Boolean, nameOf: (T) -> String): List<T> =
        items.filter { isVisible(nameOf(it), sshEnabled) }

    /**
     * Display state for a single daemon, matching `dashboard.html`'s module badge logic:
     * disabled `sshd` reports [State.OFF] even if the loopback terminal daemon is running
     * or retrying, unless the daemon is already stopping (`"stopped"`).
     */
    fun displayState(name: String, rawState: String, sshEnabled: Boolean): State {
        val normalized = rawState.trim().lowercase()
        if (name == SSHD && !sshEnabled && normalized != "stopped") return State.OFF
        return when (normalized) {
            "running" -> State.RUNNING
            "starting" -> State.STARTING
            "backoff" -> State.RETRYING
            else -> State.STOPPED
        }
    }

    /** Whether restart counts should be displayed for [name] in user-facing service views. */
    fun showRestarts(name: String, sshEnabled: Boolean): Boolean =
        isVisible(name, sshEnabled)

    /** Summarizes visible services only, so internal loopback `sshd` never skews counts or status. */
    fun <T> summarize(
        items: List<T>,
        sshEnabled: Boolean,
        nameOf: (T) -> String,
        stateOf: (T) -> String,
    ): Summary {
        val shown = visible(items, sshEnabled, nameOf)
        var running = 0
        var retrying = 0
        for (item in shown) {
            when (displayState(nameOf(item), stateOf(item), sshEnabled)) {
                State.RUNNING -> running++
                State.RETRYING -> retrying++
                State.STARTING, State.STOPPED, State.OFF -> Unit
            }
        }
        return Summary(total = shown.size, running = running, retrying = retrying)
    }
}
