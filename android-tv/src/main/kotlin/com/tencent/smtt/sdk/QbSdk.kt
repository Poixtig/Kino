// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.sdk

import android.content.Context

/** Minimal X5 QbSdk compatibility shim returning false so dual-path spiders use native WebKit. */
object QbSdk {
    interface PreInitCallback {
        fun onCoreInitFinished()
        fun onViewInitFinished(isX5Core: Boolean)
    }

    interface TbsListener {
        fun onDownloadFinish(i: Int)
        fun onInstallFinish(i: Int)
        fun onDownloadProgress(i: Int)
    }

    @JvmStatic
    fun initX5Environment(context: Context?, cb: PreInitCallback?) {
        if (cb != null) {
            cb.onCoreInitFinished()
            cb.onViewInitFinished(false)
        }
    }

    @JvmStatic
    fun isTbsCoreInited(): Boolean = false

    @JvmStatic
    fun setCoreMinVersion(version: Int) {}

    @JvmStatic
    fun setDownloadWithoutWifi(value: Boolean) {}

    @JvmStatic
    fun setTbsListener(listener: TbsListener?) {}

    @JvmStatic
    fun getTbsVersion(context: Context?): Int = 0

    @JvmStatic
    fun reset(context: Context?) {}
}
