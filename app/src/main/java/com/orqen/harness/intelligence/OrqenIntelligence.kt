package com.orqen.harness.intelligence

import java.util.concurrent.atomic.AtomicReference

/**
 * Process-wide handle for Orqen's native intelligence engine.
 *
 * The engine is used from agent coroutines, from the local protocol gateway and
 * from provider routing, all of which may run concurrently and none of which own
 * a lifecycle. A single process-wide instance keeps the metrics and the
 * deduplication/freshness caches coherent, and makes the engine observable from
 * the settings and analytics screens without threading a dependency through the
 * whole runtime stack.
 *
 * Configuration is pushed in by [com.orqen.harness.data.AppPreferences] whenever the
 * user changes it, and read lock-free on the hot path.
 */
object OrqenIntelligence {

    private val configRef = AtomicReference(IntelligenceConfig.DEFAULT)

    val memory: ContextIntelligence = ContextIntelligence()

    val metrics: IntelligenceMetrics = IntelligenceMetrics()

    /** Per-session & per-turn API telemetry store (decoupled from UI rendering). */
    val telemetry: SessionTelemetryStore = SessionTelemetryStore()

    /** The shared engine. Thread-safe; safe to call from any dispatcher. */
    val engine: OrqenIntelligenceEngine = OrqenIntelligenceEngine()

    var config: IntelligenceConfig
        get() = configRef.get()
        set(value) {
            configRef.set(value)
        }

    fun updateConfig(transform: (IntelligenceConfig) -> IntelligenceConfig) {
        while (true) {
            val current = configRef.get()
            val next = transform(current)
            if (configRef.compareAndSet(current, next)) return
        }
    }

    fun snapshot(): MetricsSnapshot = metrics.snapshot()
}
