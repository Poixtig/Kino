// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.ui.platform.LocalContext
import com.poixtig.kino.TvFocusSound
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.KinoSearchSuggestClient
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.PinyinKeyboardModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.ui.focus.focusRestorer

@Immutable
internal data class ComposeSearchFilterTab(
    val key: String,
    val label: String,
    val count: Int,
)

@Immutable
internal data class ComposeSearchResultCard(
    val stableKey: String,
    val site: Cms.Site,
    val video: Cms.Video,
    val sourceLabel: String,
)

@Immutable
internal data class KinoComposeSearchUiState(
    val query: String = "",
    val suggestQuery: String = "",
    val committed: String = "",
    val composition: String = "",
    val inputMode: PinyinKeyboardModel.Mode = PinyinKeyboardModel.Mode.PINYIN,
    val t9Syllables: List<String> = emptyList(),
    val selectedT9Syllable: String = "",
    val submitted: String = "",
    val exactMatch: Boolean = false,
    val groupLabel: String = "全部分组",
    val searching: Boolean = false,
    val finishedSources: Int = 0,
    val totalSources: Int = 0,
    val totalHits: Int = 0,
    val candidates: List<PinyinKeyboardModel.Candidate> = emptyList(),
    val recentQueries: List<String> = emptyList(),
    val trendingQueries: List<String> = emptyList(),
    val filters: List<ComposeSearchFilterTab> = emptyList(),
    val activeFilterKey: String = "",
    val items: List<ComposeSearchResultCard> = emptyList(),
    val canLoadMore: Boolean = false,
    val loadMoreLabel: String = "展开更多结果",
    val statusHint: String = "",
    val hasFailedSources: Boolean = false,
)

internal class KinoComposeSearchActions(
    val onInputKey: (String) -> Unit,
    val onSetQueryText: (String) -> Unit,
    val onSpace: () -> Unit,
    val onToggleInputMode: () -> Unit,
    val onSelectT9Syllable: (String) -> Unit,
    val onBackspace: () -> Unit,
    val onClear: () -> Unit,
    val onSubmit: () -> Unit,
    val onOpenQr: () -> Unit,
    val onChooseGroup: () -> Unit,
    val onClearHistory: () -> Unit,
    val onToggleExactMatch: () -> Unit,
    val onPickCandidate: (PinyinKeyboardModel.Candidate) -> Unit,
    val onPickQueryAndSearch: (String) -> Unit,
    val onSelectFilter: (String) -> Unit,
    val onOpenResult: (Cms.Site, Cms.Video) -> Unit,
    val onLoadMore: () -> Unit,
    val onRetryFailed: () -> Unit,
)

private val SearchPanelShape = RoundedCornerShape(20.dp)
private val ProgressTrackShape = RoundedCornerShape(2.dp)
private val EmptyResultCardShape = RoundedCornerShape(20.dp)

private fun mapHardwareDigitKey(key: Key): Char? = when (key) {
    Key.Zero, Key.NumPad0 -> '0'
    Key.One, Key.NumPad1 -> '1'
    Key.Two, Key.NumPad2 -> '2'
    Key.Three, Key.NumPad3 -> '3'
    Key.Four, Key.NumPad4 -> '4'
    Key.Five, Key.NumPad5 -> '5'
    Key.Six, Key.NumPad6 -> '6'
    Key.Seven, Key.NumPad7 -> '7'
    Key.Eight, Key.NumPad8 -> '8'
    Key.Nine, Key.NumPad9 -> '9'
    else -> null
}

private fun mapHardwareLetterKey(key: Key): Char? = when (key) {
    Key.A -> 'a'; Key.B -> 'b'; Key.C -> 'c'; Key.D -> 'd'; Key.E -> 'e'; Key.F -> 'f'
    Key.G -> 'g'; Key.H -> 'h'; Key.I -> 'i'; Key.J -> 'j'; Key.K -> 'k'; Key.L -> 'l'
    Key.M -> 'm'; Key.N -> 'n'; Key.O -> 'o'; Key.P -> 'p'; Key.Q -> 'q'; Key.R -> 'r'
    Key.S -> 's'; Key.T -> 't'; Key.U -> 'u'; Key.V -> 'v'; Key.W -> 'w'; Key.X -> 'x'
    Key.Y -> 'y'; Key.Z -> 'z'
    else -> null
}

