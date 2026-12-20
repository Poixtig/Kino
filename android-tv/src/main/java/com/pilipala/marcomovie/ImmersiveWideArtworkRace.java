package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import java.io.File;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Multi-source parallel wide-backdrop racing, Emby/override prioritization, and TMDB/Douban/Bing
 * artwork download pipeline extracted from {@link ImmersivePoster}.
 */
final class ImmersiveWideArtworkRace {

    private ImmersiveWideArtworkRace() {}

    private static java.util.List<String> mergeArtworkAltTitles(
            Cms.Video item, java.util.List<String> explicitAlts) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (explicitAlts != null) {
            for (String s : explicitAlts) {
                if (s != null && !s.trim().isEmpty()) out.add(s.trim());
            }
        }
        java.util.List<String> fromItem = ImmersivePoster.collectArtworkAltTitles(item, null);
        if (!fromItem.isEmpty()) out.addAll(fromItem);
        return out.isEmpty() ? java.util.Collections.emptyList() : new java.util.ArrayList<>(out);
    }

    static ImmersivePoster.ResolvedWideResult resolveWideUncached(
            MainActivity a,
            Cms.Video item,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            String cacheKey,
            String fileName,
            File diskFile,
            String[] embyUrls,
            String overrideBackdrop,
            String overrideLogo,
            ImmersivePoster.LogoListener earlyLogoListener,
            java.util.List<String> altTitles) {
        String resolvedLogo = overrideLogo == null ? "" : overrideLogo;
        String resolvedBackdrop = overrideBackdrop == null ? "" : overrideBackdrop;

        ImmersivePoster.ArtworkBundle recheckBundle = ImmersivePoster.ARTWORK_BUNDLE_CACHE.get(cacheKey);
        boolean recheckAllowed =
                resolvedBackdrop.isEmpty()
                        || (recheckBundle != null
                                && resolvedBackdrop.equals(recheckBundle.backdropUrl));
        Bitmap memRecheck = recheckAllowed ? ImmersivePoster.WIDE_MEM_CACHE.get(cacheKey) : null;
        if (memRecheck != null && !memRecheck.isRecycled()) {
            if (recheckBundle != null) {
                String effLogo =
                        !resolvedLogo.isEmpty()
                                ? resolvedLogo
                                : (!recheckBundle.logoUrl.isEmpty()
                                        ? recheckBundle.logoUrl
                                        : TvClearLogoResolver.peekCachedLogoUrl(
                                                a, cleanTitle, cleanYear));
                return new ImmersivePoster.ResolvedWideResult(
                        memRecheck,
                        recheckBundle.backdropUrl,
                        effLogo,
                        recheckBundle.leftColor,
                        recheckBundle.rightColor);
            }
            if (resolvedLogo.isEmpty()) {
                resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
            }
            int c0 = HomeAmbient.sample(memRecheck, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(memRecheck, 1));
            return new ImmersivePoster.ResolvedWideResult(memRecheck, resolvedBackdrop, resolvedLogo, c0, c1);
        }

        // Keep an explicit binding's backdrop ahead of the media server's backdrop.
        ImmersivePoster.PriorityArtworkSelection<Bitmap> directHit =
                ImmersivePoster.resolveOverrideOrEmby(
                        resolvedBackdrop,
                        resolvedLogo,
                        embyUrls,
                        url -> ImmersiveMetadataScraper.downloadImageBytes(a, url, 2400),
                        url -> TvTmdbArtworkClient.fetchImageBytes(a, url, 2000, 2400),
                        ImmersivePoster::decodeWideBytes);
        if (directHit != null && directHit.wide != null && !directHit.wide.isRecycled()) {
            ImmersivePoster.writeFileBytesAtomically(diskFile, directHit.bytes);
            ImmersivePoster.WIDE_DISK_INDEX.put(fileName, Boolean.TRUE);
            ImmersivePoster.WIDE_MEM_CACHE.put(cacheKey, directHit.wide);
            resolvedBackdrop = directHit.backdropUrl;
            resolvedLogo = directHit.logoUrl;
            if (resolvedLogo.isEmpty()) {
                resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
            }
            if (resolvedLogo.isEmpty() && TvTmdbArtworkClient.hasValidApiKey(a)) {
                TvTmdbArtworkClient.ArtworkResult tmdb =
                        TvTmdbArtworkClient.resolveArtwork(
                                a, item, cleanTitle, cleanYear, likelyTvSeries, altTitles);
                if (tmdb != null && tmdb.hasLogo()) {
                    resolvedLogo = tmdb.logoUrl;
                    TvClearLogoResolver.rememberExternalLogoUrl(
                            cleanTitle, cleanYear, resolvedLogo);
                }
            }
            int c0 = HomeAmbient.sample(directHit.wide, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(directHit.wide, 1));
            ImmersivePoster.putArtworkBundle(
                    cacheKey,
                    new ImmersivePoster.ArtworkBundle(
                            resolvedBackdrop, resolvedLogo, c0, c1, System.currentTimeMillis()),
                    a,
                    true);
            return new ImmersivePoster.ResolvedWideResult(directHit.wide, resolvedBackdrop, resolvedLogo, c0, c1);
        }

        // Tier 1 + Tier 3 Concurrent Race:
        // Race item.backdrop IN PARALLEL with TMDB (when key configured) + Douban (W/R) + Bilibili
        // PGC so a slow or portrait-rejected item.backdrop never stalls Douban/Bilibili!
        final boolean hasTmdbKey = TvTmdbArtworkClient.hasValidApiKey(a);
        String itemBackdrop =
                item != null && item.backdrop != null
                        ? TvCuratedHome.normalizeDoubanImageUrl(item.backdrop, true)
                        : "";
        boolean validItemBackdrop =
                !itemBackdrop.isEmpty()
                        && Cms.isHttp(itemBackdrop)
                        && !TvClearLogoResolver.isPersonOrAvatarImageUrl(itemBackdrop);

        String directDoubanId = ImmersivePoster.extractDirectDoubanId(item);
        java.util.concurrent.CompletionService<CandidateWideHit> race =
                new java.util.concurrent.ExecutorCompletionService<>(ImmersivePoster.RACE_POOL);
        java.util.List<java.util.concurrent.Future<CandidateWideHit>> futures =
                new java.util.ArrayList<>(5);

        final java.util.concurrent.atomic.AtomicReference<String> earlyTmdbLogo =
                new java.util.concurrent.atomic.AtomicReference<>("");
        java.util.concurrent.Future<CandidateWideHit> tmdbFuture = null;
        if (hasTmdbKey) {
            tmdbFuture =
                    race.submit(
                            () -> {
                                TvTmdbArtworkClient.ArtworkResult tmdb =
                                        TvTmdbArtworkClient.resolveArtwork(
                                                a,
                                                item,
                                                cleanTitle,
                                                cleanYear,
                                                likelyTvSeries,
                                                altTitles);
                                if (tmdb == null) return null;
                                if (tmdb.hasLogo()) {
                                    earlyTmdbLogo.compareAndSet("", tmdb.logoUrl);
                                    TvClearLogoResolver.rememberExternalLogoUrl(
                                            cleanTitle, cleanYear, tmdb.logoUrl);
                                    TvClearLogoResolver.cacheExternalLogoAsync(
                                            a, cleanTitle, cleanYear, tmdb.logoUrl);
                                    if (earlyLogoListener != null) {
                                        earlyLogoListener.onLogoResolved(tmdb.logoUrl);
                                    }
                                }
                                String tmdbTag =
                                        tmdb.tmdbId != null && !tmdb.tmdbId.isEmpty()
                                                ? ("tmdb:" + tmdb.tmdbId)
                                                : "tmdb";
                                String tmdbImgUrl = tmdb.hasBackdrop()
                                        ? tmdb.backdropUrl
                                        : tmdb.seasonPosterUrl;
                                if (!tmdbImgUrl.isEmpty()) {
                                    byte[] data =
                                            TvTmdbArtworkClient.fetchImageBytes(
                                                    a, tmdbImgUrl, 2400, 3000);
                                    Bitmap bmp = ImmersivePoster.decodeWideBytes(data);
                                    if (bmp == null && !Thread.currentThread().isInterrupted()) {
                                        // One tolerant retry on the verified TMDB image before
                                        // ever falling back to Douban/CMS fuzzy sources.
                                        data =
                                                TvTmdbArtworkClient.fetchImageBytes(
                                                        a, tmdbImgUrl, 3200, 4500);
                                        bmp = ImmersivePoster.decodeWideBytes(data);
                                    }
                                    if (bmp != null) {
                                        return new CandidateWideHit(
                                                1, tmdbImgUrl, tmdb.logoUrl, data, bmp, tmdbTag);
                                    }
                                }
                                if (tmdb.hasLogo()) {
                                    return new CandidateWideHit(1, "", tmdb.logoUrl, null, null, tmdbTag);
                                }
                                return null;
                            });
            futures.add(tmdbFuture);
        }
        // Direct TMDB binding: when TMDB key is available, resolve TMDB synchronously first
        // so Douban/item.backdrop never flash first and jump to TMDB afterward.
        CandidateWideHit bestWideHit = null;
        if (hasTmdbKey && tmdbFuture != null) {
            try {
                CandidateWideHit tmdbHit =
                        tmdbFuture.get(5500L, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (tmdbHit != null) {
                    if (!tmdbHit.logoUrl.isEmpty() && resolvedLogo.isEmpty()) {
                        resolvedLogo = tmdbHit.logoUrl;
                    }
                    if (tmdbHit.wide != null && !tmdbHit.wide.isRecycled()) {
                        bestWideHit = tmdbHit;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (bestWideHit == null && validItemBackdrop) {
            final String directBdUrl = itemBackdrop;
            final int directPrio = hasTmdbKey ? 2 : 1;
            futures.add(
                    race.submit(
                            () -> {
                                byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, directBdUrl, 1900);
                                Bitmap bmp = ImmersivePoster.decodeWideBytes(data);
                                if (bmp != null) {
                                    return new CandidateWideHit(
                                            directPrio, directBdUrl, "", data, bmp);
                                }
                                return null;
                            }));
        }

        if (bestWideHit == null) {
        // Way A: Douban official W/R (direct ID skips subject_suggest; W/R probed in parallel!)
        futures.add(
                race.submit(
                        () -> {
                            Set<String> cands = new LinkedHashSet<>();
                            if (!directDoubanId.isEmpty()) {
                                ImmersiveMetadataScraper.collectDoubanOfficialPhotosById(
                                        directDoubanId, likelyTvSeries, cands);
                            } else {
                                ImmersiveMetadataScraper.collectVerifiedDoubanOfficialLandscape(
                                        cleanTitle,
                                        cleanYear,
                                        item.actor == null ? "" : item.actor,
                                        item.director == null ? "" : item.director,
                                        likelyTvSeries,
                                        cands);
                            }
                            return downloadFirstValidWideParallel(a, cands, 2, 1600, 3);
                        }));

        // Way B: Bilibili PGC horizontal_cover
        futures.add(
                race.submit(
                        () -> {
                            Set<String> cands = new LinkedHashSet<>();
                            ImmersiveMetadataScraper.collectVerifiedBilibiliHorizontalCovers(cleanTitle, cleanYear, cands);
                            return downloadFirstValidWideParallel(a, cands, 3, 1600, 2);
                        }));

        }
        long raceBudgetMs = hasTmdbKey ? 1800L : 2100L;
        long deadlineNs =
                System.nanoTime()
                        + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(raceBudgetMs);
        try {
            for (int i = 0; i < futures.size(); i++) {
                long remNs = deadlineNs - System.nanoTime();
                if (remNs <= 0L) break;
                java.util.concurrent.Future<CandidateWideHit> done =
                        race.poll(remNs, java.util.concurrent.TimeUnit.NANOSECONDS);
                if (done == null) break;
                try {
                    CandidateWideHit hit = done.get();
                    if (hit != null) {
                        if (!hit.logoUrl.isEmpty() && resolvedLogo.isEmpty()) {
                            resolvedLogo = hit.logoUrl;
                        }
                        if (hit.wide != null && !hit.wide.isRecycled()) {
                            if (bestWideHit == null) {
                                bestWideHit = hit;
                            } else if (hit.priority < bestWideHit.priority) {
                                if (bestWideHit.wide != null
                                        && !bestWideHit.wide.isRecycled()
                                        && bestWideHit.wide != hit.wide) {
                                    bestWideHit.wide.recycle();
                                }
                                bestWideHit = hit;
                            } else if (hit.wide != bestWideHit.wide) {
                                hit.wide.recycle();
                            }
                        }
                    }
                    if (resolvedLogo.isEmpty()) {
                        String earlyLogo = earlyTmdbLogo.get();
                        if (earlyLogo != null && !earlyLogo.isEmpty()) {
                            resolvedLogo = earlyLogo;
                        }
                    }
                    if (bestWideHit != null
                            && (!hasTmdbKey
                                    || bestWideHit.priority == 1
                                    || (tmdbFuture != null && tmdbFuture.isDone()))) {
                        break;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            for (java.util.concurrent.Future<CandidateWideHit> f : futures) {
                f.cancel(f != tmdbFuture);
            }
        }
        if (resolvedLogo.isEmpty()) {
            String earlyLogo = earlyTmdbLogo.get();
            if (earlyLogo != null && !earlyLogo.isEmpty()) {
                resolvedLogo = earlyLogo;
            }
        }

        // 1-hop Douban->TMDB cross-title bridge: when Chinese title alone missed TMDB backdrop or
        // ClearLogo, reuse Douban's verified foreign/original subTitle to query TMDB once.
        if (hasTmdbKey
                && (bestWideHit == null || resolvedLogo.isEmpty())
                && !Thread.currentThread().isInterrupted()) {
            java.util.List<String> doubanAlts = new java.util.ArrayList<>();
            java.util.Set<String> alreadyTried = new java.util.LinkedHashSet<>();
            if (altTitles != null) alreadyTried.addAll(altTitles);
            java.util.List<ImmersiveMetadataScraper.DoubanCandidate> dbCands =
                    ImmersiveMetadataScraper.findVerifiedDoubanSubjects(cleanTitle, cleanYear);
            for (ImmersiveMetadataScraper.DoubanCandidate cand : dbCands) {
                if (cand != null && !cand.subTitle.isEmpty() && alreadyTried.add(cand.subTitle)) {
                    doubanAlts.add(cand.subTitle);
                    if (doubanAlts.size() >= 2) break;
                }
            }
            if (!doubanAlts.isEmpty()) {
                TvTmdbArtworkClient.ArtworkResult tmdbAlt =
                        TvTmdbArtworkClient.resolveArtwork(
                                a, item, cleanTitle, cleanYear, likelyTvSeries, doubanAlts);
                if (tmdbAlt != null) {
                    if (resolvedLogo.isEmpty() && tmdbAlt.hasLogo()) {
                        resolvedLogo = tmdbAlt.logoUrl;
                        TvClearLogoResolver.rememberExternalLogoUrl(
                                cleanTitle, cleanYear, resolvedLogo);
                        TvClearLogoResolver.cacheExternalLogoAsync(
                                a, cleanTitle, cleanYear, resolvedLogo);
                        if (earlyLogoListener != null) {
                            earlyLogoListener.onLogoResolved(resolvedLogo);
                        }
                    }
                    if (bestWideHit == null && tmdbAlt.hasBackdrop()) {
                        byte[] data =
                                TvTmdbArtworkClient.fetchImageBytes(
                                        a, tmdbAlt.backdropUrl, 2400, 3000);
                        Bitmap bmp = ImmersivePoster.decodeWideBytes(data);
                        if (bmp != null) {
                            String altTag =
                                    tmdbAlt.tmdbId != null && !tmdbAlt.tmdbId.isEmpty()
                                            ? ("tmdb:" + tmdbAlt.tmdbId)
                                            : "tmdb";
                            bestWideHit =
                                    new CandidateWideHit(
                                            1, tmdbAlt.backdropUrl, resolvedLogo, data, bmp, altTag);
                        }
                    }
                }
            }
        }

        // Secondary fallback (Tier 3a): Douban clean 16:9 stills (type=S) ONLY if W/R & Bilibili
        // yielded none
        if (bestWideHit == null && !Thread.currentThread().isInterrupted()) {
            Set<String> stillCands = new LinkedHashSet<>();
            if (!directDoubanId.isEmpty()) {
                ImmersiveMetadataScraper.collectDoubanStillsById(directDoubanId, likelyTvSeries, stillCands);
            } else {
                ImmersiveMetadataScraper.collectVerifiedDoubanStillsFallback(
                        cleanTitle, cleanYear, likelyTvSeries, stillCands);
            }
            for (String u : stillCands) {
                if (Thread.currentThread().isInterrupted()) break;
                byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, u, 2000);
                Bitmap bmp = ImmersivePoster.decodeWideBytes(data);
                if (bmp != null) {
                    bestWideHit = new CandidateWideHit(4, u, resolvedLogo, data, bmp);
                    break;
                }
            }
        }

        // Tier 3b fallback: Parallel Bing China key-free HD landscape stills ONLY after official
        // Douban & Bilibili yielded none
        if (bestWideHit == null && !Thread.currentThread().isInterrupted()) {
            Set<String> bingCands = new LinkedHashSet<>();
            ImmersiveMetadataScraper.collectBingLandscapeFallback(cleanTitle, cleanYear, bingCands);
            CandidateWideHit bingHit = downloadFirstValidWideParallel(a, bingCands, 5, 1800, 3);
            if (bingHit != null && bingHit.wide != null && !bingHit.wide.isRecycled()) {
                bestWideHit =
                        new CandidateWideHit(
                                5, bingHit.backdropUrl, resolvedLogo, bingHit.bytes, bingHit.wide);
            }
        }

        if (resolvedLogo.isEmpty()) {
            resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
        }

        if (bestWideHit != null && bestWideHit.wide != null && !bestWideHit.wide.isRecycled()) {
            ImmersivePoster.writeFileBytesAtomically(diskFile, bestWideHit.bytes);
            ImmersivePoster.WIDE_DISK_INDEX.put(fileName, Boolean.TRUE);
            ImmersivePoster.WIDE_MEM_CACHE.put(cacheKey, bestWideHit.wide);
            resolvedBackdrop = bestWideHit.backdropUrl;
            int c0 = HomeAmbient.sample(bestWideHit.wide, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(bestWideHit.wide, 1));
            String hitSourceTag =
                    !bestWideHit.sourceTag.isEmpty() ? bestWideHit.sourceTag : "fallback";
            ImmersivePoster.putArtworkBundle(
                    cacheKey,
                    new ImmersivePoster.ArtworkBundle(
                            resolvedBackdrop,
                            resolvedLogo,
                            c0,
                            c1,
                            System.currentTimeMillis(),
                            hitSourceTag),
                    a,
                    true);
            return new ImmersivePoster.ResolvedWideResult(
                    bestWideHit.wide, resolvedBackdrop, resolvedLogo, c0, c1, hitSourceTag);
        }

        if (!resolvedLogo.isEmpty()) {
            int def = MobileDetailScreen.defaultAmbientForTitle(item.title);
            ImmersivePoster.putArtworkBundle(
                    cacheKey,
                    new ImmersivePoster.ArtworkBundle("", resolvedLogo, def, def, System.currentTimeMillis()),
                    a,
                    true);
            return new ImmersivePoster.ResolvedWideResult(null, "", resolvedLogo, def, def);
        }
        return null;
    }

    private static CandidateWideHit downloadFirstValidWideParallel(
            final MainActivity a,
            Set<String> candidates,
            final int priority,
            final int perReqTimeoutMs,
            int maxConcurrent) {
        if (candidates == null || candidates.isEmpty() || Thread.currentThread().isInterrupted()) {
            return null;
        }
        java.util.List<String> urls = new java.util.ArrayList<>(Math.max(1, maxConcurrent));
        for (String u : candidates) {
            if (u != null && !u.trim().isEmpty()) {
                urls.add(u.trim());
                if (urls.size() >= Math.max(1, maxConcurrent)) break;
            }
        }
        if (urls.isEmpty()) return null;
        if (urls.size() == 1) {
            String u = urls.get(0);
            byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, u, perReqTimeoutMs);
            Bitmap bmp = ImmersivePoster.decodeWideBytes(data);
            return bmp != null ? new CandidateWideHit(priority, u, "", data, bmp) : null;
        }
        java.util.concurrent.CompletionService<CandidateWideHit> cs =
                new java.util.concurrent.ExecutorCompletionService<>(ImmersivePoster.SUB_PROBE_POOL);
        java.util.List<java.util.concurrent.Future<CandidateWideHit>> futs =
                new java.util.ArrayList<>(urls.size());
        for (final String u : urls) {
            futs.add(
                    cs.submit(
                            () -> {
                                if (Thread.currentThread().isInterrupted()) return null;
                                byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, u, perReqTimeoutMs);
                                Bitmap bmp = ImmersivePoster.decodeWideBytes(data);
                                return bmp != null
                                        ? new CandidateWideHit(priority, u, "", data, bmp)
                                        : null;
                            }));
        }
        CandidateWideHit winner = null;
        long deadlineNs =
                System.nanoTime()
                        + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                                perReqTimeoutMs + 400L);
        try {
            for (int i = 0; i < futs.size(); i++) {
                long remNs = deadlineNs - System.nanoTime();
                if (remNs <= 0L) break;
                java.util.concurrent.Future<CandidateWideHit> done =
                        cs.poll(remNs, java.util.concurrent.TimeUnit.NANOSECONDS);
                if (done == null) break;
                try {
                    CandidateWideHit hit = done.get();
                    if (hit != null && hit.wide != null && !hit.wide.isRecycled()) {
                        if (winner == null) {
                            winner = hit;
                            break;
                        } else {
                            hit.wide.recycle();
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            for (java.util.concurrent.Future<CandidateWideHit> f : futs) {
                if (!f.isDone()) {
                    f.cancel(true);
                } else if (winner != null) {
                    try {
                        CandidateWideHit extra = f.get();
                        if (extra != null
                                && extra != winner
                                && extra.wide != null
                                && !extra.wide.isRecycled()
                                && extra.wide != winner.wide) {
                            extra.wide.recycle();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return winner;
    }

    private static final class CandidateWideHit {
        final int priority;
        final String backdropUrl;
        final String logoUrl;
        final byte[] bytes;
        final Bitmap wide;
        final String sourceTag;

        CandidateWideHit(
                int priority, String backdropUrl, String logoUrl, byte[] bytes, Bitmap wide) {
            this(priority, backdropUrl, logoUrl, bytes, wide, "");
        }

        CandidateWideHit(
                int priority,
                String backdropUrl,
                String logoUrl,
                byte[] bytes,
                Bitmap wide,
                String sourceTag) {
            this.priority = priority;
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.bytes = bytes;
            this.wide = wide;
            this.sourceTag = sourceTag == null ? "" : sourceTag.trim();
        }
    }
}
