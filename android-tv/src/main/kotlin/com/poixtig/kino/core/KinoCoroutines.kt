// Copyright (C) 2026 Poixtig
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Structured Kotlin Coroutines dispatcher & lifecycle-safe scope bridge for Kino.
 * Replaces ad-hoc executor + UI-handler callback chains with cancellable structured concurrency.
 */
internal object KinoCoroutines {
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }

    @JvmField
    val appIoScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @JvmField
    val appMainScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + exceptionHandler)

    fun launchIo(block: suspend CoroutineScope.() -> Unit): Job =
        appIoScope.launch(block = block)

    suspend fun <T> onIo(block: suspend CoroutineScope.() -> T): T =
        withContext(Dispatchers.IO, block)

    suspend fun <T> onMain(block: suspend CoroutineScope.() -> T): T =
        withContext(Dispatchers.Main.immediate, block)
}
