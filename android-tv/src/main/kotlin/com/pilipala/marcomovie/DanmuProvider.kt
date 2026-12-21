// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.IOException
import java.util.ArrayList
import java.util.Arrays
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import kotlin.math.max

/**
 * Clean-room segmented danmu provider contract shared across Android runtime and pure-JVM offline
 * checks. Contains zero Android framework dependencies and zero hardcoded server addresses or keys.
 */
interface DanmuProvider {

    class CancellationToken {
        private val cancelled = AtomicBoolean(false)
        private val hooks = ArrayList<Runnable>()

        fun isCancelled(): Boolean = cancelled.get()

        fun cancel() {
            if (!cancelled.compareAndSet(false, true)) return
            val snapshot: List<Runnable>
            synchronized(hooks) {
                snapshot = ArrayList(hooks)
                hooks.clear()
            }
            for (hook in snapshot) {
                try {
                    hook.run()
                } catch (_: Throwable) {
                }
            }
        }

        fun onCancel(hook: Runnable?) {
            if (hook == null) return
            var runNow = false
            synchronized(hooks) {
                if (cancelled.get()) {
                    runNow = true
                } else {
                    hooks.add(hook)
                }
            }
            if (runNow) {
                try {
                    hook.run()
                } catch (_: Throwable) {
                }
            }
        }

        fun removeCancelHook(hook: Runnable?) {
            if (hook == null) return
            synchronized(hooks) {
                hooks.remove(hook)
            }
        }

        @Throws(IOException::class)
        fun throwIfCancelled() {
            if (cancelled.get()) {
                throw CancelledException("Danmu request cancelled")
            }
        }
    }

    class CancelledException(message: String?) : IOException(message)

    class HttpStatusException @JvmOverloads constructor(
        @JvmField val statusCode: Int,
        message: String?,
        retryAfterMs: Long = 0L
    ) : IOException(message) {
        @JvmField val retryAfterMs: Long = max(0L, retryAfterMs)
    }

    enum class FailureKind {
        NONE,
        NO_DATA,
        AUTH,
        RATE_LIMIT,
        SERVICE_ERROR,
        NETWORK_ERROR
    }

    class FailureInfo(
        kind: FailureKind?,
        @JvmField val httpStatus: Int,
        retryAfterMs: Long,
        shortReason: String?
    ) {
        @JvmField val kind: FailureKind = kind ?: FailureKind.NONE
        @JvmField val retryAfterMs: Long = max(0L, retryAfterMs)
        @JvmField val shortReason: String = shortReason ?: ""

        companion object {
            @JvmStatic
            fun classify(error: Throwable?): FailureInfo {
                if (error == null) {
                    return FailureInfo(FailureKind.NO_DATA, 0, 0L, "未匹配到本集弹幕")
                }
                if (error is HttpStatusException) {
                    val code = error.statusCode
                    if (code == 401 || code == 403) {
                        return FailureInfo(FailureKind.AUTH, code, 0L, "鉴权失败 (HTTP $code)")
                    }
                    if (code == 429) {
                        val sec = max(1L, (error.retryAfterMs + 999L) / 1000L)
                        val detail = if (error.retryAfterMs > 0L) {
                            "请求限流 (HTTP 429)，约 $sec 秒后重试"
                        } else {
                            "请求限流 (HTTP 429)，请稍后重试"
                        }
                        return FailureInfo(FailureKind.RATE_LIMIT, 429, error.retryAfterMs, detail)
                    }
                    return FailureInfo(FailureKind.SERVICE_ERROR, code, 0L, "服务异常 (HTTP $code)")
                }
                return FailureInfo(FailureKind.NETWORK_ERROR, 0, 0L, "网络连接失败")
            }

            @JvmStatic
            fun sanitizedDiagnostic(
                stage: String?,
                httpStatus: Int,
                anonRequestId: String?,
                count: Int
            ): String {
                val safeStage = stage ?: "unknown"
                val safeReq = anonRequestId ?: "-"
                return "stage=$safeStage http=$httpStatus req=$safeReq count=$count"
            }
        }
    }

    class MatchQuery @JvmOverloads constructor(
        title: String?,
        episodeTitle: String?,
        @JvmField val episodeIndex: Int,
        durationSec: Long,
        @JvmField val seasonNumber: Int = -1,
        @JvmField val isMovie: Boolean = false,
        boundAnimeId: String? = "",
        boundOrigin: String? = ""
    ) {
        @JvmField val title: String = title ?: ""
        @JvmField val episodeTitle: String = episodeTitle ?: ""
        @JvmField val durationSec: Long = max(0L, durationSec)
        @JvmField val boundAnimeId: String = boundAnimeId?.trim() ?: ""
        @JvmField val boundOrigin: String = boundOrigin?.trim() ?: ""
    }

    class Candidate(
        sourceOrigin: String?,
        animeId: String?,
        animeTitle: String?,
        boundEpisodeId: String?,
        episodeTitle: String?,
        @JvmField val confidence: Double
    ) {
        @JvmField val sourceOrigin: String = sourceOrigin ?: ""
        @JvmField val animeId: String = animeId ?: ""
        @JvmField val animeTitle: String = animeTitle ?: ""
        @JvmField val boundEpisodeId: String = boundEpisodeId ?: ""
        @JvmField val episodeTitle: String = episodeTitle ?: ""
    }

    class AnimeHit(
        sourceOrigin: String?,
        animeId: String?,
        animeTitle: String?,
        typeDescription: String?,
        episodeCount: Int
    ) {
        @JvmField val sourceOrigin: String = sourceOrigin ?: ""
        @JvmField val animeId: String = animeId ?: ""
        @JvmField val animeTitle: String = animeTitle ?: ""
        @JvmField val typeDescription: String = typeDescription ?: ""
        @JvmField val episodeCount: Int = max(0, episodeCount)
    }

    class SegmentDescriptor(
        @JvmField val startMs: Long,
        @JvmField val endMs: Long,
        segmentUrl: String?
    ) {
        @JvmField val segmentUrl: String = segmentUrl ?: ""
    }

