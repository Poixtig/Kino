// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

/**
 * High-level TV screen navigation contract implemented by [com.poixtig.kino.MainActivity].
 * Allows feature modules and Compose screens to trigger navigation without binding directly
 * to the God Activity class.
 */
interface KinoNavRouter {
    fun openSettingsScreen()

    fun openSearchScreen(initialQuery: String? = null)

    fun openHistoryScreen()

    fun openSourcePickerOrImport()

    fun openImportSourceDialog()

    fun refreshCurrentScreen()

    fun popBackScreen()
}
