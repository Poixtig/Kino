// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/** Bounded global search. A late or cancelled native plugin can never post a new result. */
class SearchCoordinator @JvmOverloads constructor(
    private val runner: Runner,
    private val listener: Listener,
    private val requestMs: Long = 20000L,
    private val sessionMs: Long = 90000L,
    resultLimit: Int = 24,
    maxConcurrency: Int = 0
) : AutoCloseable {

    enum class Outcome {
        RESULT,
        EMPTY,
        FAILED,
        VERIFICATION_REQUIRED,
        TIMEOUT,
        BUSY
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

    @Volatile
    private var closed = false

    @Volatile
    private var oomAborted = false

    private var deadline: com.poixtig.kino.core.KinoSearchAggregator.DeadlineHandle? = null
    private var exhaustionGraceFuture: com.poixtig.kino.core.KinoSearchAggregator.DeadlineHandle? = null
    private var nextHttpJob = 0
    private var nextPluginJob = 0
    private var inFlightHttp = 0
    private var inFlightPlugin = 0

    @Synchronized
    fun start(sites: List<Cms.Site>, query: String) {
        if (closed || jobs.isNotEmpty()) throw IllegalStateException("Search already started")
        for (site in sites) jobs.add(Job(site, query))
        ACTIVE_COORDINATORS.add(this)
        deadline = com.poixtig.kino.core.KinoSearchAggregator.scheduleDeadline(sessionMs) {
            for (job in jobs) {
                job.finish(
                    Collections.emptyList(),
                    if (job.started) Outcome.TIMEOUT else Outcome.BUSY
                )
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
        exhaustionGraceFuture =
            com.poixtig.kino.core.KinoSearchAggregator.scheduleDeadline(graceMs) {
                var toBusy: ArrayList<Job>? = null
                synchronized(this@SearchCoordinator) {
                    exhaustionGraceFuture = null
                    if (closed || oomAborted) return@scheduleDeadline
                    if (inFlightPlugin == 0 && isPluginPoolExhausted()) {
                        toBusy = ArrayList()
                        while (nextPluginJob < jobs.size) {
                            val j = jobs[nextPluginJob++]
                            if (!usesHttpPool(j.site) && !j.done.get()) {
                                toBusy!!.add(j)
                            }
                        }
                    }
                }
                if (toBusy != null) {
                    for (j in toBusy!!) {
                        j.finish(Collections.emptyList(), Outcome.BUSY)
                    }
                } else {
                    pump()
                }
            }
    }

    @Synchronized
    private fun pump() {
        if (closed) return
        if (oomAborted) {
            for (remaining in jobs) {
                if (!remaining.done.get()) {
                    remaining.finish(Collections.emptyList(), Outcome.BUSY)
                }
            }
            nextHttpJob = jobs.size
            nextPluginJob = jobs.size
            unregisterCoordinator()
            return
        }

        // Lane 1: Host-controlled HTTP / Emby / Alist sources (never starved by wedged spiders).
        while (!closed && !oomAborted && nextHttpJob < jobs.size) {
            val maxHttp = if (maxConcurrency > 0) {
                max(0, maxConcurrency - (inFlightHttp + inFlightPlugin))
            } else {
                max(0, HTTP_CONCURRENCY - inFlightHttp)
            }
            if (maxHttp <= 0) break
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

        // Lane 2: Native JS / Python / Dex plugin spiders.
        var stalledByExhaustion = false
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
            val freeWorkers = computeFreePluginWorkers()
            if (freeWorkers <= 0) {
                stalledByExhaustion = true
                break
            }
            val effectivePluginLimit = min(baseThreads, freeWorkers)
            val pluginHeadroom = if (maxConcurrency > 0) {
                max(
                    0,
                    min(
                        maxConcurrency - (inFlightHttp + inFlightPlugin),
                        effectivePluginLimit - inFlightPlugin
                    )
                )
            } else {
                max(0, effectivePluginLimit - inFlightPlugin)
            }
            if (pluginHeadroom <= 0) break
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
        if (stalledByExhaustion) {
            scheduleExhaustionGraceIfNeeded()
        }
        var allDone = true
        for (i in 0 until jobs.size) {
            if (!jobs[i].done.get()) {
                allDone = false
                break
            }
        }
        if (allDone) {
            unregisterCoordinator()
        }
    }

    internal inner class Job(
        @JvmField val site: Cms.Site,
        @JvmField val query: String
    ) : Runnable {
        @JvmField
        val done = AtomicBoolean()
        @JvmField
        val exited = AtomicBoolean()
        @JvmField
        val wedged = AtomicBoolean()
        @JvmField
        @Volatile
        var started = false
        @JvmField
        @Volatile
        var startedAtNanos = 0L
        @JvmField
        @Volatile
        var runningThread: Thread? = null
        @JvmField
        var allocatedHttp = false
        @JvmField
        var allocatedPlugin = false
        @JvmField
        @Volatile
        var future: Future<*>? = null
        @JvmField
        @Volatile
        var timeout: com.poixtig.kino.core.KinoSearchAggregator.DeadlineHandle? = null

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
            timeout = com.poixtig.kino.core.KinoSearchAggregator.scheduleDeadline(requestMs) {
                finish(Collections.emptyList(), Outcome.TIMEOUT)
            }
            try {
                val raw = runner.search(site, query)
                val videos = ArrayList<Cms.Video>()
                val seen = HashSet<String>()
                if (raw != null) {
                    for (v in raw) {
                        if (v != null
                            && v.id != null
                            && v.id.isNotEmpty()
                            && !v.id.startsWith("msearch:")
                            && seen.add(v.id)
                        ) {
                            videos.add(v)
                            if (videos.size == resultLimit) break
                        }
                    }
                }
                clearSiteErrorCooldown(site.key)
                finish(videos, if (videos.isEmpty()) Outcome.EMPTY else Outcome.RESULT)
            } catch (error: Throwable) {
                recordSiteErrorIfNeeded(site.key, error)
                if (error is OutOfMemoryError) {
                    oomAborted = true
                    val hook = onLowMemoryHook
                    if (hook != null) {
                        try {
                            hook.run()
                        } catch (_: Throwable) {
                        }
                    }
                }
                val outcome = when {
                    Thread.currentThread().isInterrupted -> Outcome.TIMEOUT
                    error is VerificationRequiredException -> Outcome.VERIFICATION_REQUIRED
                    else -> Outcome.FAILED
                }
                finish(Collections.emptyList(), outcome)
            } finally {
                exited.set(true)
                runningThread = null
                if (wedged.compareAndSet(true, false)) {
                    onWedgedJobExited(site.key)
                }
            }
        }

        fun markWedgedIfRunning() {
            if (started && !exited.get() && wedged.compareAndSet(false, true)) {
                onJobWedged(site.key)
                if (exited.get() && wedged.compareAndSet(true, false)) {
                    onWedgedJobExited(site.key)
                }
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
                val elapsedMs = if (startedAtNanos > 0L) {
                    max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos))
                } else {
                    1L
                }
                if (outcome == Outcome.RESULT || outcome == Outcome.EMPTY) {
                    com.poixtig.kino.core.KinoSearchAggregator.recordSiteOutcome(
                        site.key, elapsedMs, true, ""
                    )
                } else if (outcome == Outcome.TIMEOUT || outcome == Outcome.FAILED) {
                    com.poixtig.kino.core.KinoSearchAggregator.recordSiteOutcome(
                        site.key, elapsedMs, false, outcome.name
                    )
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
                com.poixtig.kino.core.KinoSearchAggregator.dispatchControl {
                    try {
                        pump()
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        fun cancel() {
            done.set(true)
            timeout?.cancel()
            future?.cancel(true)
            // Do not synchronously flag a site as wedged on user-initiated close(): an
            // interruptible HTTP or plugin worker needs a brief moment to unwind after
            // future.cancel(true), otherwise an immediate second search on the same page
            // falsely marks healthy sites BUSY.
            if (started && !exited.get() && !usesHttpPool(site)) {
                com.poixtig.kino.core.KinoSearchAggregator.scheduleDeadline(4500L) {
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

        @JvmField
        @Volatile
        var onLowMemoryHook: Runnable? = null

        private val WEDGED_SITES = ConcurrentHashMap<String, AtomicInteger>()
        private val WEDGED_AT_NANOS = ConcurrentHashMap<String, Long>()
        private val ERROR_COOLDOWN_UNTIL_NANOS = ConcurrentHashMap<String, Long>()
        private val CONSECUTIVE_ERRORS = ConcurrentHashMap<String, AtomicInteger>()
        private val ACTIVE_COORDINATORS = CopyOnWriteArraySet<SearchCoordinator>()
        private val WEDGED_SITE_TTL_NANOS = TimeUnit.SECONDS.toNanos(15)
        private val ERROR_COOLDOWN_TTL_NANOS = TimeUnit.SECONDS.toNanos(45)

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
            val isServerOrSpiderFault = error is ArrayIndexOutOfBoundsException ||
                error is IndexOutOfBoundsException ||
                msg.contains("HTTP 500") ||
                msg.contains("HTTP 502") ||
                msg.contains("HTTP 503") ||
                msg.contains("status 500")
            if (!isServerOrSpiderFault) return
            var counter = CONSECUTIVE_ERRORS[key]
            if (counter == null) {
                val created = AtomicInteger(0)
                counter = CONSECUTIVE_ERRORS.putIfAbsent(key, created) ?: created
            }
            val hits = counter.incrementAndGet()
            if (hits >= 2) {
                ERROR_COOLDOWN_UNTIL_NANOS[key] = System.nanoTime() + ERROR_COOLDOWN_TTL_NANOS
            }
        }

        private val NETWORK: ThreadPoolExecutor = ThreadPoolExecutor(
            6,
            6,
            30,
            TimeUnit.SECONDS,
            LinkedBlockingQueue()
        ) { r ->
            Thread(r, "movie-global-search").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

        // Host-managed HTTP requests can be cancelled. Keep them out of the pool
        // used by native plugins, which may ignore both interruption and timeouts.
        private val HTTP_NETWORK: ThreadPoolExecutor = ThreadPoolExecutor(
            HTTP_CONCURRENCY,
            HTTP_CONCURRENCY,
            30,
            TimeUnit.SECONDS,
            LinkedBlockingQueue()
        ) { r ->
            Thread(r, "movie-http-search").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }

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
                maxPoolThreads = com.poixtig.kino.core.KinoSearchDispatcher.clampMaxPoolThreads(cap, lowRam)
                syncPoolCapacityLocked()
            }
        }

        @JvmStatic
        fun computePoolCapacity(base: Int, wedged: Int, maxCap: Int): Int =
            com.poixtig.kino.core.KinoSearchDispatcher.computePoolCapacity(base, wedged, maxCap)

        @JvmStatic
        fun computeSessionTimeoutMs(
            sourceCount: Int,
            perSourceTimeoutMs: Long,
            pluginThreads: Int
        ): Long = com.poixtig.kino.core.KinoSearchDispatcher.computeSessionTimeoutMs(
            sourceCount, perSourceTimeoutMs, pluginThreads
        )

        @JvmStatic
        fun computeExhaustionGraceMs(requestMs: Long, sessionMs: Long): Long =
            com.poixtig.kino.core.KinoSearchDispatcher.computeExhaustionGraceMs(requestMs, sessionMs)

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
                    var counter = WEDGED_SITES[siteKey]
                    if (counter == null) {
                        val created = AtomicInteger()
                        val prev = WEDGED_SITES.putIfAbsent(siteKey, created)
                        counter = prev ?: created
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
                    val count = WEDGED_SITES[siteKey]
                    if (count != null && count.decrementAndGet() <= 0) {
                        WEDGED_SITES.remove(siteKey, count)
                        WEDGED_AT_NANOS.remove(siteKey)
                    }
                }
                syncPoolCapacityLocked()
            }
            if (ACTIVE_COORDINATORS.isNotEmpty()) {
                com.poixtig.kino.core.KinoSearchAggregator.dispatchControl {
                    for (coord in ACTIVE_COORDINATORS) {
                        try {
                            coord.pump()
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }

        @JvmStatic
        fun isSiteWedged(siteKey: String?): Boolean {
            if (siteKey.isNullOrEmpty()) return false
            val count = WEDGED_SITES[siteKey]
            if (count == null || count.get() <= 0) return false
            val since = WEDGED_AT_NANOS[siteKey]
            if (since != null && System.nanoTime() - since > WEDGED_SITE_TTL_NANOS) {
                synchronized(POOL_LOCK) {
                    val latest = WEDGED_SITES[siteKey]
                    val latestSince = WEDGED_AT_NANOS[siteKey]
                    if (latest != null
                        && latestSince != null
                        && System.nanoTime() - latestSince > WEDGED_SITE_TTL_NANOS
                    ) {
                        val expiredCount = max(0, latest.get())
                        WEDGED_SITES.remove(siteKey, latest)
                        WEDGED_AT_NANOS.remove(siteKey)
                        wedgedWorkers = max(0, wedgedWorkers - expiredCount)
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
            site.supported()
                || HttpT4Engine.eligible(site)
                || (site.api != null
                    && (site.api.startsWith("emby://account/")
                        || site.api.startsWith("alist://mount/")))
    }
}
