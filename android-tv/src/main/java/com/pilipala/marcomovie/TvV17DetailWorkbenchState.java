package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-JVM testable model of the 3-tier inline workbench state and deterministic DPAD focus
 * navigation chain: {@code primary <-> tier1 <-> tier2 <-> tier3_controls <-> tier3_grid}.
 */
class TvV17DetailWorkbenchState {
    static final int SECTION_BACK = -1;
    static final int SECTION_PRIMARY = 0;
    static final int SECTION_TIER1 = 1;
    static final int SECTION_TIER2 = 2;
    static final int SECTION_TIER3_CONTROLS = 3;
    static final int SECTION_TIER3_GRID = 4;

    String warehouseLabel = "默认片库";
    final List<String> sourceKeys = new ArrayList<>();
    int activeSourceIdx = -1;
    int focusedTier1Idx = 0; // 0 = warehouse pill, >= 1 = sourceKeys.get(i - 1)

    int lineCount = 0;
    int activeLineIdx = 0;
    int focusedTier2Idx = 0;

    int totalEpisodes = 0;
    int pageSize = EpisodeSelection.SMALL_PAGE_SIZE;
    int activePage = 0;
    int columns = 5;
    boolean descending = false;
    int focusedTier3ControlIdx =
            0; // 0..pageCount-1 = ranges, pageCount = order, pageCount+1 = scrape
    int focusedEpisodeIndex = 0; // index within active page [0..pageItems-1]

    int currentSection = SECTION_PRIMARY;
    int focusedPrimaryIdx =
            0; // 0 = play, 1 = favorite, 2 = all-source-search, 3 = scrape, 4 = seasons
    int primaryCount = 4;

    void setSources(List<String> keys, int activeIdx) {
        sourceKeys.clear();
        if (keys != null) sourceKeys.addAll(keys);
        activeSourceIdx =
                (activeIdx >= 0 && activeIdx < sourceKeys.size())
                        ? activeIdx
                        : (sourceKeys.isEmpty() ? -1 : 0);
        int maxTier1 = sourceKeys.size();
        if (focusedTier1Idx > maxTier1) focusedTier1Idx = Math.max(0, maxTier1);
    }

    void bindSource(int sourceIdx, int lines, int activeLine, int episodesOnLine, int cols) {
        if (sourceIdx >= 0 && sourceIdx < sourceKeys.size()) {
            activeSourceIdx = sourceIdx;
            focusedTier1Idx = sourceIdx + 1;
        }
        lineCount = Math.max(0, lines);
        activeLineIdx = lineCount > 0 ? Math.max(0, Math.min(activeLine, lineCount - 1)) : 0;
        focusedTier2Idx = activeLineIdx;
        totalEpisodes = Math.max(0, episodesOnLine);
        pageSize = EpisodeSelection.pageSizeFor(totalEpisodes);
        columns = Math.max(1, cols);
        activePage = EpisodeSelection.boundPage(activePage, totalEpisodes);
        focusedEpisodeIndex = 0;
        focusedTier3ControlIdx = Math.min(activePage, Math.max(0, tier3ControlCount() - 1));
    }

    void selectLine(int lineIdx, int episodesOnLine, int page, int cols) {
        if (lineCount > 0) {
            activeLineIdx = Math.max(0, Math.min(lineIdx, lineCount - 1));
            focusedTier2Idx = activeLineIdx;
        }
        totalEpisodes = Math.max(0, episodesOnLine);
        pageSize = EpisodeSelection.pageSizeFor(totalEpisodes);
        activePage = EpisodeSelection.boundPage(page, totalEpisodes);
        columns = Math.max(1, cols);
        focusedEpisodeIndex = 0;
        focusedTier3ControlIdx = Math.min(activePage, Math.max(0, tier3ControlCount() - 1));
    }

    int pageCount() {
        return totalEpisodes <= 0 ? 0 : (totalEpisodes + pageSize - 1) / pageSize;
    }

    int rangePillCount() {
        return totalEpisodes > pageSize ? pageCount() : 0;
    }

    int tier3ControlCount() {
        if (totalEpisodes <= 0) return 0;
        return rangePillCount() + 2; // range pills (if >50) + order + scrape
    }

    int currentPageItemCount() {
        if (totalEpisodes <= 0) return 0;
        int start = activePage * pageSize;
        return Math.max(0, Math.min(pageSize, totalEpisodes - start));
    }

    String currentFocusTag() {
        if (currentSection == SECTION_BACK) return "detail-back";
        if (currentSection == SECTION_PRIMARY) {
            if (focusedPrimaryIdx == 0) return "detail-play";
            if (focusedPrimaryIdx == 1) return "detail-favorite";
            if (focusedPrimaryIdx == 2) return "detail-all-source-search";
            if (focusedPrimaryIdx == 3) return "detail-scrape-trigger";
            return "detail-seasons-trigger";
        }
        if (currentSection == SECTION_TIER1) {
            if (focusedTier1Idx <= 0 || sourceKeys.isEmpty()) return "detail-warehouse-switch";
            int idx = Math.min(focusedTier1Idx - 1, sourceKeys.size() - 1);
            return "detail-source:" + sourceKeys.get(idx);
        }
        if (currentSection == SECTION_TIER2) {
            if (lineCount <= 0) return currentFocusTagFallbackAbove(SECTION_TIER2);
            int idx = Math.max(0, Math.min(focusedTier2Idx, lineCount - 1));
            return "detail-line:" + idx;
        }
        if (currentSection == SECTION_TIER3_CONTROLS) {
            int ranges = rangePillCount();
            int idx =
                    Math.max(
                            0,
                            Math.min(
                                    focusedTier3ControlIdx,
                                    Math.max(0, tier3ControlCount() - 1)));
            if (idx < ranges) return "episodes-range:" + idx;
            if (idx == ranges) return "episodes-order";
            return "episodes-scrape";
        }
        int items = currentPageItemCount();
        if (items <= 0) return currentFocusTagFallbackAbove(SECTION_TIER3_GRID);
        int idx = Math.max(0, Math.min(focusedEpisodeIndex, items - 1));
        return "episode:" + activeLineIdx + ":" + (activePage * pageSize + idx);
    }

