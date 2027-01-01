// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoSearchAggregator
import com.poixtig.kino.core.KinoSearchDispatcher
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * Dual-lane bounded global search coordinator separating cancelable HTTP/Emby/Alist queries
 * from native plugin spiders so wedged plugins cannot starve healthy sources or leak stale
 * callbacks after close.
 */
class SearchCoordinator @JvmOverloads constructor(
    private val runner: Runner,
    private val listener: Listener,
    private val requestMs: Long = 20_000L,
    private val sessionMs: Long = 90_000L,
    resultLimit: Int = 24,
    maxConcurrency: Int = 0,
) : AutoCloseable {

    enum class Outcome {
        RESULT,
        EMPTY,
        FAILED,
        VERIFICATION_REQUIRED,
        TIMEOUT,
        BUSY,
    }

    class VerificationRequiredException : IOException("此片源需要完成网站验证码")

    fun interface Runner {
        @Throws(Exception::class)
        fun search(site: Cms.Site, query: String): List<Cms.Video>?
    }

    fun interface Listener {
        fun source(site: Cms.Site, videos: List<Cms.Video>, outcome: Outcome)
    }

    private val jobs = ArrayList<Job>()
    private val resultLimit: Int = max(1, resultLimit)
    private val maxConcurrency: Int = max(0, maxConcurrency)

    @Volatile private var closed = false
    @Volatile private var oomAborted = false

    private var deadline: KinoSearchAggregator.DeadlineHandle? = null
    private var exhaustionGraceFuture: KinoSearchAggregator.DeadlineHandle? = null
    private var nextHttpJob = 0
    private var nextPluginJob = 0
    private var inFlightHttp = 0
    private var inFlightPlugin = 0

    @Synchronized
    fun start(sites: List<Cms.Site>, query: String) {
        if (closed || jobs.isNotEmpty()) throw IllegalStateException("Search already started")
        for (site in sites) jobs.add(Job(site, query))
        ACTIVE_COORDINATORS.add(this)
        deadline = KinoSearchAggregator.scheduleDeadline(sessionMs) {
            for (job in jobs) {
                job.finish(Collections.emptyList(), if (job.started) Outcome.TIMEOUT else Outcome.BUSY)
            }
            unregisterCoordinator()
        }
        pump()
    }

    @Synchronized
    private fun unregisterCoordinator() {
        ACTIVE_COORDINATORS.remove(this)
        exhaustionGraceFuture?.cancel()
        exhaustionGraceFuture = null
    }

    @Synchronized
    private fun hasPendingPluginJob(): Boolean {
        for (i in nextPluginJob until jobs.size) {
            val job = jobs[i]
            if (!usesHttpPool(job.site) && !job.done.get()) return true
        }
        return false
    }

    @Synchronized
    private fun scheduleExhaustionGraceIfNeeded() {
        if (closed || oomAborted || inFlightPlugin > 0 || !hasPendingPluginJob()) return
        val existing = exhaustionGraceFuture
        if (existing != null && !existing.isDone()) return
        val graceMs = computeExhaustionGraceMs(requestMs, sessionMs)
        exhaustionGraceFuture = KinoSearchAggregator.scheduleDeadline(graceMs) {
            var busyJobs: ArrayList<Job>? = null
            synchronized(this@SearchCoordinator) {
                exhaustionGraceFuture = null
                if (closed || oomAborted) return@scheduleDeadline
                if (inFlightPlugin == 0 && isPluginPoolExhausted()) {
                    busyJobs = ArrayList()
                    while (nextPluginJob < jobs.size) {
                        val j = jobs[nextPluginJob++]
                        if (!usesHttpPool(j.site) && !j.done.get()) busyJobs?.add(j)
                    }
                }
            }
            val toFinish = busyJobs
            if (toFinish != null) {
                for (j in toFinish) j.finish(Collections.emptyList(), Outcome.BUSY)
            } else {
                pump()
            }
        }
    }

    @Synchronized
    private fun pump() {
        if (closed) return
        if (oomAborted) {
            for (j in jobs) {
                if (!j.done.get()) j.finish(Collections.emptyList(), Outcome.BUSY)
            }
            nextHttpJob = jobs.size
            nextPluginJob = jobs.size
            unregisterCoordinator()
            return
        }

        // Lane 1: cancelable HTTP / Emby / Alist sources.
        while (!closed && !oomAborted && nextHttpJob < jobs.size) {
            val room = if (maxConcurrency > 0) {
                max(0, maxConcurrency - (inFlightHttp + inFlightPlugin))
            } else {
                max(0, HTTP_CONCURRENCY - inFlightHttp)
            }
            if (room <= 0) break
            val job = jobs[nextHttpJob++]
            if (!usesHttpPool(job.site) || job.done.get()) continue
            if (isSiteWedged(job.site.key) || isSiteInErrorCooldown(job.site.key)) {
                job.finish(Collections.emptyList(), Outcome.BUSY)
                continue
            }
            job.allocatedHttp = true
            inFlightHttp++
            try {
                job.future = RequestScope.submit(HTTP_NETWORK, job)
            } catch (_: RejectedExecutionException) {
                job.finish(Collections.emptyList(), Outcome.BUSY)
            }
        }

        // Lane 2: JS / Python / Dex plugin spiders.
        var stalled = false
        while (!closed && !oomAborted && nextPluginJob < jobs.size) {
            val job = jobs[nextPluginJob]
            if (usesHttpPool(job.site) || job.done.get()) {
                nextPluginJob++
                continue
            }
            if (isSiteWedged(job.site.key) || isSiteInErrorCooldown(job.site.key)) {
                nextPluginJob++
                job.finish(Collections.emptyList(), Outcome.BUSY)
                continue
            }
            val free = computeFreePluginWorkers()
            if (free <= 0) {
                stalled = true
                break
            }
            val limit = min(baseThreads, free)
            val headroom = if (maxConcurrency > 0) {
                max(0, min(maxConcurrency - (inFlightHttp + inFlightPlugin), limit - inFlightPlugin))
            } else {
                max(0, limit - inFlightPlugin)
            }
            if (headroom <= 0) break
            nextPluginJob++
            exhaustionGraceFuture?.cancel()
            exhaustionGraceFuture = null
            job.allocatedPlugin = true
            inFlightPlugin++
            try {
                job.future = RequestScope.submit(NETWORK, job)
            } catch (_: RejectedExecutionException) {
                job.finish(Collections.emptyList(), Outcome.BUSY)
            }
        }
        if (stalled) scheduleExhaustionGraceIfNeeded()
        if (jobs.all { it.done.get() }) unregisterCoordinator()
    }

    internal inner class Job(
        @JvmField val site: Cms.Site,
        @JvmField val query: String,
    ) : Runnable {
        @JvmField val done = AtomicBoolean()
        @JvmField val exited = AtomicBoolean()
        @JvmField val wedged = AtomicBoolean()
        @JvmField @Volatile var started = false
        @JvmField @Volatile var startedAtNanos = 0L
        @JvmField @Volatile var runningThread: Thread? = null
        @JvmField var allocatedHttp = false
        @JvmField var allocatedPlugin = false
        @JvmField @Volatile var future: Future<*>? = null
        @JvmField @Volatile var timeout: KinoSearchAggregator.DeadlineHandle? = null

        override fun run() {
            if (closed || done.get()) {
                exited.set(true)
                return
            }
            if (isSiteWedged(site.key)) {
                exited.set(true)
                finish(Collections.emptyList(), Outcome.BUSY)
                return
            }
            runningThread = Thread.currentThread()
            startedAtNanos = System.nanoTime()
            started = true
            timeout = KinoSearchAggregator.scheduleDeadline(requestMs) {
                finish(Collections.emptyList(), Outcome.TIMEOUT)
            }
            try {
                val raw = runner.search(site, query)
                val videos = ArrayList<Cms.Video>()
                val seen = HashSet<String>()
                if (raw != null) {
                    for (v in raw) {
                        val id = v?.id
                        if (!id.isNullOrEmpty() && !id.startsWith("msearch:") && seen.add(id)) {
                            videos.add(v)
                            if (videos.size == resultLimit) break
                        }
                    }
                }
                clearSiteErrorCooldown(site.key)
                finish(videos, if (videos.isEmpty()) Outcome.EMPTY else Outcome.RESULT)
            } catch (err: Throwable) {
                recordSiteErrorIfNeeded(site.key, err)
                if (err is OutOfMemoryError) {
                    oomAborted = true
                    try { onLowMemoryHook?.run() } catch (_: Throwable) { }
                }
                val outcome = when {
                    Thread.currentThread().isInterrupted -> Outcome.TIMEOUT
                    err is VerificationRequiredException -> Outcome.VERIFICATION_REQUIRED
                    else -> Outcome.FAILED
                }
                finish(Collections.emptyList(), outcome)
            } finally {
                exited.set(true)
                runningThread = null
                if (wedged.compareAndSet(true, false)) onWedgedJobExited(site.key)
            }
        }

        fun markWedgedIfRunning() {
            if (started && !exited.get() && wedged.compareAndSet(false, true)) {
                onJobWedged(site.key)
                if (exited.get() && wedged.compareAndSet(true, false)) onWedgedJobExited(site.key)
            }
        }

        fun finish(videos: List<Cms.Video>, outcome: Outcome) {
            if (!done.compareAndSet(false, true)) return
            timeout?.cancel()
            if (outcome == Outcome.TIMEOUT || outcome == Outcome.BUSY) {
                future?.cancel(true)
                markWedgedIfRunning()
            }
            if (!site.key.isNullOrEmpty()) {
                val elapsed = if (startedAtNanos > 0L) {
                    max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos))
                } else {
                    1L
                }
                when (outcome) {
                    Outcome.RESULT, Outcome.EMPTY -> KinoSearchAggregator.recordSiteOutcome(site.key, elapsed, true, "")
                    Outcome.TIMEOUT, Outcome.FAILED -> KinoSearchAggregator.recordSiteOutcome(site.key, elapsed, false, outcome.name)
                    else -> Unit
                }
            }
            synchronized(this@SearchCoordinator) {
                if (allocatedHttp) {
                    allocatedHttp = false
                    if (inFlightHttp > 0) inFlightHttp--
                }
                if (allocatedPlugin) {
                    allocatedPlugin = false
                    if (inFlightPlugin > 0) inFlightPlugin--
                }
            }
            if (!closed) {
                listener.source(site, Collections.unmodifiableList(videos), outcome)
                KinoSearchAggregator.dispatchControl {
                    try { pump() } catch (_: Throwable) { }
                }
            }
        }

        fun cancel() {
            done.set(true)
            timeout?.cancel()
            future?.cancel(true)
            if (started && !exited.get() && !usesHttpPool(site)) {
                KinoSearchAggregator.scheduleDeadline(4500L) {
                    if (!exited.get()) markWedgedIfRunning()
                }
            }
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        unregisterCoordinator()
        deadline?.cancel()
        for (job in jobs) job.cancel()
        NETWORK.purge()
        HTTP_NETWORK.purge()
    }

    companion object {
        const val HTTP_CONCURRENCY: Int = 8
        private val POOL_LOCK = Any()
        private var baseThreads = 6
        private var maxPoolThreads = 16
        private var wedgedWorkers = 0

        @JvmField @Volatile var onLowMemoryHook: Runnable? = null

        private val WEDGED_SITES = ConcurrentHashMap<String, AtomicInteger>()
        private val WEDGED_AT_NANOS = ConcurrentHashMap<String, Long>()
        private val ERROR_COOLDOWN_UNTIL_NANOS = ConcurrentHashMap<String, Long>()
        private val CONSECUTIVE_ERRORS = ConcurrentHashMap<String, AtomicInteger>()
        private val ACTIVE_COORDINATORS = CopyOnWriteArraySet<SearchCoordinator>()
        private val WEDGED_SITE_TTL_NANOS = TimeUnit.SECONDS.toNanos(15)
        private val ERROR_COOLDOWN_TTL_NANOS = TimeUnit.SECONDS.toNanos(45)

        private val NETWORK: ThreadPoolExecutor = KinoExecutors.newThreadPool(
            namePrefix = "kino-global-search",
            coreThreads = 6,
            maxThreads = 6,
            keepAliveSeconds = 30L,
            numbered = false,
        )

        private val HTTP_NETWORK: ThreadPoolExecutor = KinoExecutors.newThreadPool(
            namePrefix = "kino-http-search",
            coreThreads = HTTP_CONCURRENCY,
            maxThreads = HTTP_CONCURRENCY,
            keepAliveSeconds = 30L,
            numbered = false,
        )

        private fun isSiteInErrorCooldown(key: String?): Boolean {
            if (key.isNullOrEmpty()) return false
            val until = ERROR_COOLDOWN_UNTIL_NANOS[key] ?: return false
            if (System.nanoTime() < until) return true
            ERROR_COOLDOWN_UNTIL_NANOS.remove(key, until)
            return false
        }

        private fun clearSiteErrorCooldown(key: String?) {
            if (key.isNullOrEmpty()) return
            CONSECUTIVE_ERRORS.remove(key)
            ERROR_COOLDOWN_UNTIL_NANOS.remove(key)
        }

        private fun recordSiteErrorIfNeeded(key: String?, error: Throwable) {
            if (key.isNullOrEmpty()) return
            val msg = error.message.orEmpty()
            val fault = error is ArrayIndexOutOfBoundsException ||
                error is IndexOutOfBoundsException ||
                msg.contains("HTTP 500") ||
                msg.contains("HTTP 502") ||
                msg.contains("HTTP 503") ||
                msg.contains("status 500")
            if (!fault) return
            val counter = CONSECUTIVE_ERRORS[key] ?: AtomicInteger(0).let { created ->
                CONSECUTIVE_ERRORS.putIfAbsent(key, created) ?: created
            }
            if (counter.incrementAndGet() >= 2) {
                ERROR_COOLDOWN_UNTIL_NANOS[key] = System.nanoTime() + ERROR_COOLDOWN_TTL_NANOS
            }
        }

        @JvmStatic
        fun configureThreads(count: Int) {
            synchronized(POOL_LOCK) {
                baseThreads = max(2, min(8, count))
                syncPoolCapacityLocked()
            }
        }

        @JvmStatic
        fun configureMaxPoolThreads(cap: Int) {
            synchronized(POOL_LOCK) {
                val lowRam = Runtime.getRuntime().maxMemory() <= 132L * 1024L * 1024L
                maxPoolThreads = KinoSearchDispatcher.clampMaxPoolThreads(cap, lowRam)
                syncPoolCapacityLocked()
            }
        }

        @JvmStatic
        fun computePoolCapacity(base: Int, wedged: Int, maxCap: Int): Int =
            KinoSearchDispatcher.computePoolCapacity(base, wedged, maxCap)

        @JvmStatic
        fun computeSessionTimeoutMs(sourceCount: Int, perSourceTimeoutMs: Long, pluginThreads: Int): Long =
            KinoSearchDispatcher.computeSessionTimeoutMs(sourceCount, perSourceTimeoutMs, pluginThreads)

        @JvmStatic
        fun computeExhaustionGraceMs(requestMs: Long, sessionMs: Long): Long =
            KinoSearchDispatcher.computeExhaustionGraceMs(requestMs, sessionMs)

        private fun syncPoolCapacityLocked() {
            val target = computePoolCapacity(baseThreads, wedgedWorkers, maxPoolThreads)
            if (target > NETWORK.maximumPoolSize) {
                NETWORK.maximumPoolSize = target
                NETWORK.corePoolSize = target
            } else {
                NETWORK.corePoolSize = target
                NETWORK.maximumPoolSize = target
            }
        }

        private fun onJobWedged(siteKey: String?) {
            synchronized(POOL_LOCK) {
                wedgedWorkers++
                if (!siteKey.isNullOrEmpty()) {
                    val counter = WEDGED_SITES[siteKey] ?: AtomicInteger(0).let { created ->
                        WEDGED_SITES.putIfAbsent(siteKey, created) ?: created
                    }
                    counter.incrementAndGet()
                    WEDGED_AT_NANOS[siteKey] = System.nanoTime()
                }
                syncPoolCapacityLocked()
            }
        }

        private fun onWedgedJobExited(siteKey: String?) {
            synchronized(POOL_LOCK) {
                if (wedgedWorkers > 0) wedgedWorkers--
                if (!siteKey.isNullOrEmpty()) {
                    val counter = WEDGED_SITES[siteKey]
                    if (counter != null && counter.decrementAndGet() <= 0) {
                        WEDGED_SITES.remove(siteKey, counter)
                        WEDGED_AT_NANOS.remove(siteKey)
                    }
                }
                syncPoolCapacityLocked()
            }
            if (ACTIVE_COORDINATORS.isNotEmpty()) {
                KinoSearchAggregator.dispatchControl {
                    for (coord in ACTIVE_COORDINATORS) {
                        try { coord.pump() } catch (_: Throwable) { }
                    }
                }
            }
        }

        @JvmStatic
        fun isSiteWedged(siteKey: String?): Boolean {
            if (siteKey.isNullOrEmpty()) return false
            val counter = WEDGED_SITES[siteKey]
            if (counter == null || counter.get() <= 0) return false
            val since = WEDGED_AT_NANOS[siteKey]
            if (since != null && System.nanoTime() - since > WEDGED_SITE_TTL_NANOS) {
                synchronized(POOL_LOCK) {
                    val latest = WEDGED_SITES[siteKey]
                    val latestSince = WEDGED_AT_NANOS[siteKey]
                    if (latest != null && latestSince != null && System.nanoTime() - latestSince > WEDGED_SITE_TTL_NANOS) {
                        val expired = max(0, latest.get())
                        WEDGED_SITES.remove(siteKey, latest)
                        WEDGED_AT_NANOS.remove(siteKey)
                        wedgedWorkers = max(0, wedgedWorkers - expired)
                        syncPoolCapacityLocked()
                        return false
                    }
                }
            }
            return true
        }

        private fun isPluginPoolExhausted(): Boolean = synchronized(POOL_LOCK) {
            wedgedWorkers >= computePoolCapacity(baseThreads, wedgedWorkers, maxPoolThreads)
        }

        private fun computeFreePluginWorkers(): Int = synchronized(POOL_LOCK) {
            max(0, computePoolCapacity(baseThreads, wedgedWorkers, maxPoolThreads) - wedgedWorkers)
        }

        private fun usesHttpPool(site: Cms.Site): Boolean =
            site.supported() ||
                HttpT4Engine.eligible(site) ||
                (site.api != null && (site.api.startsWith("emby://account/") || site.api.startsWith("alist://mount/")))
    }
}
