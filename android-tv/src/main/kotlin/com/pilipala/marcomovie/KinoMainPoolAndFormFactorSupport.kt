// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Process
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bounded background thread-pool factory and device form-factor detection extracted from
 * [MainActivity].
 */
object KinoMainPoolAndFormFactorSupport {

    @JvmStatic
    fun boundedTvPool(maxThreads: Int, threadName: String): ThreadPoolExecutor {
        val pool = ThreadPoolExecutor(
            maxThreads,
            maxThreads,
            25L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            ThreadFactory { r ->
                val t = Thread(
                    {
                        try {
                            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                        } catch (_: Throwable) {
                        }
                        r.run()
                    },
                    threadName,
                )
                t.isDaemon = true
                t
            },
        )
        pool.allowCoreThreadTimeOut(true)
        return pool
    }

    @JvmStatic
    fun detectFormFactor(base: Context, widthPixels: Int, heightPixels: Int, densityDpi: Int): Int {
        val smallestDp = if (densityDpi > 0) {
            (min(widthPixels, heightPixels) * 160f / densityDpi).roundToInt()
        } else {
            360
        }
        try {
            val appInfo = base.packageManager.getApplicationInfo(
                base.packageName,
                PackageManager.GET_META_DATA,
            )
            val edition = appInfo?.metaData?.getString("com.pilipala.marcomovie.EDITION")
            if ("mobile" == edition) {
                return if (smallestDp >= 600) TvLayoutPolicy.FORM_TABLET else TvLayoutPolicy.FORM_PHONE
            }
            if ("tv" == edition) {
                return TvLayoutPolicy.FORM_TV
            }
        } catch (_: Exception) {
        }
        var tvMode = false
        try {
            val uiMode = base.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            tvMode = uiMode != null && uiMode.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        } catch (_: Exception) {
        }
        var hasTouch = false
        try {
            hasTouch = base.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        } catch (_: Exception) {
        }
        return TvLayoutPolicy.formFactor(tvMode, hasTouch, smallestDp)
    }
}
