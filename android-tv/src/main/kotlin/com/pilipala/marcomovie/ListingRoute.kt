// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Pure navigation and crash-classification rules, kept free of Android types for JVM tests. */
internal object ListingRoute {
    /** Folder, source-action and cross-search cards open another page instead of a detail page. */
    @JvmStatic
    fun isRedirect(tag: String?, action: String?, id: String?): Boolean =
        "folder".equals(tag, ignoreCase = true) ||
            "action".equals(tag, ignoreCase = true) ||
            !action.isNullOrEmpty() ||
            (id != null && id.startsWith("msearch:"))

    /**
     * True only for a background thread whose failure stack contains source-extension frames. The
     * main thread and app-owned failures keep the normal system crash behavior.
     */
    @JvmStatic
    fun isPluginBackgroundCrash(thread: Thread?, error: Throwable?, mainThread: Thread?): Boolean {
        if (thread == null || error == null || thread === mainThread) return false
        return hasPluginFrame(error)
    }

    @JvmStatic
    fun hasPluginFrame(error: Throwable?): Boolean {
        if (error == null) return false
        var t: Throwable? = error
        var depth = 0
        while (t != null && depth < 16) {
            for (e in t.stackTrace) {
                val cls = e.className
                if (cls.startsWith("com.github.catvod.") ||
                    cls.startsWith("com.github.tvbox.") ||
                    cls.startsWith("com.fongmi.") ||
                    cls.startsWith("com.jar.") ||
                    cls.startsWith("com.wexfnw.")
                ) {
                    return true
                }
            }
            val cause = t.cause
            if (cause === t) break
            t = cause
            depth++
        }
        return false
    }
}