    private String currentFocusTagFallbackAbove(int failedSection) {
        if (failedSection > SECTION_TIER2 && lineCount > 0) {
            return "detail-line:" + Math.max(0, Math.min(activeLineIdx, lineCount - 1));
        }
        return "detail-warehouse-switch";
    }

    void moveDown() {
        if (currentSection == SECTION_BACK) {
            currentSection = SECTION_PRIMARY;
        } else if (currentSection == SECTION_PRIMARY) {
            currentSection = SECTION_TIER1;
            focusedTier1Idx =
                    activeSourceIdx >= 0 && activeSourceIdx < sourceKeys.size()
                            ? activeSourceIdx + 1
                            : 0;
        } else if (currentSection == SECTION_TIER1) {
            if (lineCount > 0) {
                currentSection = SECTION_TIER2;
                focusedTier2Idx = Math.max(0, Math.min(activeLineIdx, lineCount - 1));
            } else if (tier3ControlCount() > 0) {
                currentSection = SECTION_TIER3_CONTROLS;
            } else if (currentPageItemCount() > 0) {
                currentSection = SECTION_TIER3_GRID;
            }
        } else if (currentSection == SECTION_TIER2) {
            if (tier3ControlCount() > 0) {
                currentSection = SECTION_TIER3_CONTROLS;
                focusedTier3ControlIdx =
                        rangePillCount() > 0 ? Math.min(activePage, rangePillCount() - 1) : 0;
            } else if (currentPageItemCount() > 0) {
                currentSection = SECTION_TIER3_GRID;
                focusedEpisodeIndex = 0;
            }
        } else if (currentSection == SECTION_TIER3_CONTROLS) {
            if (currentPageItemCount() > 0) {
                currentSection = SECTION_TIER3_GRID;
                focusedEpisodeIndex = Math.min(focusedEpisodeIndex, currentPageItemCount() - 1);
            }
        } else if (currentSection == SECTION_TIER3_GRID) {
            int items = currentPageItemCount();
            int next = focusedEpisodeIndex + columns;
            if (next < items) {
                focusedEpisodeIndex = next;
            } else {
                int row = focusedEpisodeIndex / columns;
                int lastRow = Math.max(0, (items - 1) / columns);
                if (row < lastRow) {
                    focusedEpisodeIndex = items - 1;
                }
            }
        }
    }

    void moveUp() {
        if (currentSection == SECTION_TIER3_GRID) {
            int prev = focusedEpisodeIndex - columns;
            if (prev >= 0) {
                focusedEpisodeIndex = prev;
            } else if (tier3ControlCount() > 0) {
                currentSection = SECTION_TIER3_CONTROLS;
            } else if (lineCount > 0) {
                currentSection = SECTION_TIER2;
            } else {
                currentSection = SECTION_TIER1;
            }
        } else if (currentSection == SECTION_TIER3_CONTROLS) {
            if (lineCount > 0) {
                currentSection = SECTION_TIER2;
            } else {
                currentSection = SECTION_TIER1;
            }
        } else if (currentSection == SECTION_TIER2) {
            currentSection = SECTION_TIER1;
        } else if (currentSection == SECTION_TIER1) {
            currentSection = SECTION_PRIMARY;
        } else if (currentSection == SECTION_PRIMARY) {
            currentSection = SECTION_BACK;
        }
    }

    void moveLeft() {
        if (currentSection == SECTION_PRIMARY) {
            focusedPrimaryIdx = Math.max(0, focusedPrimaryIdx - 1);
        } else if (currentSection == SECTION_TIER1) {
            focusedTier1Idx = Math.max(0, focusedTier1Idx - 1);
        } else if (currentSection == SECTION_TIER2) {
            focusedTier2Idx = Math.max(0, focusedTier2Idx - 1);
        } else if (currentSection == SECTION_TIER3_CONTROLS) {
            focusedTier3ControlIdx = Math.max(0, focusedTier3ControlIdx - 1);
        } else if (currentSection == SECTION_TIER3_GRID) {
            int col = focusedEpisodeIndex % columns;
            if (col > 0) focusedEpisodeIndex--;
        }
    }

    void moveRight() {
        if (currentSection == SECTION_PRIMARY) {
            focusedPrimaryIdx = Math.min(Math.max(0, primaryCount - 1), focusedPrimaryIdx + 1);
        } else if (currentSection == SECTION_TIER1) {
            focusedTier1Idx = Math.min(sourceKeys.size(), focusedTier1Idx + 1);
        } else if (currentSection == SECTION_TIER2) {
            if (lineCount > 0) focusedTier2Idx = Math.min(lineCount - 1, focusedTier2Idx + 1);
        } else if (currentSection == SECTION_TIER3_CONTROLS) {
            int max = Math.max(0, tier3ControlCount() - 1);
            focusedTier3ControlIdx = Math.min(max, focusedTier3ControlIdx + 1);
        } else if (currentSection == SECTION_TIER3_GRID) {
            int items = currentPageItemCount();
            int col = focusedEpisodeIndex % columns;
            if (col < columns - 1 && focusedEpisodeIndex + 1 < items) {
                focusedEpisodeIndex++;
            }
        }
    }
}