private enum class SearchKeypadLayout(val label: String) {
    T9("九键"),
    ALPHA_GRID("字母"),
    QWERTY("全键"),
    ;
    fun next(): SearchKeypadLayout = when (this) {
        T9 -> ALPHA_GRID
        ALPHA_GRID -> QWERTY
        QWERTY -> T9
    }
}

private val TV_QWERTY_ROWS: List<List<String>> = listOf(
    listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"),
    listOf("A", "S", "D", "F", "G", "H", "J", "K", "L"),
    listOf("Z", "X", "C", "V", "B", "N", "M"),
    listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
)

@Immutable
private data class T9KeySpec(
    val digit: String,
    val letters: String,
    val payload: String,
)

private val TV_T9_KEYS: List<T9KeySpec> = listOf(
    T9KeySpec("1", "数字", "1"),
    T9KeySpec("2", "ABC", "t9:2"),
    T9KeySpec("3", "DEF", "t9:3"),
    T9KeySpec("4", "GHI", "t9:4"),
    T9KeySpec("5", "JKL", "t9:5"),
    T9KeySpec("6", "MNO", "t9:6"),
    T9KeySpec("7", "PQRS", "t9:7"),
    T9KeySpec("8", "TUV", "t9:8"),
    T9KeySpec("9", "WXYZ", "t9:9"),
)

private val TV_SEARCH_KEYS: List<String> = listOf(
    "A", "B", "C", "D", "E", "F",
    "G", "H", "I", "J", "K", "L",
    "M", "N", "O", "P", "Q", "R",
    "S", "T", "U", "V", "W", "X",
    "Y", "Z", "1", "2", "3", "4",
    "5", "6", "7", "8", "9", "0",
)

