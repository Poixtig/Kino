// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod.spider

/**
 * Compatibility alias for third-party spider JARs compiled against
 * `com.github.catvod.spider.Spider` instead of `com.github.catvod.crawler.Spider`.
 */
open class Spider : com.github.catvod.crawler.Spider()
