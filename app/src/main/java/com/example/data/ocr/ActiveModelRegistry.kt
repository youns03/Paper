package com.example.data.ocr

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thread-safe reference counter tracking OCR models currently in active use.
 * Prevents deleting or replacing a model file while a background OCR job is executing with it.
 */
object ActiveModelRegistry {
    private val refCounts = ConcurrentHashMap<String, AtomicInteger>()

    fun acquire(modelIds: Collection<String>) {
        modelIds.forEach { id ->
            refCounts.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
        }
    }

    fun release(modelIds: Collection<String>) {
        modelIds.forEach { id ->
            val counter = refCounts[id] ?: return@forEach
            val next = counter.decrementAndGet()
            if (next <= 0) {
                counter.compareAndSet(next, 0)
            }
        }
    }

    fun isInUse(modelId: String): Boolean = (refCounts[modelId]?.get() ?: 0) > 0

    fun activeModelIds(): Set<String> = refCounts.entries
        .filter { it.value.get() > 0 }
        .map { it.key }
        .toSet()

    inline fun <T> withModels(modelIds: Collection<String>, block: () -> T): T {
        acquire(modelIds)
        return try {
            block()
        } finally {
            release(modelIds)
        }
    }

    /** Test helper to clear counts between unit tests. */
    internal fun resetForTest() {
        refCounts.clear()
    }
}