/**
 * Full Jetpack Compose Android TV Global Search screen modeled on the classic high-efficiency
 * TV search workbench:
 * - Compact left keyboard column that fits cleanly inside 540dp TV viewports with zero clipping,
 *   featuring editable IME text box, Phone QR input, Pinyin candidates, 6x6 A-Z/0-9 keypad,
 *   and Exact/Fuzzy + Group scope controls.
 * - Dynamic right panel that is never blank: shows live online title autocomplete suggestions
 *   (iQIYI + Douban via [KinoSearchSuggestClient]), recent history with one-click clear,
 *   ranked trending hot picks before search, and source-filtered 4-column poster results after search.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun KinoComposeSearchScreen(
    activity: KinoAppHost,
    state: KinoComposeSearchUiState,
    actions: KinoComposeSearchActions,
) {
    val firstKeyRequester = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    var initialFocused by remember { mutableStateOf(false) }
    var liveSuggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var keypadLayout by remember { mutableStateOf(SearchKeypadLayout.T9) }
    val useT9Keypad = keypadLayout == SearchKeypadLayout.T9

    KinoEnsureTvKeyboardModeOnWindowFocus()

    LaunchedEffect(keypadLayout) {
        if (firstKeyRequester.requestFocusFrameSynced(maxFrames = 4)) {
            initialFocused = true
        }
    }

    // Debounced live online title autocomplete (Douban + TMDB + iQIYI) using resolved Pinyin/T9 query
    LaunchedEffect(state.suggestQuery) {
        val q = state.suggestQuery.trim()
        if (q.isEmpty()) {
            liveSuggestions = emptyList()
            return@LaunchedEffect
        }
        delay(180L)
        val fetched = withContext(Dispatchers.IO) {
            runCatching { KinoSearchSuggestClient.fetch(activity.asActivity(), q, 10) }
                .getOrDefault(emptyList())
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
        liveSuggestions = fetched
    }

    val progressTarget = if (state.totalSources > 0) {
        (state.finishedSources.toFloat() / state.totalSources.toFloat()).coerceIn(0.05f, 1f)
    } else {
        0f
    }
    val animatedProgressState = animateFloatAsState(
        targetValue = progressTarget,
        animationSpec = if (com.poixtig.kino.TvGlassTier.isWeakTvGpu()) snap() else spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow),
        label = "searchProgress",
    )

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.BgCanvas)
            .padding(horizontal = 32.dp, vertical = 22.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.key == Key.Back || ev.key == Key.Escape) {
                    if (ev.type == KeyEventType.KeyDown) {
                        true
                    } else if (ev.type == KeyEventType.KeyUp) {
                        if (state.composition.isNotBlank()) {
                            actions.onBackspace()
                        } else {
                            activity.navigateBack()
                        }
                        true
                    } else {
                        false
                    }
                } else {
                    val digit = mapHardwareDigitKey(ev.key)
                    if (digit != null) {
                        if (ev.type == KeyEventType.KeyDown) {
                            if (useT9Keypad && state.inputMode == PinyinKeyboardModel.Mode.PINYIN) {
                                when (digit) {
                                    '0' -> actions.onSpace()
                                    '1' -> actions.onInputKey("1")
                                    else -> actions.onInputKey("t9:$digit")
                                }
                            } else {
                                actions.onInputKey(digit.toString())
                            }
                        }
                        true
                    } else if (ev.key == Key.Backspace || ev.key == Key.Delete) {
                        if (ev.type == KeyEventType.KeyDown) {
                            actions.onBackspace()
                        }
                        true
                    } else if (ev.key == Key.Spacebar) {
                        if (ev.type == KeyEventType.KeyDown) {
                            actions.onSpace()
                        }
                        true
                    } else if (ev.key == Key.Search) {
                        if (ev.type == KeyEventType.KeyDown) {
                            actions.onSubmit()
                        }
                        true
                    } else {
                        val letter = mapHardwareLetterKey(ev.key)
                        if (letter != null) {
                            if (ev.type == KeyEventType.KeyDown) {
                                actions.onInputKey(letter.toString())
                            }
                            true
                        } else {
                            false
                        }
                    }
                }
            },
        horizontalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        // ==================== LEFT PANE: Compact Input & Keypad (Zero Overflow on 540dp) ====================
        Column(
            modifier = Modifier
                .width(332.dp)
                .fillMaxHeight()
                .clip(SearchPanelShape)
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, SearchPanelShape)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            // 1. Double-Click IME Input Box + Inline Phone QR Button (paired together on Row 1)
            KinoComposeQrInputField(
                activity = activity,
                value = state.query,
                onValueChange = { actions.onSetQueryText(it) },
                promptTitle = "全局搜索片名",
                placeholder = "双击调输入法 / 扫码输入",
                doubleClickIme = true,
                registerWhenUnfocused = true,
                qrButtonLabel = "扫码",
                companionTab = "search",
                onOpenQr = actions.onOpenQr,
                onSubmit = actions.onSubmit,
                imeAction = ImeAction.Search,
                subContent = if (state.composition.isNotBlank()) {
                    {
                        BasicText(
                            text = "拼音：${state.composition}",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = KinoComposeTokens.CinemaGold,
                            ),
                        )
                    }
                } else {
                    null
                },
            )

            // 2. Primary Search Action Row: Search + Fuzzy/Exact Match + Group Scope
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                SearchActionKey(
                    label = "搜索",
                    primary = true,
                    modifier = Modifier.weight(1.1f),
                    onClick = actions.onSubmit,
                )
                SearchActionKey(
                    label = if (state.exactMatch) "精确匹配" else "模糊匹配",
                    primary = state.exactMatch,
                    modifier = Modifier.weight(1.15f),
                    onClick = actions.onToggleExactMatch,
                )
                SearchActionKey(
                    label = state.groupLabel,
                    primary = false,
                    modifier = Modifier.weight(1.15f),
                    onClick = actions.onChooseGroup,
                )
            }

            // 2b. Top Keyboard Control Strip: 3-Layout Switch (T9 / A-Z / QWERTY) + Pinyin/EN + Backspace (long-press clear) + Clear
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SearchActionKey(
                    label = "布局:${keypadLayout.label}",
                    primary = false,
                    modifier = Modifier.weight(1.15f),
                    onClick = {
                        val nextLayout = keypadLayout.next()
                        if (nextLayout == SearchKeypadLayout.T9 && state.inputMode != PinyinKeyboardModel.Mode.PINYIN) {
                            actions.onToggleInputMode()
                        }
                        keypadLayout = nextLayout
                    },
                )
                SearchActionKey(
                    label = if (state.inputMode == PinyinKeyboardModel.Mode.PINYIN) "拼音" else "英文",
                    primary = state.inputMode != PinyinKeyboardModel.Mode.PINYIN,
                    modifier = Modifier.weight(0.9f),
                    onClick = {
                        if (useT9Keypad && state.inputMode == PinyinKeyboardModel.Mode.PINYIN) {
                            actions.onToggleInputMode()
                            keypadLayout = SearchKeypadLayout.QWERTY
                        } else {
                            actions.onToggleInputMode()
                        }
                    },
                )
                SearchActionKey(
                    label = "退格",
                    primary = false,
                    modifier = Modifier
                        .weight(0.9f)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown &&
                                (ev.key == Key.DirectionCenter || ev.key == Key.Enter) &&
                                ev.nativeKeyEvent.repeatCount >= 3
                            ) {
                                actions.onClear()
                                true
                            } else {
                                false
                            }
                        },
                    onClick = actions.onBackspace,
                )
                SearchActionKey(
                    label = "清空",
                    primary = false,
                    modifier = Modifier.weight(0.9f),
                    onClick = actions.onClear,
                )
            }

            // 3. Fixed-Height Pinyin Candidate Strip (zero vertical layout jump while typing)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (state.candidates.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().focusRestorer(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        itemsIndexed(
                            items = state.candidates.take(16),
                            key = { idx, c -> "cand:${c.text}:$idx" },
                            contentType = { _, _ -> "search-ime-candidate" },
                        ) { _, candidate ->
                            TvObsidianFocusSurface(
                                onClick = { actions.onPickCandidate(candidate) },
                                cornerRadius = 9.dp,
                                restColor = KinoComposeTokens.GlassMid,
                                restStroke = KinoComposeTokens.StrokeHairline,
                                focusScale = 1.04f,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                            ) { focused ->
                                BasicText(
                                    text = candidate.text,
                                    style = TextStyle(
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                    ),
                                )
                            }
                        }
                    }
                } else {
                    BasicText(
                        text = if (useT9Keypad) {
                            "九宫格支持连打整句、简拼与遥控器数字直输"
                        } else if (state.inputMode == PinyinKeyboardModel.Mode.PINYIN) {
                            "全键拼音支持多字连打与简拼 · 上方可切换模式"
                        } else {
                            "英文直输模式 · 适合搜索外文片名"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 12.sp,
                            color = KinoComposeTokens.TextMuted,
                        ),
                    )
                }
            }

            // 3b. Fixed-Height T9 Syllable Filter Bar (disambiguates multi-syllable T9 codes like 726 -> san/pan/ran)
            if (useT9Keypad) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(26.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (state.t9Syllables.size > 1) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            itemsIndexed(
                                items = state.t9Syllables,
                                key = { _, syl -> "syl:$syl" },
                            contentType = { _, _ -> "search-t9-syllable" },
                            ) { _, syl ->
                                val selected = syl == state.selectedT9Syllable
                                TvObsidianFocusSurface(
                                    onClick = { actions.onSelectT9Syllable(syl) },
                                    cornerRadius = 7.dp,
                                    restColor = if (selected) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow,
                                    restStroke = if (selected) KinoComposeTokens.StrokeSpecular else KinoComposeTokens.StrokeHairline,
                                    focusScale = 1.03f,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
                                ) { focused ->
                                    BasicText(
                                        text = syl,
                                        style = TextStyle(
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = when {
                                                focused -> KinoComposeTokens.TextOnFocus
                                                selected -> KinoComposeTokens.CinemaGold
                                                else -> KinoComposeTokens.TextSecondary
                                            },
                                        ),
                                    )
                                }
                            }
                        }
                    } else if (state.composition.isNotBlank()) {
                        BasicText(
                            text = "按「0 空格」上屏首选词，按「搜索」自动上屏检索",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 12.sp,
                                color = KinoComposeTokens.TextMuted,
                            ),
                        )
                    }
                }
            }

            // 4. 3-Layout TV Keypad: T9 九键 (default) / 6x6 A-Z 字母 / QWERTY 全键
            when (keypadLayout) {
                SearchKeypadLayout.T9 -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        val t9Rows = remember { TV_T9_KEYS.chunked(3) }
                        t9Rows.forEachIndexed { rowIdx, rowSpecs ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowSpecs.forEachIndexed { colIdx, spec ->
                                    val isDefaultFocus = rowIdx == 0 && colIdx == 1 // Start on '2 ABC'
                                    SearchT9KeypadCell(
                                        digit = spec.digit,
                                        letters = spec.letters,
                                        focusRequester = if (isDefaultFocus) firstKeyRequester else null,
                                        onClick = { actions.onInputKey(spec.payload) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp),
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SearchT9KeypadCell(
                                digit = "0",
                                letters = if (state.candidates.isNotEmpty()) "上屏首选" else "空格",
                                focusRequester = null,
                                onClick = actions.onSpace,
                                modifier = Modifier
                                    .weight(2f)
                                    .height(44.dp),
                            )
                            SearchT9KeypadCell(
                                digit = "搜索",
                                letters = "确定",
                                focusRequester = null,
                                onClick = actions.onSubmit,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(44.dp),
                            )
                        }
                    }
                }
                SearchKeypadLayout.ALPHA_GRID -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        val rows = remember { TV_SEARCH_KEYS.chunked(6) }
                        rows.forEachIndexed { rowIdx, rowKeys ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                rowKeys.forEachIndexed { colIdx, keyLabel ->
                                    val isFirst = rowIdx == 0 && colIdx == 0
                                    SearchKeypadCell(
                                        label = keyLabel,
                                        focusRequester = if (isFirst) firstKeyRequester else null,
                                        onClick = { actions.onInputKey(keyLabel) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(35.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                SearchKeypadLayout.QWERTY -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TV_QWERTY_ROWS.forEachIndexed { rowIdx, rowKeys ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                rowKeys.forEachIndexed { colIdx, keyLabel ->
                                    val isFirst = rowIdx == 0 && colIdx == 0
                                    SearchKeypadCell(
                                        label = keyLabel,
                                        focusRequester = if (isFirst) firstKeyRequester else null,
                                        onClick = { actions.onInputKey(keyLabel) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Compact Space bar directly beneath 6x6 full keypad (no bottom Spacer gap)
            if (!useT9Keypad) {
                SearchActionKey(
                    label = if (state.candidates.isNotEmpty()) "空格 / 上屏首选词" else "空格",
                    primary = false,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = actions.onSpace,
                )
            }
        }

        // ==================== RIGHT PANE: Live Suggestions + Discovery / Results ====================
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header & Live Progress
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BasicText(
                        text = if (state.submitted.isBlank()) "全局搜索" else "“${state.submitted}”的搜索结果",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    if (state.submitted.isNotBlank()) {
                        BasicText(
                            text = "已找到 ${state.totalHits} 部  ·  ${state.finishedSources}/${state.totalSources} 源",
                            style = KinoComposeTokens.TabularCaption,
                        )
                    }
                }

                if (state.searching && state.totalSources > 0) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(ProgressTrackShape)
                            .background(KinoComposeTokens.SurfaceChipSelected),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                    scaleX = animatedProgressState.value.coerceIn(0f, 1f)
                                }
                                .background(KinoComposeTokens.FocusFillPearl),
                        )
                    }
                }
            }

            // Live Online Title Autocomplete Strip (always available while typing!)
            if (liveSuggestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(
                        text = "搜索联想",
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.CinemaGold,
                        ),
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().focusRestorer(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(
                            items = liveSuggestions,
                            key = { _, s -> "sug:$s" },
                            contentType = { _, _ -> "search-suggestion-chip" },
                        ) { _, title ->
                            TvComposeFilterChip(
                                label = title,
                                selected = false,
                                onClick = { actions.onPickQueryAndSearch(title) },
                            )
                        }
                    }
                }
            }

            // Source Filter Pills (when results exist)
            if (state.filters.isNotEmpty() && state.submitted.isNotBlank()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().focusRestorer(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = state.filters,
                        key = { _, f -> "flt:${f.key}" },
                            contentType = { _, _ -> "search-filter-tab" },
                    ) { _, tab ->
                        TvComposeFilterChip(
                            label = tab.label,
                            selected = tab.key == state.activeFilterKey,
                            countText = if (tab.count > 0) "${tab.count}" else "",
                            onClick = { actions.onSelectFilter(tab.key) },
                        )
                    }
                }
            }

            // Main Right Body: Discovery (Recent + Hot Grid) OR Results Poster Wall
            if (state.submitted.isBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(top = 2.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    // Recent Searches
                    if (state.recentQueries.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                BasicText(
                                    text = "最近搜索",
                                    style = TextStyle(
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = KinoComposeTokens.TextPrimary,
                                    ),
                                )
                                TvComposeFilterChip(
                                    label = "清空历史",
                                    selected = false,
                                    onClick = actions.onClearHistory,
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                state.recentQueries.take(8).forEach { recent ->
                                    TvComposeFilterChip(
                                        label = recent,
                                        selected = false,
                                        onClick = { actions.onPickQueryAndSearch(recent) },
                                    )
                                }
                            }
                        }
                    }

                    // Trending Hot Search Grid (2-column ranked cards)
                    if (state.trendingQueries.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            BasicText(
                                text = "大家都在搜",
                                style = TextStyle(
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = KinoComposeTokens.TextPrimary,
                                ),
                            )
                            val hotRows = remember(state.trendingQueries) {
                                state.trendingQueries.take(12).chunked(2)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                hotRows.forEachIndexed { rIdx, pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        pair.forEachIndexed { cIdx, title ->
                                            val rank = rIdx * 2 + cIdx + 1
                                            HotSearchRankCard(
                                                rank = rank,
                                                title = title,
                                                modifier = Modifier.weight(1f),
                                                onClick = { actions.onPickQueryAndSearch(title) },
                                            )
                                        }
                                        if (pair.size == 1) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (state.items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(EmptyResultCardShape)
                        .background(KinoComposeTokens.GlassLow)
                        .border(1.dp, KinoComposeTokens.StrokeHairline, EmptyResultCardShape)
                        .padding(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        BasicText(
                            text = if (state.searching) "正在并发检索全部片源…" else "未找到匹配影片",
                            style = TextStyle(
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = KinoComposeTokens.TextPrimary,
                            ),
                        )
                        if (state.statusHint.isNotBlank()) {
                            BasicText(
                                text = state.statusHint,
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    color = KinoComposeTokens.TextSecondary,
                                ),
                            )
                        }
                        if (state.hasFailedSources && !state.searching) {
                            TvObsidianFocusSurface(
                                onClick = actions.onRetryFailed,
                                cornerRadius = 999.dp,
                                restColor = KinoComposeTokens.GlassHigh,
                                restStroke = KinoComposeTokens.StrokeSpecular,
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 9.dp),
                            ) { focused ->
                                BasicText(
                                    text = "重试超时来源",
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                    ),
                                )
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    state = gridState,
                    modifier = Modifier.fillMaxSize().focusRestorer(),
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp, start = 2.dp, end = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(
                        items = state.items,
                        key = { _, item -> item.stableKey },
                            contentType = { _, _ -> "search-result-poster" },
                    ) { _, item ->
                        TvComposePosterCard(
                            activity = activity,
                            title = item.video.title,
                            posterUrl = item.video.poster,
                            subtitle = item.sourceLabel,
                            topBadge = item.video.remarks.trim(),
                            bottomBadge = item.video.year.trim(),
                            onClick = { actions.onOpenResult(item.site, item.video) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    if (state.canLoadMore || state.statusHint.isNotBlank()) {
                        item(
                            key = "search-grid-footer",
                            span = { GridItemSpan(4) },
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (state.canLoadMore) {
                                    TvObsidianFocusSurface(
                                        onClick = actions.onLoadMore,
                                        cornerRadius = 999.dp,
                                        restColor = KinoComposeTokens.GlassMid,
                                        restStroke = KinoComposeTokens.StrokeSpecular,
                                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 9.dp),
                                    ) { focused ->
                                        BasicText(
                                            text = state.loadMoreLabel,
                                            style = TextStyle(
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        )
                                    }
                                }
                                if (state.statusHint.isNotBlank()) {
                                    BasicText(
                                        text = state.statusHint,
                                        style = KinoComposeTokens.TabularCaption,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchActionKey(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    TvObsidianFocusSurface(
        onClick = onClick,
        modifier = modifier,
        cornerRadius = 10.dp,
        restColor = if (primary) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow,
        restStroke = if (primary) KinoComposeTokens.StrokeSpecular else KinoComposeTokens.StrokeHairline,
        focusScale = 1.04f,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
    ) { focused ->
        BasicText(
            text = label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontSize = 12.5.sp,
                fontWeight = if (primary) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    focused -> KinoComposeTokens.TextOnFocus
                    primary -> KinoComposeTokens.TextPrimary
                    else -> KinoComposeTokens.TextSecondary
                },
            ),
        )
    }
}

@Composable
private fun HotSearchRankCard(
    rank: Int,
    title: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    TvObsidianFocusSurface(
        onClick = onClick,
        modifier = modifier,
        cornerRadius = 12.dp,
        restColor = KinoComposeTokens.GlassLow,
        restStroke = KinoComposeTokens.StrokeHairline,
        focusScale = 1.025f,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) { focused ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(
                text = rank.toString().padStart(2, '0'),
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    fontFeatureSettings = "tnum",
                    color = when {
                        focused -> KinoComposeTokens.TextOnFocus
                        rank <= 3 -> KinoComposeTokens.CinemaGold
                        else -> KinoComposeTokens.TextMuted
                    },
                ),
            )
            BasicText(
                text = title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                ),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

private val T9CellShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)

@Composable
private fun SearchT9KeypadCell(
    digit: String,
    letters: String,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = if (weakGpu) snap() else spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "t9KeyScale",
    )
    val interactionSource = remember { MutableInteractionSource() }
    val soundHost = LocalContext.current as? KinoAppHost
    val onClickWithSound: () -> Unit = {
        TvFocusSound.onConfirmKey(soundHost)
        onClick()
    }
    Column(
        modifier = modifier
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(T9CellShape)
            .background(
                if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.BorderHairlineStrong,
                T9CellShape,
            )
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.SurfaceChipActive,
                shape = T9CellShape,
            )
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged {
                val now = it.hasFocus
                if (now && !focused) TvFocusSound.onComposeFocusMoved(soundHost)
                focused = now
            }
            .tvConfirmKey(enabled = true, onClick = onClickWithSound)
            .focusable(interactionSource = interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClickWithSound,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(
            text = digit,
            style = TextStyle(
                fontSize = if (digit.length == 1) 17.sp else 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                fontFeatureSettings = "tnum",
            ),
        )
        if (letters.isNotBlank()) {
            BasicText(
                text = letters,
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.6.sp,
                    color = if (focused) Color(0xCC0C1018) else KinoComposeTokens.TextSecondary,
                ),
            )
        }
    }
}

private val KeypadCellShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)

@Composable
private fun SearchKeypadCell(
    label: String,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val scaleState = animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        animationSpec = if (weakGpu) snap() else spring(dampingRatio = 0.78f, stiffness = 420f),
        label = "keypadCellScale",
    )
    val interactionSource = remember { MutableInteractionSource() }
    val soundHost = LocalContext.current as? KinoAppHost
    val onClickWithSound: () -> Unit = {
        TvFocusSound.onConfirmKey(soundHost)
        onClick()
    }
    Box(
        modifier = modifier
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
            .clip(KeypadCellShape)
            .background(if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.GlassLow, KeypadCellShape)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeHairline,
                shape = KeypadCellShape,
            )
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged {
                val now = it.hasFocus
                if (now && !focused) TvFocusSound.onComposeFocusMoved(soundHost)
                focused = now
            }
            .tvConfirmKey(enabled = true, onClick = onClickWithSound)
            .focusable(interactionSource = interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClickWithSound,
            ),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}
