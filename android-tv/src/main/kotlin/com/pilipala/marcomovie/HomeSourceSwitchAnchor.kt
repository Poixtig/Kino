// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/**
 * One-shot return context for catalog source switching on Android TV.
 *
 * Pure Kotlin so offline unit tests can verify A->B->C async race rejection, relative-viewport
 * scroll alignment, short-list clamping, and user-focus non-interruption without Android runtime.
 */
internal class HomeSourceSwitchAnchor(
    @JvmField val homeGeneration: Int,
    @JvmField val switchToken: Long,
    targetSiteKey: String?,
    focusTag: String?,
    @JvmField val anchorRelTopPx: Int,
    fallbackScrollY: Int,
) {
    @JvmField val targetSiteKey: String = targetSiteKey ?: ""
    @JvmField val focusTag: String =
        if (focusTag.isNullOrBlank()) "source-switcher" else focusTag.trim()
    @JvmField val fallbackScrollY: Int = maxOf(0, fallbackScrollY)
    @JvmField var userMovedFocus: Boolean = false
    @JvmField var consumed: Boolean = false

    fun matches(currentGeneration: Int, currentSwitchToken: Long, currentSiteKey: String?): Boolean =
        !consumed &&
            homeGeneration == currentGeneration &&
            switchToken == currentSwitchToken &&
            targetSiteKey == (currentSiteKey ?: "")

    fun canApplyFocus(
        currentGeneration: Int,
        currentSwitchToken: Long,
        currentSiteKey: String?,
        modalDialogOpen: Boolean,
    ): Boolean =
        !userMovedFocus &&
            !modalDialogOpen &&
            matches(currentGeneration, currentSwitchToken, currentSiteKey)

    fun markUserMovedFocus() {
        userMovedFocus = true
    }

    fun consume() {
        consumed = true
    }

    /**
     * Tracks ownership of [Prefs.LOADING_SITE] by `(siteKey, generation, requestId)` so
     * settings-only selections never arm the crash guard and late callbacks from a superseded site
     * never clear a newer site's active crash guard.
     */
    internal class LoadingGuardTracker {
        private var ownerSiteKey: String = ""
        private var ownerGeneration: Int = -1
        private var ownerRequestId: Long = -1L

        @Synchronized
        fun claim(siteKey: String?, generation: Int, requestId: Long) {
            ownerSiteKey = siteKey ?: ""
            ownerGeneration = generation
            ownerRequestId = requestId
        }

        @Synchronized
        fun isOwner(siteKey: String?, generation: Int, requestId: Long): Boolean {
            val key = siteKey ?: ""
            return ownerSiteKey.isNotEmpty() &&
                ownerSiteKey == key &&
                ownerGeneration == generation &&
                ownerRequestId == requestId
        }

        @Synchronized
        fun releaseIfOwner(siteKey: String?, generation: Int, requestId: Long): Boolean {
            if (!isOwner(siteKey, generation, requestId)) return false
            ownerSiteKey = ""
            ownerGeneration = -1
            ownerRequestId = -1L
            return true
        }

        @Synchronized
        fun releaseIfSiteMatches(siteKey: String?, generation: Int): Boolean {
            val key = siteKey ?: ""
            if (ownerSiteKey.isEmpty() || ownerSiteKey != key || ownerGeneration != generation) {
                return false
            }
            ownerSiteKey = ""
            ownerGeneration = -1
            ownerRequestId = -1L
            return true
        }

        @Synchronized
        fun reset() {
            ownerSiteKey = ""
            ownerGeneration = -1
            ownerRequestId = -1L
        }

        @Synchronized
        fun activeOwnerSiteKey(): String = ownerSiteKey
    }

    companion object {
        const val ACTION_DISMISS_ONLY = 0
        const val ACTION_IN_PLACE_HOME_SWITCH = 1
        const val ACTION_SETTINGS_COMMIT_STAY = 2
        const val ACTION_REBUILD_HOME_TOP = 3

        /** Decides how SourcePicker handles clicking an available site. */
        @JvmStatic
        fun decideSiteSelectionAction(
            previousSelectedKey: String?,
            clickedSiteKey: String?,
            openedFromRetainedHome: Boolean,
            currentIsHome: Boolean,
        ): Int {
            val prev = previousSelectedKey ?: ""
            val next = clickedSiteKey ?: ""
            if (prev == next) return ACTION_DISMISS_ONLY
            if (openedFromRetainedHome && currentIsHome) return ACTION_IN_PLACE_HOME_SWITCH
            if (!currentIsHome) return ACTION_SETTINGS_COMMIT_STAY
            return ACTION_REBUILD_HOME_TOP
        }

        /**
         * Computes the scrollY that places [anchorTopInContent] at [desiredRelTopPx] inside
         * the scroll viewport, clamped strictly to `[0, max(0, contentHeight - viewportHeight)]`.
         */
        @JvmStatic
        fun computeAlignedScrollY(
            anchorTopInContent: Int,
            desiredRelTopPx: Int,
            contentHeight: Int,
            viewportHeight: Int,
        ): Int {
            val maxScroll = maxOf(0, contentHeight - maxOf(0, viewportHeight))
            val desired = anchorTopInContent - desiredRelTopPx
            if (desired < 0) return 0
            return minOf(maxScroll, desired)
        }
    }
}
