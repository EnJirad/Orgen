package com.orqen.harness.model

/**
 * Lifecycle of one agent run, from accepting the request to the terminal state.
 *
 * These used to be folded into a single "running" boolean plus an overloaded
 * `SessionStarted` event, which is why the screen could show a spinner while nothing had been
 * sent to a provider yet. A run now reports the phase it is really in, and only
 * [hasProviderEvidence] phases may be presented to the user as "thinking" or "connected".
 */
enum class RunPhase(val id: String) {
    /** Workspace, checkpoint, tools and prompt are being prepared. Nothing is running yet. */
    PREPARING_RUNTIME("preparing_runtime"),

    /** The runtime child process is being spawned (PRoot / native spawn). */
    STARTING_PROCESS("starting_process"),

    /** Process is up and the provider request is being established. */
    CONNECTING_PROVIDER("connecting_provider"),

    /** Request sent; waiting for the provider's first token. */
    WAITING_FIRST_RESPONSE("waiting_first_response"),

    /** Provider tokens are arriving. */
    STREAMING("streaming"),

    /** A tool (Bash, Gradle, Read…) is executing; provider silence is expected here. */
    EXECUTING_TOOL("executing_tool"),

    /** The supervisor is reconnecting after a recoverable stop. */
    RECOVERING("recovering"),

    COMPLETED("completed"),
    FAILED("failed"),
    ;

    val isTerminal: Boolean get() = this == COMPLETED || this == FAILED

    /**
     * True only when something was really received from the provider.
     *
     * `SessionStarted` is *not* evidence: a bridge emits it before the process exists. The UI
     * must never show "thinking" before this becomes true.
     */
    val hasProviderEvidence: Boolean
        get() = this == STREAMING || this == EXECUTING_TOOL || this == COMPLETED

    /** True while a long-running tool may legitimately keep the provider silent. */
    val isToolActive: Boolean get() = this == EXECUTING_TOOL

    /** Phases in which the runtime must be spawned but has not necessarily answered yet. */
    val isStartup: Boolean
        get() = this == PREPARING_RUNTIME || this == STARTING_PROCESS ||
            this == CONNECTING_PROVIDER || this == WAITING_FIRST_RESPONSE
}

/**
 * Steps of the recovery state machine, owned only by `AgentRunHost`.
 *
 * The screen renders exactly one card from the newest value, so the user always sees one real
 * state instead of a growing list of "reconnecting" lines.
 */
enum class RecoveryStage(val id: String) {
    IDLE("idle"),
    /** Waiting out the retry delay before the next attempt. */
    RECONNECTING("reconnecting"),
    /** The previous runtime is being terminated before a new one may start. */
    STOPPING_OLD_RUNTIME("stopping_old_runtime"),
    /** A new runtime session is being launched for the resumed work. */
    STARTING_NEW_RUNTIME("starting_new_runtime"),
    /** Runtime is up; waiting for the provider's first response. */
    WAITING_PROVIDER("waiting_provider"),
    /** The continuation was accepted and is streaming again. */
    RESUMED("resumed"),
    /** The supervisor is parked until connectivity returns. */
    WAITING_NETWORK("waiting_network"),
    /** The retry budget or the recovery deadline is spent: report, never spin. */
    UNRECOVERABLE("unrecoverable"),
    ;

    val isTerminal: Boolean get() = this == RESUMED || this == UNRECOVERABLE
}
