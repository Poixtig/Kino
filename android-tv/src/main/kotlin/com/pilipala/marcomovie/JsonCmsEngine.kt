// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Only shipped engine. An unsupported SourceEngine is never selected silently. */
class JsonCmsEngine(private val site: Cms.Site) : SourceEngine {
    init {
        if (!site.supported()) throw IllegalArgumentException("Unsupported source type")
    }

    private fun detailAction(): String = if (site.type == 0) "videolist" else "detail"

    @Throws(Exception::class)
    override fun home(): String = Cms.fetch(Cms.query(site.api, "ac", "list"), site.headers)

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String = category(id, page, emptyMap())

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String {
        var url = Cms.query(site.api, "ac", detailAction(), "t", id ?: "", "pg", page.toString())
        if (filters != null) {
            for ((key, value) in filters) {
                // A remote filter schema cannot replace request routing/authentication.
                if (VideoFilters.allowedKey(key)) {
                    url = Cms.query(url, key, value)
                }
            }
        }
        return Cms.fetch(url, site.headers)
    }

    @Throws(Exception::class)
    override fun detail(id: String?): String =
        Cms.fetch(Cms.query(site.api, "ac", detailAction(), "ids", id ?: ""), site.headers)

    @Throws(Exception::class)
    override fun search(keyword: String?, page: Int): String =
        Cms.fetch(
            Cms.query(site.api, "ac", detailAction(), "wd", keyword ?: "", "pg", page.toString()),
            site.headers,
        )

    override fun requiresExternalRuntime(): Boolean = false
}
