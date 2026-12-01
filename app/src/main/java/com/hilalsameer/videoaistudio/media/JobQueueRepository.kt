package com.hilalsameer.videoaistudio.media

import android.content.Context
import java.io.File

/**
 * Android side of the processing queue (0.13.0, TD-039):
 * persists the pure [JobQueueStore] as JSON in internal
 * storage (filesDir/jobqueue.json), exactly the
 * ProjectsRepository pattern (TD-016) — a full rewrite of a
 * small file on every change; the queue holds job
 * descriptions, not media.
 *
 * The persisted queue is the single source of truth: the
 * Batch screen enqueues into it, QueueService drains it,
 * and the Queue screen reads and edits it. A write failure
 * must never crash a screen or the drain — the worst case
 * is a stale list, never a lost video.
 */
object JobQueueRepository {
    private const val FILE_NAME = "jobqueue.json"

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    @Synchronized
    fun load(context: Context): JobQueueStore {
        val f = file(context)
        if (!f.exists()) return JobQueueStore()
        return try {
            JobQueueStore.decode(f.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            JobQueueStore()
        }
    }

    @Synchronized
    fun save(context: Context, store: JobQueueStore) {
        try {
            val f = file(context)
            val tmp = File(context.filesDir, FILE_NAME + ".tmp")
            tmp.writeText(store.encode(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(store.encode(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            // Best effort, like the Projects registry.
        }
    }

    /** Load, mutate, persist — the one write path every
     *  caller shares, so mutations never race each other. */
    @Synchronized
    fun update(context: Context, change: (JobQueueStore) -> Unit): JobQueueStore {
        val store = load(context)
        change(store)
        save(context, store)
        return store
    }
}
