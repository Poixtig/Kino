/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.regex.Pattern

/** Atomic public sidecar; private and unidentified media never touch a file. */
internal class VideoMarkerRepository(
    @JvmField val identity: VideoMarkerStore.Identity,
    @JvmField val persistent: Boolean,
    private val backend: Backend,
    private val valid: Valid,
) {
    fun interface Valid {
        fun get(): Boolean
    }

    interface Backend {
        @Throws(IOException::class)
        fun read(): String

        @Throws(IOException::class)
        fun write(value: String)

        @Throws(IOException::class)
        fun preserve(value: String)
    }

    companion object {
        private val RX_MARKER_ID = Pattern.compile("[A-Za-z0-9_-]{1,256}")
        private val LOCK = Any()

        @Volatile
        private var clearing: Boolean = false

        private var privateDocument: String = ""
        private var privateEpoch: Long = 0L

        @JvmStatic
        fun clearing(): Boolean = clearing

        @JvmStatic
        fun finishClear() {
            clearing = false
        }

        @JvmStatic
        fun clearPrivate() {
            synchronized(LOCK) {
                privateDocument = ""
                privateEpoch++
            }
        }

        @JvmStatic
        fun opaqueId(value: String?): Boolean =
            value != null && RX_MARKER_ID.matcher(value).matches()

        @JvmStatic
        fun identify(
            config: Cms.Config?,
            site: Cms.Site?,
            video: Cms.Video?,
            line: Cms.Line?,
            episode: Cms.Episode?,
            privateMode: Boolean,
        ): VideoMarkerStore.Identity? {
            return try {
                if (config == null ||
                    config.raw.isNullOrEmpty() ||
                    site == null ||
                    video == null ||
                    line == null ||
                    episode == null ||
                    "live" == site.key ||
                    !opaqueId(video.id) ||
                    !opaqueId(episode.url) ||
                    site.key.isNullOrEmpty() ||
                    line.name.isNullOrEmpty()
                ) {
                    return null
                }
                var lines = 0
                var episodes = 0
                for (l in video.lines) if (line.name == l.name) lines++
                for (e in line.episodes) if (episode.url == e.url) episodes++
                if (lines != 1 || episodes != 1 || !line.episodes.contains(episode)) return null
                // The original opaque source player ID is allowed; resolved/signed playback URLs
                // are not.
                VideoMarkerStore.Identity(
                    if (privateMode) "private" else "public",
                    ConfigLibrary.hash(
                        ConfigLibrary.identity(config.origin, config.raw) +
                            ConfigLibrary.hash(config.raw),
                    ),
                    ConfigLibrary.hash(site.siteId()),
                    ConfigLibrary.hash(video.id),
                    ConfigLibrary.hash(episode.url),
                    ConfigLibrary.hash(line.name),
                )
            } catch (_: Exception) {
                null
            }
        }

        @JvmStatic
        fun open(
            a: MainActivity,
            controls: PlaybackControls,
            valid: Valid,
        ): VideoMarkerRepository {
            var id =
                identify(
                    a.config,
                    controls.site,
                    controls.video,
                    a.activeLine,
                    a.activeEpisode,
                    a.privateMode,
                )
            val stable = id != null
            if (id == null) {
                try {
                    val nonce = ConfigLibrary.hash(UUID.randomUUID().toString())
                    id = VideoMarkerStore.Identity("session", nonce, nonce, nonce, nonce, nonce)
                } catch (impossible: Exception) {
                    throw IllegalStateException(impossible)
                }
            }
            if (a.privateMode && stable) {
                val epoch = synchronized(LOCK) { privateEpoch }
                return VideoMarkerRepository(
                    id,
                    false,
                    object : Backend {
                        @Throws(IOException::class)
                        override fun read(): String {
                            check()
                            return privateDocument
                        }

                        @Throws(IOException::class)
                        override fun write(value: String) {
                            check()
                            privateDocument = value
                        }

                        override fun preserve(value: String) {
                            // Original private bytes stay in memory.
                        }

                        @Throws(IOException::class)
                        private fun check() {
                            if (epoch != privateEpoch) throw IOException("隐私会话已结束")
                        }
                    },
                    valid,
                )
            }
            if (!stable) {
                return VideoMarkerRepository(
                    id,
                    false,
                    object : Backend {
                        private var raw = ""

                        override fun read(): String = raw

                        override fun write(value: String) {
                            raw = value
                        }

                        override fun preserve(value: String) {}
                    },
                    valid,
                )
            }
            return VideoMarkerRepository(id, true, publicBackend(a.filesDir), valid)
        }

        private fun publicBackend(directory: File): Backend {
            val file = AtomicFile(File(directory, "video-markers-v2.json"))
            return object : Backend {
                @Throws(IOException::class)
                override fun read(): String {
                    if (!file.baseFile.exists() && !File("${file.baseFile}.bak").exists()) {
                        return ""
                    }
                    file.openRead().use { input ->
                        val bytes = ByteArrayOutputStream()
                        val buffer = ByteArray(4096)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (bytes.size() + n > 2 * 1024 * 1024) {
                                throw IOException("标记文件过大，原文件已保留")
                            }
                            bytes.write(buffer, 0, n)
                        }
                        return String(bytes.toByteArray(), StandardCharsets.UTF_8)
                    }
                }

                @Throws(IOException::class)
                override fun write(value: String) {
                    atomic(file, value)
                }

                @Throws(IOException::class)
                override fun preserve(value: String) {
                    try {
                        val backup =
                            AtomicFile(
                                File(
                                    directory,
                                    "video-markers-v2.corrupt-${ConfigLibrary.hash(value)}",
                                ),
                            )
                        if (!backup.baseFile.exists()) atomic(backup, value)
                    } catch (e: Exception) {
                        throw IOException("故障备份失败，原文件仍保留", e)
                    }
                }
            }
        }

        @JvmStatic
        fun count(a: MainActivity): Int {
            synchronized(LOCK) {
                if (clearing) return -1
                return try {
                    VideoMarkerStore.read(
                        if (a.privateMode) privateDocument else publicBackend(a.filesDir).read(),
                    ).records.size
                } catch (_: IOException) {
                    -1
                }
            }
        }

        // Capture only the already selected public directory on UI; never consult Activity on worker.
        @JvmStatic
        fun preparePublicClear(directory: File): MarkerClearTask.Write? {
            synchronized(LOCK) {
                if (clearing) return null
                val backend = publicBackend(directory)
                clearing = true
                return MarkerClearTask.Write {
                    MarkerClearTask.requireWorker()
                    synchronized(LOCK) {
                        val raw = backend.read()
                        val revision =
                            try {
                                VideoMarkerStore.read(raw).revision
                            } catch (_: IOException) {
                                backend.preserve(raw)
                                0L
                            }
                        if (revision == Long.MAX_VALUE) {
                            throw IOException("标记版本已达上限，原文件已保留")
                        }
                        backend.write(
                            "{\"schema\":2,\"revision\":${revision + 1},\"records\":[]}",
                        )
                    }
                }
            }
        }

        @Throws(IOException::class)
        private fun atomic(file: AtomicFile, value: String) {
            var stream: FileOutputStream? = null
            try {
                stream = file.startWrite()
                stream.write(value.toByteArray(StandardCharsets.UTF_8))
                stream.fd.sync()
                file.finishWrite(stream)
                stream = null // A read-back failure must not delete an already committed document.
                if (value != String(file.readFully(), StandardCharsets.UTF_8)) {
                    throw IOException("写入后校验失败，保持暂停并请重新读取")
                }
            } catch (e: IOException) {
                if (stream != null) file.failWrite(stream)
                throw e
            }
        }
    }

    @Throws(IOException::class)
    fun read(): VideoMarkerStore.Document {
        synchronized(LOCK) {
            if (clearing || !valid.get()) throw IOException("播放上下文已失效")
            val raw = backend.read()
            return try {
                VideoMarkerStore.read(raw)
            } catch (corrupt: IOException) {
                try {
                    backend.preserve(raw)
                } catch (backupFailed: IOException) {
                    corrupt.addSuppressed(backupFailed)
                }
                throw corrupt
            }
        }
    }

    @Throws(IOException::class)
    fun write(revision: Long, intro: Boolean, value: VideoMarkerStore.Field): Long {
        synchronized(LOCK) {
            if (clearing || !valid.get()) throw IOException("播放上下文已失效")
            read() // Corrupt/unsupported documents are preserved, never replaced by an empty one.
            val next = VideoMarkerStore.update(backend.read(), revision, identity, intro, value)
            if (clearing || !valid.get()) throw IOException("播放上下文已失效")
            backend.write(next) // Must succeed before the transaction may resume playback.
            return revision + 1
        }
    }
}
