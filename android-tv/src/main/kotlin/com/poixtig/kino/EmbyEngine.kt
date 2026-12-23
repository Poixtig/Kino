// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.emby.EmbyAccounts
import com.poixtig.kino.emby.EmbyLibrary
import org.json.JSONArray
import org.json.JSONObject

internal class EmbyEngine @Throws(Exception::class) constructor(
    activity: MainActivity,
    site: Cms.Site,
) : SourceEngine {
    private val library: EmbyLibrary = EmbyAccounts.open(activity, site.api)

    @Throws(Exception::class)
    override fun home(): String = library.home().toString()

    @Throws(Exception::class)
    override fun homeVideos(): String = library.list("", "", 1).toString()

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String = library.list(id ?: "", "", page).toString()

    @Throws(Exception::class)
    override fun search(term: String?, page: Int): String = library.list("", term ?: "", page).toString()

    @Throws(Exception::class)
    override fun detail(id: String?): String = library.detail(id ?: "").toString()

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String = library.resolve(id ?: "", false).toString()

    override fun requiresExternalRuntime(): Boolean = false

    companion object {
        @JvmStatic
        fun connect(a: MainActivity) {
            EmbyAccounts.connect(a) { site ->
                SourceController.mergeOrSaveConfig(
                    a,
                    Cms.parseConfig(
                        JSONObject()
                            .put("sites", JSONArray().put(site))
                            .toString(),
                        "",
                    ),
                    "",
                    true,
                )
            }
        }
    }
}