    class EpisodeSession(
        boundEpisodeId: String?,
        @JvmField val segmented: Boolean,
        segments: List<SegmentDescriptor>?,
        preloadComments: List<DanmuItem>?
    ) {
        @JvmField val boundEpisodeId: String = boundEpisodeId ?: ""
        @JvmField val segments: List<SegmentDescriptor> =
            if (segments == null) Collections.emptyList()
            else Collections.unmodifiableList(ArrayList(segments))
        @JvmField val preloadComments: List<DanmuItem> =
            if (preloadComments == null) Collections.emptyList()
            else Collections.unmodifiableList(ArrayList(preloadComments))
    }

    class DanmuItem(
        id: String?,
        @JvmField val timeMs: Long,
        @JvmField val mode: Int,
        rgbColor: Int,
        text: String?
    ) {
        @JvmField val id: String = id ?: ""
        @JvmField val rgbColor: Int = rgbColor and 0xFFFFFF
        @JvmField val text: String = text ?: ""
    }

    /**
     * O(N) user block filter with strict whitelist recursive-descent static ReDoS rejection for
     * `re:` rules. Keeps validation semantics 100% identical to Dart `DanmuBlockFilter`.
     */
    class BlockFilter private constructor(
        private val plainLowerRules: Array<String>,
        private val regexRules: Array<Pattern>
    ) {
        private val evaluationCount = AtomicLong()

        class ValidationResult(
            @JvmField val valid: Boolean,
            error: String?
        ) {
            @JvmField val error: String = error ?: ""

            companion object {
                @JvmStatic fun ok(): ValidationResult = ValidationResult(true, "")
                @JvmStatic fun fail(reason: String?): ValidationResult = ValidationResult(false, reason)
            }
        }

        private class BranchStats(
            val unboundedQuants: Int,
            val detUnboundedQuants: Int,
            val totalUnboundedQuants: Int,
            val varQuants: Int,
            val altGroups: Int,
            val choices: Int,
            val maxExpandedLen: Int,
            val work: Int
        )

        private class QuantStats(
            val unbounded: Int,
            val varQuant: Int,
            val choices: Int,
            val maxLen: Int,
            val lazy: Boolean
        ) {
            companion object {
                val NONE = QuantStats(0, 0, 1, 1, false)
            }
        }

        private class AtomInfo(
            val kind: Int,
            val literalCode: Int,
            val asciiMask: IntArray?,
            val isDot: Boolean
        ) {
            fun isDisjointFromLiteral(sepCode: Int): Boolean {
                return when (kind) {
                    KIND_LITERAL -> {
                        if (literalCode >= 128 &&
                            sepCode >= 128 &&
                            !isCaselessCjk(literalCode) &&
                            !isCaselessCjk(sepCode)
                        ) {
                            false
                        } else {
                            foldAsciiLower(literalCode) != foldAsciiLower(sepCode)
                        }
                    }
                    KIND_DIGIT -> sepCode < '0'.code || sepCode > '9'.code
                    KIND_SPACE -> !isRegexWhitespace(sepCode)
                    KIND_WORD -> !(
                        (sepCode in '0'.code..'9'.code) ||
                            (sepCode in 'A'.code..'Z'.code) ||
                            (sepCode in 'a'.code..'z'.code) ||
                            sepCode == '_'.code
                        )
                    KIND_ASCII_CLASS -> {
                        if (sepCode < 0 || sepCode >= 128) return true
                        val mask = asciiMask ?: return false
                        val folded = foldAsciiLower(sepCode)
                        val matchRaw = (mask[sepCode ushr 5] and (1 shl (sepCode and 31))) != 0
                        val matchFold = (mask[folded ushr 5] and (1 shl (folded and 31))) != 0
                        !matchRaw && !matchFold
                    }
                    else -> false
                }
            }

            companion object {
                const val KIND_OTHER = 0
                const val KIND_LITERAL = 1
                const val KIND_DIGIT = 2
                const val KIND_SPACE = 3
                const val KIND_WORD = 4
                const val KIND_ASCII_CLASS = 5

                val OTHER = AtomInfo(KIND_OTHER, -1, null, false)
                val DOT = AtomInfo(KIND_OTHER, -1, null, true)
                val DIGIT = AtomInfo(KIND_DIGIT, -1, null, false)
                val SPACE = AtomInfo(KIND_SPACE, -1, null, false)
                val WORD = AtomInfo(KIND_WORD, -1, null, false)

                fun literal(code: Int): AtomInfo = AtomInfo(KIND_LITERAL, code, null, false)
                fun asciiClass(mask: IntArray): AtomInfo = AtomInfo(KIND_ASCII_CLASS, -1, mask, false)

                fun isCaselessCjk(ch: Int): Boolean {
                    return (ch in 0x4E00..0x9FFF) ||
                        (ch in 0x3400..0x4DBF) ||
                        (ch in 0x3040..0x30FF)
                }

                private fun foldAsciiLower(ch: Int): Int {
                    return if (ch in 'A'.code..'Z'.code) ch + 32 else ch
                }

                private fun isRegexWhitespace(ch: Int): Boolean {
                    return ch == ' '.code ||
                        ch == '\t'.code ||
                        ch == '\n'.code ||
                        ch == '\r'.code ||
                        ch == '\u000C'.code ||
                        ch == 0x0B ||
                        ch == 0x00A0 ||
                        ch == 0x1680 ||
                        (ch in 0x2000..0x200A) ||
                        ch == 0x2028 ||
                        ch == 0x2029 ||
                        ch == 0x202F ||
                        ch == 0x205F ||
                        ch == 0x3000 ||
                        ch == 0xFEFF
                }
            }
        }

        private class SafeRegexValidator(private val expr: String) {
            private val len = expr.length
            private var pos = 0
            private var wildcardCount = 0
            private var groupDepth = 0
            private var error: String? = null

            fun validate(): ValidationResult {
                for (i in 0 until len) {
                    if (isSurrogateCodeUnit(expr[i].code)) {
                        return ValidationResult.fail("正则表达式不支持代理项或扩展平面字符")
                    }
                }
                val root = parseAlternation(true)
                error?.let { return ValidationResult.fail(it) }
                if (pos != len) {
                    return ValidationResult.fail("正则表达式包含多余的闭合括号")
                }
                if (root == null || root.choices > MAX_TOTAL_CHOICES) {
                    return ValidationResult.fail("正则表达式总回溯分支复杂度过高")
                }
                if (root.totalUnboundedQuants > MAX_TOTAL_UNBOUNDED) {
                    return ValidationResult.fail("正则表达式无界量词总数超过安全上限")
                }
                if (root.work > MAX_TOTAL_WORK) {
                    return ValidationResult.fail("正则表达式总回溯工作量超过安全上限")
                }
                return ValidationResult.ok()
            }

            private fun fail(reason: String) {
                if (error == null) error = reason
            }

            private fun peekUnquantifiedLiteralCode(): Int {
                if (pos >= len) return -1
                val c = expr[pos]
                if (c == '|' || c == ')' || c == '(' || c == '[' || c == ']' || c == '{' || c == '}' ||
                    c == '*' || c == '+' || c == '?' || c == '^' || c == '$' || c == '.'
                ) {
                    return -1
                }
                val code: Int
                val afterPos: Int
                if (c == '\\') {
                    if (pos + 1 >= len) return -1
                    val next = expr[pos + 1]
                    when {
                        next == 't' -> {
                            code = '\t'.code
                            afterPos = pos + 2
                        }
                        next == 'n' -> {
                            code = '\n'.code
                            afterPos = pos + 2
                        }
                        next == 'r' -> {
                            code = '\r'.code
                            afterPos = pos + 2
                        }
                        next == 'f' -> {
                            code = '\u000C'.code
                            afterPos = pos + 2
                        }
                        isAsciiPunctuation(next) -> {
                            code = next.code
                            afterPos = pos + 2
                        }
                        else -> return -1
                    }
                } else {
                    code = c.code
                    afterPos = pos + 1
                }
                if (afterPos < len && isQuantStart(expr[afterPos])) {
                    return -1
                }
                return code
            }

            private fun parseAlternation(isTopLevel: Boolean): BranchStats? {
                val first = parseBranch() ?: return null
                if (error != null) return null
                var maxUnbounded = first.unboundedQuants
                var maxDetUnbounded = first.detUnboundedQuants
                var sumTotalUnbounded = first.totalUnboundedQuants
                var maxVar = first.varQuants
                var maxAltGroups = first.altGroups
                var sumChoices = first.choices
                var maxExpandedLen = first.maxExpandedLen
                var sumWork = first.work
                var sumBoundedWork =
                    if (first.totalUnboundedQuants == 0 && first.choices > 1) first.work else 0
                var branchCount = 1
                if (isTopLevel) {
                    if (!checkTopLevelTotals(sumChoices, sumTotalUnbounded, sumBoundedWork, sumWork)) {
                        return null
                    }
                }
                while (pos < len && expr[pos] == '|') {
                    pos++
                    val next = parseBranch() ?: return null
                    if (error != null) return null
                    branchCount++
                    if (next.unboundedQuants > maxUnbounded) maxUnbounded = next.unboundedQuants
                    if (next.detUnboundedQuants > maxDetUnbounded) maxDetUnbounded = next.detUnboundedQuants
                    sumTotalUnbounded = satAdd(sumTotalUnbounded, next.totalUnboundedQuants)
                    if (next.varQuants > maxVar) maxVar = next.varQuants
                    if (next.altGroups > maxAltGroups) maxAltGroups = next.altGroups
                    if (next.maxExpandedLen > maxExpandedLen) maxExpandedLen = next.maxExpandedLen
                    sumChoices = satAdd(sumChoices, next.choices)
                    sumWork = satAdd(sumWork, next.work)
                    if (next.totalUnboundedQuants == 0 && next.choices > 1) {
                        sumBoundedWork = satAdd(sumBoundedWork, next.work)
                    }
                    if (isTopLevel) {
                        if (!checkTopLevelTotals(sumChoices, sumTotalUnbounded, sumBoundedWork, sumWork)) {
                            return null
                        }
                    }
                }
                val reportedAltGroups = if (!isTopLevel && branchCount > 1) maxAltGroups + 1 else maxAltGroups
                return BranchStats(
                    maxUnbounded,
                    maxDetUnbounded,
                    sumTotalUnbounded,
                    maxVar,
                    reportedAltGroups,
                    sumChoices,
                    maxExpandedLen,
                    sumWork
                )
            }

            private fun checkTopLevelTotals(
                sumChoices: Int,
                sumTotalUnbounded: Int,
                sumBoundedWork: Int,
                sumWork: Int
            ): Boolean {
                if (sumChoices > MAX_TOTAL_CHOICES) {
                    fail("正则表达式总回溯分支复杂度过高")
                    return false
                }
                if (sumTotalUnbounded > MAX_TOTAL_UNBOUNDED) {
                    fail("正则表达式无界量词总数超过安全上限")
                    return false
                }
                if (sumBoundedWork > MAX_TOTAL_BOUNDED_WORK) {
                    fail("正则表达式总回溯工作量超过安全上限")
                    return false
                }
                if (sumWork > MAX_TOTAL_WORK) {
                    fail("正则表达式总回溯工作量超过安全上限")
                    return false
                }
                return true
            }

            private fun parseBranch(): BranchStats? {
                var unbounded = 0
                var detUnbounded = 0
                var totalUnbounded = 0
                var varQuants = 0
                var altGroups = 0
                var choices = 1
                var maxExpandedLen = 0
                var work = 0
                var atomCount = 0
                var postUnboundedLiterals = 0
                var postUnboundedNonLiteral = 0
                val postUnboundedLitCodes = IntArray(MAX_POST_UNBOUNDED_LITERALS)
                var postUnboundedLitCount = 0

                while (pos < len) {
                    val ch = expr[pos]
                    if (ch == '|' || ch == ')') break
                    atomCount++

                    if (ch == '(') {
                        pos++
                        if (pos < len && expr[pos] == '?') {
                            if (pos + 1 < len && expr[pos + 1] == ':') {
                                pos += 2
                            } else if (pos + 1 < len) {
                                val m = expr[pos + 1]
                                when {
                                    m == '<' -> fail("禁止使用正则后行断言")
                                    m == '-' || m in 'a'..'z' || m in 'A'..'Z' -> fail("禁止使用正则内联修饰符")
                                    m == '=' || m == '!' -> fail("禁止使用正则环视断言")
                                    else -> fail("禁止使用不受支持的正则扩展分组")
                                }
                                return null
                            } else {
                                fail("正则表达式语法错误: 未闭合分组")
                                return null
                            }
                        }
                        groupDepth++
                        if (groupDepth > MAX_GROUP_DEPTH) {
                            fail("正则分组嵌套层数超过上限")
                            return null
                        }
                        val inner = parseAlternation(false) ?: return null
                        if (error != null) return null
                        groupDepth--
                        if (pos >= len || expr[pos] != ')') {
                            fail("正则表达式语法错误: 未闭合括号")
                            return null
                        }
                        pos++
                        if (pos < len && isQuantStart(expr[pos])) {
                            fail("禁止闭合括号后紧跟量词以防回溯风险")
                            return null
                        }
                        if (unbounded > 0) {
                            postUnboundedNonLiteral = satAdd(postUnboundedNonLiteral, inner.maxExpandedLen)
                            if (postUnboundedNonLiteral > MAX_POST_UNBOUNDED_NON_LITERAL) {
                                fail("正则表达式无界量词后的非字面后缀超过安全上限")
                                return null
                            }
                        }
                        work = satAdd(work, satMul(choices, inner.work))
                        unbounded += inner.unboundedQuants
                        detUnbounded += inner.detUnboundedQuants
                        totalUnbounded += inner.totalUnboundedQuants
                        varQuants += inner.varQuants
                        altGroups += inner.altGroups
                        choices = satMul(choices, inner.choices)
                        maxExpandedLen = satAdd(maxExpandedLen, inner.maxExpandedLen)
                        if (!checkBranchBudget(
                                unbounded,
                                detUnbounded,
                                totalUnbounded,
                                varQuants,
                                altGroups,
                                choices,
                                maxExpandedLen,
                                work
                            )
                        ) {
                            return null
                        }
                        continue
                    }

                    if (isQuantStart(ch)) {
                        fail("量词缺少前置匹配项")
                        return null
                    }
                    if (ch == '}' || ch == ']') {
                        fail("正则表达式包含未转义的闭合符号")
                        return null
                    }
                    if (ch == '^' || ch == '$') {
                        pos++
                        if (pos < len && isQuantStart(expr[pos])) {
                            fail("禁止对零宽断言使用量词")
                            return null
                        }
                        continue
                    }

                    val atom: AtomInfo
                    when (ch) {
                        '[' -> {
                            atom = parseCharClass() ?: return null
                            if (error != null) return null
                        }
                        '\\' -> {
                            val escaped = parseOutsideEscape()
                            if (error != null) return null
                            if (escaped == null) {
                                if (pos < len && isQuantStart(expr[pos])) {
                                    fail("禁止对零宽断言使用量词")
                                    return null
                                }
                                continue
                            }
                            atom = escaped
                        }
                        '.' -> {
                            pos++
                            atom = AtomInfo.DOT
                        }
                        else -> {
                            pos++
                            atom = AtomInfo.literal(ch.code)
                        }
                    }

                    val q = parseQuantifier(atom.isDot) ?: return null
                    if (error != null) return null

                    val isUnquantifiedLiteral =
                        atom.kind == AtomInfo.KIND_LITERAL &&
                            q.unbounded == 0 &&
                            q.varQuant == 0 &&
                            q.maxLen == 1

                    if (q.unbounded > 0) {
                        val nextLit = if (q.lazy) -1 else peekUnquantifiedLiteralCode()
                        val deterministic = nextLit >= 0 && atom.isDisjointFromLiteral(nextLit)
                        work = satAdd(work, satMul(choices, UNBOUNDED_CHOICE_COST))
                        totalUnbounded += 1
                        varQuants += 1
                        maxExpandedLen = satAdd(maxExpandedLen, q.maxLen)
                        if (deterministic) {
                            detUnbounded += 1
                        } else {
                            unbounded += 1
                            choices = satMul(choices, q.choices)
                        }
                    } else if (q.varQuant > 0) {
                        if (unbounded > 0) {
                            postUnboundedNonLiteral = satAdd(postUnboundedNonLiteral, q.maxLen)
                            if (postUnboundedNonLiteral > MAX_POST_UNBOUNDED_NON_LITERAL) {
                                fail("正则表达式无界量词后的非字面后缀超过安全上限")
                                return null
                            }
                        }
                        work = satAdd(work, satMul(choices, satMul(q.choices, q.maxLen)))
                        varQuants += 1
                        choices = satMul(choices, q.choices)
                        maxExpandedLen = satAdd(maxExpandedLen, q.maxLen)
                    } else if (unbounded > 0 && isUnquantifiedLiteral) {
                        postUnboundedLiterals++
                        if (postUnboundedLiterals > MAX_POST_UNBOUNDED_LITERALS) {
                            fail("正则表达式无界量词后的字面后缀超过安全上限")
                            return null
                        }
                        val folded = if (atom.literalCode >= 128 && !AtomInfo.isCaselessCjk(atom.literalCode)) {
                            0xFFFD
                        } else {
                            foldAsciiLower(atom.literalCode)
                        }
                        var sameCount = 1
                        for (k in 0 until postUnboundedLitCount) {
                            if (postUnboundedLitCodes[k] == folded) sameCount++
                        }
                        if (sameCount > MAX_POST_UNBOUNDED_SAME_CHAR) {
                            fail("正则表达式无界量词后的重复字符后缀超过安全上限")
                            return null
                        }
                        postUnboundedLitCodes[postUnboundedLitCount++] = folded
                        val litCost = (choices + 3) / 4
                        work = satAdd(work, litCost)
                        maxExpandedLen = satAdd(maxExpandedLen, 1)
                    } else {
                        if (unbounded > 0) {
                            postUnboundedNonLiteral = satAdd(postUnboundedNonLiteral, q.maxLen)
                            if (postUnboundedNonLiteral > MAX_POST_UNBOUNDED_NON_LITERAL) {
                                fail("正则表达式无界量词后的非字面后缀超过安全上限")
                                return null
                            }
                        }
                        work = satAdd(work, satMul(choices, q.maxLen))
                        maxExpandedLen = satAdd(maxExpandedLen, q.maxLen)
                    }

                    if (!checkBranchBudget(
                            unbounded,
                            detUnbounded,
                            totalUnbounded,
                            varQuants,
                            altGroups,
                            choices,
                            maxExpandedLen,
                            work
                        )
                    ) {
                        return null
                    }
                }

                if (atomCount == 0) {
                    fail("正则表达式禁止空分支或空分组")
                    return null
                }
                return BranchStats(
                    unbounded,
                    detUnbounded,
                    totalUnbounded,
                    varQuants,
                    altGroups,
                    choices,
                    maxExpandedLen,
                    work
                )
            }

            private fun checkBranchBudget(
                unbounded: Int,
                detUnbounded: Int,
                totalUnbounded: Int,
                varQuants: Int,
                altGroups: Int,
                choices: Int,
                maxExpandedLen: Int,
                work: Int
            ): Boolean {
                if (unbounded > MAX_UNBOUNDED_PER_BRANCH) {
                    fail("禁止同分支内组合多个无界量词以防回溯风险")
                    return false
                }
                if (detUnbounded > MAX_DET_UNBOUNDED_PER_BRANCH) {
                    fail("禁止同分支内组合多个无界量词以防回溯风险")
                    return false
                }
                if (totalUnbounded > MAX_TOTAL_UNBOUNDED) {
                    fail("正则表达式无界量词总数超过安全上限")
                    return false
                }
                if (varQuants > MAX_VAR_QUANTS_PER_BRANCH) {
                    fail("禁止同分支内组合过多可变长量词以防回溯风险")
                    return false
                }
                if (altGroups > MAX_ALT_GROUPS_PER_BRANCH) {
                    fail("禁止同分支内串联过多交替分组以防回溯风险")
                    return false
                }
                val lenLimit = if (varQuants > 0 || altGroups > 0) MAX_BRANCH_EXPANDED_LEN else MAX_REGEX_LENGTH
                if (maxExpandedLen > lenLimit) {
                    fail("正则表达式分支展开长度超过安全上限")
                    return false
                }
                val choiceLimit = if (unbounded == 0) MAX_BOUNDED_BRANCH_CHOICES else MAX_BRANCH_CHOICES
                if (choices > choiceLimit) {
                    fail("正则表达式回溯复杂度过高")
                    return false
                }
                val workLimit = when {
                    totalUnbounded > 0 -> MAX_BRANCH_WORK
                    choices == 1 -> MAX_REGEX_LENGTH
                    else -> MAX_BOUNDED_BRANCH_WORK
                }
                if (work > workLimit) {
                    fail("正则表达式回溯工作量超过安全上限")
                    return false
                }
                return true
            }

            private fun parseQuantifier(isDot: Boolean): QuantStats? {
                if (pos >= len) return QuantStats.NONE
                val q = expr[pos]
                if (q == '*' || q == '+') {
                    pos++
                    if (isDot) {
                        wildcardCount++
                        if (wildcardCount > MAX_WILDCARDS) {
                            fail("通配符 .* / .+ 超过 3 次上限")
                            return null
                        }
                    }
                    var lazy = false
                    if (pos < len && expr[pos] == '?') {
                        pos++
                        lazy = true
                    }
                    if (pos < len && isQuantStart(expr[pos])) {
                        fail("禁止堆叠或占有型量词")
                        return null
                    }
                    return QuantStats(1, 1, UNBOUNDED_CHOICE_COST, 1, lazy)
                }
                if (q == '?') {
                    pos++
                    if (pos < len && isQuantStart(expr[pos])) {
                        fail("禁止堆叠或占有型量词")
                        return null
                    }
                    return QuantStats(0, 1, 2, 1, false)
                }
                if (q == '{') {
                    pos++
                    val minVal = parseBoundedInt()
                    if (error != null) return null
                    if (pos >= len) {
                        fail("正则表达式量词花括号未闭合")
                        return null
                    }
                    val sep = expr[pos]
                    if (sep == '}') {
                        pos++
                        if (minVal == 0) {
                            fail("禁止使用零次量词")
                            return null
                        }
                        if (pos < len && isQuantStart(expr[pos])) {
                            fail("禁止堆叠或占有型量词")
                            return null
                        }
                        return QuantStats(0, 0, 1, minVal, false)
                    }
                    if (sep == ',') {
                        pos++
                        if (pos < len && expr[pos] == '}') {
                            pos++
                            if (isDot) {
                                wildcardCount++
                                if (wildcardCount > MAX_WILDCARDS) {
                                    fail("通配符 .* / .+ 超过 3 次上限")
                                    return null
                                }
                            }
                            var lazy = false
                            if (pos < len && expr[pos] == '?') {
                                pos++
                                lazy = true
                            }
                            if (pos < len && isQuantStart(expr[pos])) {
                                fail("禁止堆叠或占有型量词")
                                return null
                            }
                            return QuantStats(1, 1, UNBOUNDED_CHOICE_COST, max(1, minVal), lazy)
                        }
                        val maxVal = parseBoundedInt()
                        if (error != null) return null
                        if (pos >= len || expr[pos] != '}') {
                            fail("正则表达式量词花括号格式无效")
                            return null
                        }
                        pos++
                        if (maxVal < minVal) {
                            fail("正则表达式量词上限小于下限")
                            return null
                        }
                        if (maxVal == 0) {
                            fail("禁止使用零次量词")
                            return null
                        }
                        if (maxVal == minVal) {
                            if (pos < len && isQuantStart(expr[pos])) {
                                fail("禁止堆叠或占有型量词")
                                return null
                            }
                            return QuantStats(0, 0, 1, maxVal, false)
                        }
                        var lazy = false
                        if (pos < len && expr[pos] == '?') {
                            pos++
                            lazy = true
                        }
                        if (pos < len && isQuantStart(expr[pos])) {
                            fail("禁止堆叠或占有型量词")
                            return null
                        }
                        return QuantStats(0, 1, maxVal - minVal + 1, maxVal, lazy)
                    }
                    fail("正则表达式量词花括号格式无效")
                    return null
                }
                return QuantStats.NONE
            }

            private fun parseBoundedInt(): Int {
                val start = pos
                var value = 0
                while (pos < len) {
                    val d = expr[pos]
                    if (d < '0' || d > '9') break
                    value = value * 10 + (d - '0')
                    if (value > MAX_QUANTIFIER_BOUND) {
                        fail("正则表达式量词数值超过 20 上限")
                        return -1
                    }
                    pos++
                }
                if (pos == start) {
                    fail("正则表达式量词花括号缺少数字")
                    return -1
                }
                return value
            }

            private fun parseOutsideEscape(): AtomInfo? {
                pos++ // consume '\'
                if (pos >= len) {
                    fail("正则表达式以未闭合转义符结尾")
                    return null
                }
                val next = expr[pos]
                if (next in '1'..'9' || next == 'k') {
                    fail("禁止使用正则反向引用")
                    return null
                }
                if (next == 'b' || next == 'B') {
                    pos++
                    return null
                }
                if (next == 'd') {
                    pos++
                    return AtomInfo.DIGIT
                }
                if (next == 's') {
                    pos++
                    return AtomInfo.SPACE
                }
                if (next == 'w') {
                    pos++
                    return AtomInfo.WORD
                }
                if (next == 'D' || next == 'W' || next == 'S') {
                    pos++
                    return AtomInfo.OTHER
                }
                if (next == 't') {
                    pos++
                    return AtomInfo.literal('\t'.code)
                }
                if (next == 'n') {
                    pos++
                    return AtomInfo.literal('\n'.code)
                }
                if (next == 'r') {
                    pos++
                    return AtomInfo.literal('\r'.code)
                }
                if (next == 'f') {
                    pos++
                    return AtomInfo.literal('\u000C'.code)
                }
                if (next == 'x') {
                    pos++
                    val code = parseFixedHexEscape(2)
                    return if (error != null) null else AtomInfo.literal(code)
                }
                if (next == 'u') {
                    pos++
                    val code = parseFixedHexEscape(4)
                    return if (error != null) null else AtomInfo.literal(code)
                }
                if (isAsciiPunctuation(next)) {
                    pos++
                    return AtomInfo.literal(next.code)
                }
                fail("禁止使用不受支持的正则转义序列")
                return null
            }

            private fun parseFixedHexEscape(digits: Int): Int {
                if (pos + digits > len) {
                    fail("正则十六进制转义位数不足")
                    return -1
                }
                var value = 0
                for (i in 0 until digits) {
                    val h = expr[pos + i]
                    if (!isHexDigit(h)) {
                        fail("正则十六进制转义格式无效")
                        return -1
                    }
                    val nibble = when {
                        h <= '9' -> h - '0'
                        h <= 'F' -> h - 'A' + 10
                        else -> h - 'a' + 10
                    }
                    value = (value shl 4) or nibble
                }
                pos += digits
                if (digits == 4 && isSurrogateCodeUnit(value)) {
                    fail("正则表达式不支持代理项或扩展平面字符")
                    return -1
                }
                return value
            }

            private fun parseCharClass(): AtomInfo? {
                pos++ // consume '['
                var negated = false
                if (pos < len && expr[pos] == '^') {
                    pos++
                    negated = true
                }
                var itemCount = 0
                var prevWasSingleChar = false
                var prevCharCode = -1
                var pendingRange = false
                var trackAsciiMask = !negated
                val asciiMask = if (trackAsciiMask) IntArray(4) else null

                while (pos < len && expr[pos] != ']') {
                    val c = expr[pos]
                    if (c == '[') {
                        fail("禁止在字符类中使用未转义的 [")
                        return null
                    }
                    if (c == '&' && pos + 1 < len && expr[pos + 1] == '&') {
                        fail("禁止在字符类中使用交集语法")
                        return null
                    }
                    if (c == '-' && !pendingRange && itemCount > 0 && pos + 1 < len && expr[pos + 1] != ']') {
                        if (!prevWasSingleChar) {
                            fail("字符类范围不能以简写字符类作为起点")
                            return null
                        }
                        pos++
                        pendingRange = true
                        continue
                    }

                    val isSingleChar: Boolean
                    val charCode: Int
                    if (c == '\\') {
                        pos++
                        if (pos >= len) {
                            fail("正则表达式以未闭合转义符结尾")
                            return null
                        }
                        val next = expr[pos]
                        when {
                            next == 'd' || next == 'D' || next == 'w' || next == 'W' || next == 's' || next == 'S' -> {
                                pos++
                                isSingleChar = false
                                charCode = -1
                                trackAsciiMask = false
                            }
                            next == 't' -> {
                                pos++
                                isSingleChar = true
                                charCode = '\t'.code
                            }
                            next == 'n' -> {
                                pos++
                                isSingleChar = true
                                charCode = '\n'.code
                            }
                            next == 'r' -> {
                                pos++
                                isSingleChar = true
                                charCode = '\r'.code
                            }
                            next == 'f' -> {
                                pos++
                                isSingleChar = true
                                charCode = '\u000C'.code
                            }
                            next == 'x' -> {
                                pos++
                                charCode = parseFixedHexEscape(2)
                                if (error != null) return null
                                isSingleChar = true
                            }
                            next == 'u' -> {
                                pos++
                                charCode = parseFixedHexEscape(4)
                                if (error != null) return null
                                isSingleChar = true
                            }
                            isAsciiPunctuation(next) -> {
                                pos++
                                isSingleChar = true
                                charCode = next.code
                            }
                            else -> {
                                fail("禁止在字符类中使用不受支持的转义序列")
                                return null
                            }
                        }
                    } else {
                        pos++
                        isSingleChar = true
                        charCode = c.code
                    }

                    if (pendingRange) {
                        if (!isSingleChar) {
                            fail("字符类范围不能以简写字符类作为终点")
                            return null
                        }
                        if (charCode < prevCharCode) {
                            fail("字符类范围起点大于终点")
                            return null
                        }
                        if (trackAsciiMask && asciiMask != null) {
                            if (prevCharCode >= 0 && charCode < 128) {
                                for (k in prevCharCode..charCode) {
                                    setAsciiMaskBit(asciiMask, k)
                                }
                            } else {
                                trackAsciiMask = false
                            }
                        }
                        pendingRange = false
                        prevWasSingleChar = false
                    } else {
                        if (trackAsciiMask && isSingleChar && asciiMask != null) {
                            if (charCode in 0..127) {
                                setAsciiMaskBit(asciiMask, charCode)
                            } else {
                                trackAsciiMask = false
                            }
                        }
                        prevWasSingleChar = isSingleChar
                        prevCharCode = charCode
                    }
                    itemCount++
                }

                if (pos >= len || expr[pos] != ']') {
                    fail("字符类未闭合")
                    return null
                }
                pos++ // consume ']'
                if (itemCount == 0) {
                    fail("字符类不能为空")
                    return null
                }
                return if (trackAsciiMask && asciiMask != null) AtomInfo.asciiClass(asciiMask) else AtomInfo.OTHER
            }

            companion object {
                private fun isSurrogateCodeUnit(codeUnit: Int): Boolean = codeUnit in 0xD800..0xDFFF

                private fun satAdd(a: Int, b: Int): Int {
                    val s = a.toLong() + b.toLong()
                    return if (s >= WORK_CAP) WORK_CAP else s.toInt()
                }

                private fun satMul(a: Int, b: Int): Int {
                    val p = a.toLong() * b.toLong()
                    return if (p >= WORK_CAP) WORK_CAP else p.toInt()
                }

                private fun isQuantStart(ch: Char): Boolean = ch == '*' || ch == '+' || ch == '?' || ch == '{'

                private fun isHexDigit(ch: Char): Boolean =
                    ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'

                private fun isAsciiPunctuation(ch: Char): Boolean {
                    if (ch.code < 0x21 || ch.code > 0x7E) return false
                    if (ch in '0'..'9') return false
                    if (ch in 'a'..'z') return false
                    if (ch in 'A'..'Z') return false
                    return ch != '_'
                }

                private fun foldAsciiLower(ch: Int): Int = if (ch in 'A'.code..'Z'.code) ch + 32 else ch

                private fun setAsciiMaskBit(mask: IntArray, code: Int) {
                    if (code in 0..127) {
                        mask[code ushr 5] = mask[code ushr 5] or (1 shl (code and 31))
                        val folded = foldAsciiLower(code)
                        mask[folded ushr 5] = mask[folded ushr 5] or (1 shl (folded and 31))
                    }
                }
            }
        }

        fun isEmpty(): Boolean = plainLowerRules.isEmpty() && regexRules.isEmpty()

        fun ruleCount(): Int = plainLowerRules.size + regexRules.size

        fun isBlocked(text: String?): Boolean {
            if (text.isNullOrEmpty() || isEmpty()) return false
            evaluationCount.incrementAndGet()
            if (plainLowerRules.isNotEmpty()) {
                val lower = text.lowercase(Locale.ROOT)
                for (rule in plainLowerRules) {
                    if (lower.contains(rule)) return true
                }
            }
            for (regex in regexRules) {
                if (regex.matcher(text).find()) return true
            }
            return false
        }

        /** Total number of non-empty candidate texts evaluated against active rules. */
        fun getEvaluationCount(): Long = evaluationCount.get()

        /** Structural equality of compiled rules to skip redundant window re-filtering. */
        fun sameRules(other: BlockFilter?): Boolean {
            if (this === other) return true
            if (other == null) return false
            if (!Arrays.equals(plainLowerRules, other.plainLowerRules)) return false
            if (regexRules.size != other.regexRules.size) return false
            for (i in regexRules.indices) {
                if (regexRules[i].flags() != other.regexRules[i].flags() ||
                    regexRules[i].pattern() != other.regexRules[i].pattern()
                ) {
                    return false
                }
            }
            return true
        }

        companion object {
            const val MAX_RULES = 100
            const val MAX_REGEX_LENGTH = 120
            const val MAX_WILDCARDS = 3
            const val MAX_GROUP_DEPTH = 6
            const val MAX_QUANTIFIER_BOUND = 20
            const val MAX_UNBOUNDED_PER_BRANCH = 1
            const val MAX_DET_UNBOUNDED_PER_BRANCH = 1
            const val MAX_TOTAL_UNBOUNDED = 2
            const val MAX_VAR_QUANTS_PER_BRANCH = 2
            const val MAX_ALT_GROUPS_PER_BRANCH = 2
            const val MAX_BRANCH_EXPANDED_LEN = 28
            const val MAX_POST_UNBOUNDED_LITERALS = 10
            const val MAX_POST_UNBOUNDED_SAME_CHAR = 4
            const val MAX_POST_UNBOUNDED_NON_LITERAL = 2
            const val MAX_BOUNDED_BRANCH_CHOICES = 16
            const val MAX_BRANCH_CHOICES = 550
            const val MAX_TOTAL_CHOICES = 600
            const val MAX_BOUNDED_BRANCH_WORK = 100
            const val MAX_TOTAL_BOUNDED_WORK = 160
            const val MAX_BRANCH_WORK = 620
            const val MAX_TOTAL_WORK = 900
            private const val UNBOUNDED_CHOICE_COST = 181
            private const val WORK_CAP = MAX_TOTAL_WORK + 1

            @JvmField
            val EMPTY = BlockFilter(emptyArray(), emptyArray())

            private val REGEX_WARMUP_LOCK = Any()
            @Volatile private var regexEngineWarmed = false

            private val WARMUP_PATTERNS: Array<Pattern> by lazy {
                arrayOf(
                    Pattern.compile("[^x]{20}[^x]+y|[^x]{20}[^x]+z", Pattern.CASE_INSENSITIVE),
                    Pattern.compile("[a-z]+z|[a-z]+z", Pattern.CASE_INSENSITIVE),
                    Pattern.compile("[a-z]+[a-z]{2}z", Pattern.CASE_INSENSITIVE),
                    Pattern.compile(".*剧透预警", Pattern.CASE_INSENSITIVE),
                    Pattern.compile("a.*b|c.*d", Pattern.CASE_INSENSITIVE),
                    Pattern.compile("[a-z]+\\.com", Pattern.CASE_INSENSITIVE),
                    Pattern.compile("(a|aa)(a|aa)z|[a-z]{1,4}[0-9]{1,4}", Pattern.CASE_INSENSITIVE)
                )
            }

            private fun repeatChar180(ch: Char, tail: Char): String {
                val buf = CharArray(180)
                Arrays.fill(buf, 0, 179, ch)
                buf[179] = tail
                return String(buf)
            }

            private fun warmRegexEngineIfNeeded() {
                if (regexEngineWarmed) return
                synchronized(REGEX_WARMUP_LOCK) {
                    if (regexEngineWarmed) return
                    val asciiSample = repeatChar180('a', '!')
                    val cjkSample = repeatChar180('\u4e00', '!')
                    val digitSample = repeatChar180('1', '!')
                    for (p in WARMUP_PATTERNS) {
                        for (i in 0 until 600) {
                            p.matcher(asciiSample).find()
                            p.matcher(cjkSample).find()
                            p.matcher(digitSample).find()
                        }
                    }
                    regexEngineWarmed = true
                }
            }

            private fun isRuleWhitespace(ch: Char): Boolean {
                val c = ch.code
                return c <= 0x20 ||
                    c == 0x0085 ||
                    c == 0x00A0 ||
                    c == 0x1680 ||
                    (c in 0x2000..0x200A) ||
                    c == 0x2028 ||
                    c == 0x2029 ||
                    c == 0x202F ||
                    c == 0x205F ||
                    c == 0x3000 ||
                    c == 0xFEFF
            }

            private fun trimRule(raw: String): String {
                var start = 0
                var end = raw.length
                while (start < end && isRuleWhitespace(raw[start])) start++
                while (end > start && isRuleWhitespace(raw[end - 1])) end--
                return if (start == 0 && end == raw.length) raw else raw.substring(start, end)
            }

            @JvmStatic
            fun validateRule(rawRule: String?): ValidationResult {
                if (rawRule == null) return ValidationResult.fail("屏蔽规则不能为空")
                val trimmed = trimRule(rawRule)
                if (trimmed.isEmpty()) return ValidationResult.fail("屏蔽规则不能为空")
                if (!trimmed.startsWith("re:")) {
                    return ValidationResult.ok()
                }
                val expr = trimmed.substring(3)
                if (expr.isEmpty()) return ValidationResult.fail("正则表达式不能为空")
                if (expr.length > MAX_REGEX_LENGTH) {
                    return ValidationResult.fail("正则表达式长度超过 120 字符上限")
                }
                val staticCheck = SafeRegexValidator(expr).validate()
                if (!staticCheck.valid) {
                    return staticCheck
                }
                try {
                    Pattern.compile(expr, Pattern.CASE_INSENSITIVE)
                } catch (e: PatternSyntaxException) {
                    return ValidationResult.fail("正则表达式语法错误: ${e.description}")
                }
                return ValidationResult.ok()
            }

            @JvmStatic
            fun compile(rawRules: List<String?>?): BlockFilter {
                if (rawRules.isNullOrEmpty()) return EMPTY
                val plains = ArrayList<String>()
                val regexes = ArrayList<Pattern>()
                var accepted = 0
                for (raw in rawRules) {
                    if (accepted >= MAX_RULES) break
                    if (raw == null) continue
                    val trimmed = trimRule(raw)
                    if (trimmed.isEmpty()) continue
                    if (trimmed.startsWith("re:")) {
                        val expr = trimmed.substring(3)
                        if (expr.isEmpty() || expr.length > MAX_REGEX_LENGTH) continue
                        if (!SafeRegexValidator(expr).validate().valid) continue
                        try {
                            regexes.add(Pattern.compile(expr, Pattern.CASE_INSENSITIVE))
                        } catch (_: PatternSyntaxException) {
                            continue
                        }
                    } else {
                        plains.add(trimmed.lowercase(Locale.ROOT))
                    }
                    accepted++
                }
                if (plains.isEmpty() && regexes.isEmpty()) return EMPTY
                if (regexes.isNotEmpty()) {
                    warmRegexEngineIfNeeded()
                }
                return BlockFilter(plains.toTypedArray(), regexes.toTypedArray())
            }
        }
    }

    @Throws(IOException::class)
    fun matchOrSearch(query: MatchQuery, token: CancellationToken): List<Candidate>

    @Throws(IOException::class)
    fun searchAnimes(keyword: String?, token: CancellationToken): List<AnimeHit> {
        return Collections.emptyList()
    }

    @Throws(IOException::class)
    fun listEpisodes(
        sourceOrigin: String?,
        animeId: String?,
        token: CancellationToken
    ): List<Candidate>

    @Throws(IOException::class)
    fun openSession(boundEpisodeId: String?, token: CancellationToken): EpisodeSession

    @Throws(IOException::class)
    fun fetchWindow(
        session: EpisodeSession,
        windowIndex: Int,
        token: CancellationToken
    ): List<DanmuItem>
}
