// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONObject
import java.io.IOException

/** Stable host-side boundary. Implementations must return CMS-shaped JSON, never UI. */
interface SourceEngine {
    @Throws(Exception::class)
    fun home(): String

    @Throws(Exception::class)
    fun category(categoryId: String?, page: Int): String

    @Throws(Exception::class)
    fun category(categoryId: String?, page: Int, filters: Map<String, String>?): String {
        return category(categoryId, page)
    }

    @Throws(Exception::class)
    fun detail(videoId: String?): String

    @Throws(Exception::class)
    fun search(keyword: String?, page: Int): String

    fun requiresExternalRuntime(): Boolean

    @Throws(Exception::class)
    fun homeVideos(): String {
        return "{\"list\":[]}"
    }

    @Throws(Exception::class)
    fun liveContent(url: String?): String {
        throw IOException("此来源没有提供直播目录接口")
    }

    @Throws(Exception::class)
    fun player(flag: String?, id: String?): String {
        return JSONObject().put("parse", 0).put("url", id).toString()
    }

    @Throws(Exception::class)
    fun action(action: String?): String {
        throw IOException("此来源没有提供交互接口")
    }

    fun supportsCustomAction(): Boolean {
        return true
    }

    @Throws(Exception::class)
    fun detailAction(id: String?): String {
        return detail(id)
    }

    fun close() {}

    fun isClosed(): Boolean {
        return false
    }
}
