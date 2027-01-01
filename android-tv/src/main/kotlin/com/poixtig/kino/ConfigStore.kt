// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoStorageRuntime
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong

/** Configuration destination, independent from preferences and media/account storage. */
class ConfigStore(@JvmField val directory: File) {
    class PointerSnapshot @JvmOverloads constructor(
        @JvmField val origin: String?,
        @JvmField val selectedSite: String?,
        @JvmField val stateTag: Any? = null,
    )

    interface PointerStore {
        fun readCurrentPointers(): PointerSnapshot?
        fun applyPointers(snapshot: PointerSnapshot)
    }

    fun interface FailureCallback {
        fun onWriteFailed(seq: Long, error: Exception, rolledBackTo: PointerSnapshot?)
    }

    private val pointerLock = Any()
    private val writeSeq = AtomicLong()
    private var confirmedPointers: PointerSnapshot? = null

    fun latestWriteSeq(): Long = writeSeq.get()

    fun saveAsync(
        raw: String,
        nextPointers: PointerSnapshot?,
        pointerStore: PointerStore?,
        onFailure: FailureCallback?,
    ): Future<Boolean> {
        val seq: Long
        synchronized(pointerLock) {
            if (confirmedPointers == null && pointerStore != null) {
                confirmedPointers = pointerStore.readCurrentPointers()
            }
            seq = writeSeq.incrementAndGet()
            if (pointerStore != null && nextPointers != null) {
                pointerStore.applyPointers(nextPointers)
            }
        }
        return WRITE_EXECUTOR.submit(Callable {
            if (seq < writeSeq.get()) {
                return@Callable false
            }
            try {
                write(raw)
                synchronized(pointerLock) {
                    confirmedPointers = nextPointers
                }
                true
            } catch (error: Exception) {
                AppLog.w("ConfigStore", "Sequenced config write #$seq failed", error)
                var rollback: PointerSnapshot? = null
                var notify = false
                synchronized(pointerLock) {
                    if (seq == writeSeq.get()) {
                        val appliedRollback = confirmedPointers
                        rollback = appliedRollback
                        if (pointerStore != null && appliedRollback != null) {
                            pointerStore.applyPointers(appliedRollback)
                        }
                        notify = true
                    }
                }
                if (notify && onFailure != null) {
                    onFailure.onWriteFailed(seq, error, rollback)
                }
                false
            }
        })
    }

    @Synchronized
    @Throws(IOException::class)
    fun write(raw: String) {
        if (!directory.exists() && !directory.mkdirs()) throw IOException("配置目录不可用")
        val pending = File.createTempFile("config-", ".tmp", directory)
        try {
            FileOutputStream(pending).use { out ->
                out.write(raw.toByteArray(StandardCharsets.UTF_8))
                out.fd.sync()
            }
            val target = File(directory, "config.json")
            if (!pending.renameTo(target)) {
                // Windows cannot rename over an existing file; Android uses the atomic path above.
                val backup = File(directory, "config.json.bak")
                if (!target.isFile ||
                    (backup.exists() && !backup.delete()) ||
                    !target.renameTo(backup)
                ) {
                    throw IOException("无法保存配置，原配置已保留")
                }
                if (!pending.renameTo(target)) {
                    backup.renameTo(target)
                    throw IOException("无法保存配置，原配置已保留")
                }
                backup.delete()
            }
        } finally {
            pending.delete()
        }
    }

    companion object {
        @JvmField
        val WRITE_EXECUTOR: ExecutorService =
            KinoStorageRuntime.createSerialExecutor("config-store")
    }
}
