// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

/**
 * Health-aware fallback line selector.
 * Keeps MarcoMovie's 3-tier fallback safety rules while ranking candidates inside each tier
 * by live NetdiskFastRace latency and failure cooldown state.
 */
object NetdiskLineSelector {

    interface LineClassifier<T> {
        fun lineName(item: T): String
        fun hasEpisodes(item: T): Boolean
        fun cloudDriveFamily(name: String): String
        fun isGoProxy(name: String): Boolean
        fun isNetdisk(item: T): Boolean
    }

    @JvmStatic
    fun <T> rankFallbackLines(
        siteKey: String?,
        failedLine: T?,
        allLines: List<T>?,
        classifier: LineClassifier<T>,
    ): List<T> {
        if (allLines.isNullOrEmpty()) return emptyList()
        val failedName = if (failedLine != null) classifier.lineName(failedLine) else ""
        val failedFamily = if (failedName.isNotEmpty()) classifier.cloudDriveFamily(failedName) else ""

        val sameDriveNonGo = ArrayList<T>()
        val otherDirect = ArrayList<T>()
        val rest = ArrayList<T>()

        val startIdx = if (failedLine != null) allLines.indexOf(failedLine) else -1
        val n = allLines.size
        for (off in 0 until n) {
            val idx = if (startIdx >= 0) (startIdx + 1 + off) % n else off
            val cand = allLines[idx] ?: continue
            if (cand === failedLine || !classifier.hasEpisodes(cand)) continue
            val candName = classifier.lineName(cand)
            val candFamily = classifier.cloudDriveFamily(candName)
            when {
                failedFamily.isNotEmpty() &&
                    failedFamily == candFamily &&
                    !classifier.isGoProxy(candName) -> sameDriveNonGo.add(cand)
                !classifier.isNetdisk(cand) -> otherDirect.add(cand)
                else -> rest.add(cand)
            }
        }

        val comparator = Comparator<T> { a, b ->
            val nameA = classifier.lineName(a)
            val nameB = classifier.lineName(b)
            val coolA = NetdiskFastRace.isInCooldown(siteKey, nameA)
            val coolB = NetdiskFastRace.isInCooldown(siteKey, nameB)
            if (coolA != coolB) return@Comparator if (coolA) 1 else -1
            NetdiskFastRace.scoreLine(siteKey, nameA)
                .compareTo(NetdiskFastRace.scoreLine(siteKey, nameB))
        }

        sameDriveNonGo.sortWith(comparator)
        otherDirect.sortWith(comparator)
        rest.sortWith(comparator)

        return ArrayList<T>(sameDriveNonGo.size + otherDirect.size + rest.size).apply {
            addAll(sameDriveNonGo)
            addAll(otherDirect)
            addAll(rest)
        }
    }
}
