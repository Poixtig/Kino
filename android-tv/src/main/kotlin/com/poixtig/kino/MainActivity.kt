// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Activity
import android.app.ActivityManager
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.Log
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.poixtig.kino.emby.EmbyLibrary
import com.poixtig.kino.glass.GlassworkSurface
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoImageBudget
import com.poixtig.kino.core.KinoLibraryHost
import com.poixtig.kino.core.KinoNavRouter
import com.poixtig.kino.core.KinoPlaybackHost
import com.poixtig.kino.core.KinoSourceHost
import com.poixtig.kino.core.KinoSourceRuntime
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.ArrayList
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Independent first native build. No original APK code or artwork is embedded. */
public class MainActivity : Activity(), KinoAppHost, KinoNavRouter, KinoPlaybackHost, KinoLibraryHost, KinoSourceHost {

    // ── KinoAppHost & KinoNavRouter contracts ────────────────────────────────
    override fun asActivity(): Activity = this
    override val uiHandler: Handler get() = ui
    override val workerExecutor: ExecutorService get() = worker
    override val artworkExecutor: ExecutorService get() = artwork
    override val artworkRequestList: MutableList<Future<*>> get() = artworkRequests
    override val bitmapCache: LruCache<String, Bitmap> get() = images
    override val hostPrefs: SharedPreferences get() = prefs
    override val isPrivateMode: Boolean get() = privateMode
    override val isReducedMotion: Boolean get() = reduced
    override val hostGeneration: Int get() = generation
    override val hostEngineEpoch: Int get() = engineEpoch
    override val hostRootView: FrameLayout? get() = root
    override val hostScrollView: ScrollView? get() = scroll
    override val hostBodyView: LinearLayout? get() = body
    override val isInHiddenFullscreenPlayback: Boolean
        get() = current != null && current!!.player && !miniMode && !controlsVisible
    override val isFullscreenVideoActive: Boolean
        get() = current != null && current!!.player && !miniMode && player != null
    override val isSwitchingPrivacy: Boolean
        get() = switchingPrivacy
    override fun handleQuickExitKey(event: KeyEvent?): Boolean = handleQuickExit(event)
    override val isPlaybackPrepared: Boolean get() = prepared
    override val isPlaybackPlaying: Boolean get() = playing
    override val isLivePlaybackActive: Boolean get() = isLive()
    override val activeAccountDialog: Dialog? get() = accountDialog
    override val activeAppDialog: Dialog? get() = appDialog
    override fun setActiveAppDialog(dialog: Dialog?) { appDialog = dialog as? AppDialog }
    override fun clearActiveAppDialog(dialog: Dialog) { if (appDialog === dialog) appDialog = null }
    override fun makeHostButton(label: String?, tag: String?, action: Runnable?): Button = button(label, tag, action)
    override fun makeNavButton(label: String?, tag: String?, action: Runnable): Button = navButton(label, tag, action)
    override fun attachPressFeedback(view: View) = pressFeedback(view)
    override fun ensureCompanionServerStarted() = KinoCompanionServer.start(this)
    override fun clearHomeDataCache() { homeData?.clear() }
    override fun subscriptionRecoveryHint(subId: String?): String =
        if (subId.isNullOrEmpty()) "" else multiSourceStore.recoveryHintFor(subId)
    override fun isTvMode(): Boolean = isTvDevice()
    override fun dpPx(value: Float): Int = dp(value)
    override fun hostWindowWidth(): Int = windowWidth()
    override fun hostWindowHeight(): Int = windowHeight()
    override fun showToast(message: String?) = toast(message)
    override fun refreshActiveScreen() = refresh()
    override fun navigateBack() = onBackPressed()
    override fun setTvInitialFocusView(view: View?) { tvInitialFocus = view }
    override fun findVisibleFocusableByTag(root: View?, tag: String): View? =
        Companion.findVisibleFocusableByTag(root, tag)
    override fun openSettingsScreen() = settings()
    override fun openSearchScreen(initialQuery: String?) = openSearch(initialQuery)
    override fun openHistoryScreen() = historyPage()
    override fun openSourcePickerOrImport() = chooseOrImport()
    override fun openImportSourceDialog() = importDialog()
    override fun refreshCurrentScreen() = refresh()
    override fun popBackScreen() = onBackPressed()

    // ── KinoPlaybackHost contract ────────────────────────────────────────────
    override fun getVideoSkipSeconds(site: Cms.Site?, video: Cms.Video?, intro: Boolean): Int =
        if (intro) PlaybackDialogs.getVideoIntro(this, site, video)
        else PlaybackDialogs.getVideoOutro(this, site, video)

    override fun setVideoSkipSeconds(site: Cms.Site?, video: Cms.Video?, intro: Boolean, seconds: Int) =
        PlaybackDialogs.setVideoSkip(this, site, video, intro, seconds)

    override fun attachPlaybackSubmenuDialog(dlg: Dialog): Boolean {
        val owner = playbackControls ?: return false
        owner.activeDialog?.dismiss()
        owner.activeDialog = dlg
        owner.dialogOpen = true
        owner.hideButtonTooltip(true)
        hideControls?.let { ui.removeCallbacks(it) }
        return true
    }

    override fun detachPlaybackSubmenuDialog(dlg: Dialog) {
        val owner = playbackControls ?: return
        if (owner.activeDialog === dlg) {
            owner.activeDialog = null
            owner.dialogOpen = false
            scheduleHide()
            if (controlsVisible) owner.restoreToolbarFocusAfterSubmenu()
        }
    }

    override fun isPlaybackActiveForVideo(video: Cms.Video?): Boolean =
        playbackControls != null && playbackControls?.video === video && playbackLayer != null

    override fun isAnyPlaybackActive(): Boolean =
        playbackControls != null && playbackLayer != null

    override fun switchPlaybackEpisode(site: Cms.Site, video: Cms.Video, line: Cms.Line, episode: Cms.Episode) =
        changeEpisode(site, video, line, episode, 0)

    override fun startPlaybackEpisode(site: Cms.Site, video: Cms.Video, line: Cms.Line, episode: Cms.Episode) {
        resumeAt = 0
        resolvePlayer(site, video, line, episode)
    }

    override val activeLiveSession: LiveSession? get() = liveSession

    override fun beginLiveDrawerOverlay() {
        if (controlsVisible) PlaybackController.showControls(this, false)
        playbackControls?.let { pc ->
            pc.dialogOpen = true
            pc.hideButtonTooltip(true)
        }
    }

    override fun endLiveDrawerOverlay() {
        playbackControls?.let { pc ->
            if (pc.activeDialog == null || pc.activeDialog?.isShowing != true) {
                pc.dialogOpen = false
            }
        }
    }

    override fun refreshLiveSession(session: LiveSession) = LivePreferences.refreshSession(this, session)

    override fun loadLiveFavorites(): Set<String> = LivePreferences.loadFavorites(this)

    override fun toggleLiveFavorite(channel: LiveCatalog.Channel): Boolean = LivePreferences.toggleFavorite(this, channel)

    override fun ensureLiveEpgGuideAsync(session: LiveSession, onUpdated: () -> Unit) =
        LiveController.ensureEpgGuideAsync(this, session, Runnable { onUpdated() })

    override fun playLiveChannel(source: LiveCatalog.Source, channel: LiveCatalog.Channel, stream: LiveCatalog.Stream?) =
        LiveController.playLive(this, source, channel, stream)

    override fun chooseLiveStream() = LiveController.chooseLiveStream(this)

    override fun showLiveOrderQrDialog(groupName: String, channels: List<LiveCatalog.Channel>, onUpdated: () -> Unit) =
        TvLiveChannelDrawer.showOrderQrDialog(this, groupName, channels, Runnable { onUpdated() })

    // ── KinoLibraryHost & KinoSourceHost contracts ───────────────────────────
    override val currentConfig: Cms.Config? get() = config

    override fun presentRootView(nextRoot: FrameLayout?, preserveRetainedHome: Boolean) =
        presentRoot(nextRoot, preserveRetainedHome)

    override fun openVideoListing(site: Cms.Site, video: Cms.Video) = openListing(site, video)

    override fun showCloudSyncDialog(onSynced: () -> Unit) = CloudSyncDialog.show(this, Runnable { onSynced() })

    override fun removeWatchHistoryEntry(key: String, onRemoved: () -> Unit) =
        removeWatchHistory(key, Runnable { onRemoved() })

    override fun notifyHistoryDeleted(key: String) = CloudSyncDialog.onHistoryDeleted(this, key)

    override fun collectUserSearchableSites(): List<Cms.Site> = TvDetailHost.collectUserSearchableSites(this)

    override fun fetchAllSourceSearchPage(
        searchContext: TvSearchContext,
        site: Cms.Site,
        keyword: String,
        page: Int,
    ): Cms.Listing = TvNativeCheckClient.fetchPage(this, searchContext, site, keyword, page)

    override fun armLanAccountBridge() {
        ensureProxy(config)
        TvLanConfigBridge.arm(
            application,
            config,
            CspEngine::proxy,
            ProxyAddress.port,
            TvLanConfigBridge.DEFAULT_ARM_MS,
        )
    }

    override fun showDriveAccountMenu(spec: AccountPanel.DriveSpec, onRefreshed: () -> Unit) =
        AccountPanelDriveRoutingSupport.showDriveCardMenu(
            this,
            null,
            spec,
            AccountPanel.findConfigCenterSite(this),
            Runnable { onRefreshed() },
            null,
        )

    override fun showNetdiskRemoteConfig(onRefreshed: () -> Unit) =
        TvRemoteConfigDialog.show(this, Runnable { onRefreshed() }, "netdisk")

    override fun isDriveAccountLoggedIn(specKey: String): Boolean = AccountPanel.isDriveLoggedIn(this, specKey)

    override fun registerActiveAccountDialog(dlg: Dialog) { accountDialog = dlg }

    override fun clearActiveAccountDialog(dlg: Dialog) { if (accountDialog === dlg) accountDialog = null }

    override fun obtainSourcePickerSnapshot(): SourcePicker.PickerSnapshot =
        KinoSourcePickerSnapshotCache.obtainSnapshot(this)

    override fun reorderSourceSites(ordered: List<Cms.Site>): Boolean =
        SourceSiteManager.reorderSitesProgrammatic(this, ordered)

    override fun removeSourceSites(sites: List<Cms.Site>): Int =
        SourceSiteManager.removeSitesProgrammatic(this, sites)

    override fun setSourceSitesGroup(sites: List<Cms.Site>, group: String): Int =
        SourcePicker.setSiteGroupProgrammatic(this, sites, group)

    override fun handleSourceSiteSelected(
        dlg: Dialog,
        origin: SourcePicker.Origin?,
        row: SourcePicker.SiteRow,
        activeGroup: String,
    ) = KinoSourcePickerSubscriptionActions.handleSiteCardSelected(this, dlg, origin, null, row, activeGroup)

    override fun showSourceReorderDialog() = SourceSiteManager.showReorderModeDialog(this, config, null)

    override fun showSourceCleanDialog(onDone: () -> Unit) = TvSourceHealthTools.showCleanDialog(this, Runnable { onDone() })

    override fun showSourceVerifyDialog(onDone: () -> Unit) = TvSourceHealthTools.showVerifyDialog(this, Runnable { onDone() })

    override fun openImportSourceModal() = importDialog()

    override fun showSourceWarehousesDialog() = KinoSourcePickerDepotDialogs.showWarehouses(this)

    override fun showLegacySavedConfigsDialog() = KinoSourcePickerDepotDialogs.showLegacySavedConfigs(this)

    override fun showRestoreRemovedSourcesDialog() {
        config?.let { cfg -> SourceSiteManager.showRestoreRemovedDialog(this, cfg) }
    }

    override fun registerActiveSourceDialog(dlg: Dialog) { sourceDialog = dlg }

    override fun clearActiveSourceDialog(dlg: Dialog) { if (sourceDialog === dlg) sourceDialog = null }

    @JvmField val ui: Handler = Handler(Looper.getMainLooper())
    @JvmField val worker: ExecutorService = boundedTvPool(4, "tv-worker")
    @JvmField val pageWorker: ExecutorService = boundedTvPool(3, "tv-page")
    @JvmField val details: ExecutorService = boundedTvPool(4, "tv-details")
    @JvmField internal val detailCache: DetailCache = DetailCache()
    @JvmField val detailFlights: SingleFlight<String> = SingleFlight()
    @JvmField var detailPrefetch: Future<*>? = null
    @JvmField val pageRequests: MutableList<Future<*>> = ArrayList()
    @JvmField val artwork: ExecutorService = boundedTvPool(10, "tv-artwork")
    @JvmField val artworkRequests: MutableList<Future<*>> = ArrayList()
    @JvmField val phoneticWork: ExecutorService = boundedTvPool(1, "tv-phonetic")
    @JvmField val phoneticInitScheduled: AtomicBoolean = AtomicBoolean(false)
    @JvmField val pendingTitles: LinkedHashSet<String> = LinkedHashSet()
    @JvmField val learnPendingTitles: Runnable = Runnable { learnPendingTitles() }

    fun learnPendingTitles() {
        SourceController.learnPendingTitles(this)
    }

    @JvmField internal var updateScreen: UpdateScreen? = null
    @JvmField
    val automaticUpdate: Runnable =
        object : Runnable {
            override fun run() {
                if (!foreground) return
                if (!layoutReady ||
                    isOwnModalDialogShowing() ||
                    (lastUserInteractionUptimeMs > 0L &&
                        SystemClock.uptimeMillis() - lastUserInteractionUptimeMs < 3500L)
                ) {
                    ui.postDelayed(this, 4000)
                    return
                }
                if (current != null && current!!.home && appDialog == null) {
                    val updates = UpdateManager.get(this@MainActivity)
                    updates.automatic()
                    if (updates.consumeNotice()) toast("发现新版，可在设置 → 软件更新查看")
                }
                ui.postDelayed(this, 60000)
            }
        }
    @JvmField internal var playbackLoading: PlaybackLoading? = null
    @JvmField var playbackLoadingFocus: View? = null
    @JvmField var playbackResolveSerial = 0
    @JvmField var activeDanmuContext: DanmuOwnership.RequestContext? = null
    @JvmField internal val tvSourceCheck: TvSourceCheck = TvSourceCheck()
    @JvmField var searchScreen: GlobalSearchScreen? = null
    @JvmField var sourceDialog: Dialog? = null
    @JvmField var accountDialog: Dialog? = null
    @JvmField var activePickerOrigin: SourcePicker.Origin? = null
    @JvmField
    internal val loadingGuard: HomeSourceSwitchAnchor.LoadingGuardTracker =
        HomeSourceSwitchAnchor.LoadingGuardTracker()
    @JvmField var magnetStream: MagnetStream? = null
    @JvmField @Volatile var phonetic: PhoneticSearchIndex? = null
    @JvmField val phoneticReady: CountDownLatch = CountDownLatch(1)
    lateinit var configStore: ConfigStore
    lateinit var multiSourceStore: TvMultiSourceStore
    @JvmField internal var phoneConfig: PhoneConfigDialog? = null
    @JvmField var liveSession: LiveSession? = null
    @JvmField val tuneLiveNumber: Runnable = Runnable { commitLiveNumber() }
    @JvmField var pendingLiveStep: Runnable? = null
    @JvmField var localProxy: LocalProxy? = null
    @JvmField var webResolver: WebResolver? = null
    @JvmField var playbackControls: PlaybackControls? = null
    @JvmField internal var markerHost: TvMarkerHost? = null
    @JvmField var activeLine: Cms.Line? = null
    @JvmField var activeEpisode: Cms.Episode? = null
    @JvmField var resumeAt = 0
    @JvmField var playingBookmark: WatchHistory.Entry? = null
    @JvmField var pendingRestoreHistoryKey = ""
    @JvmField var pendingRestoreTitle = ""
    @JvmField var pendingRestoreEpisode = ""
    @JvmField var historyFallbackBookmark: WatchHistory.Entry? = null
    @JvmField var historyFallbackInFlight = false
    @JvmField var pendingHistoryMigration: WatchHistory.PendingMigration? = null
    @JvmField var deferPlayingBookmarkUntilMigrationCommit = false
    @JvmField var lastBookmarkSave = 0L
    @JvmField val back: ArrayDeque<Screen> = ArrayDeque()
    @JvmField
    val images: LruCache<String, Bitmap> =
        object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
            override fun sizeOf(k: String, b: Bitmap): Int = b.byteCount
        }
    @JvmField internal val homeKeys: HomeKeyTracker = HomeKeyTracker()
    @JvmField var shortcutScreen: Screen? = null

    fun newGlassBackdropRoot(): FrameLayout =
        MainActivitySurfaceSupport.GlassFreezeFrameLayout(this, glassFreezeController)

    @JvmField
    internal val glassFreezeController: MainActivitySurfaceSupport.GlassFreezeController =
        MainActivitySurfaceSupport.GlassFreezeController { invalidateGlassBackdrop() }

    private fun invalidateGlassBackdrop() {
        root?.let { GlassworkSurface.invalidateBackdrop(it) }
    }

    @JvmField var pendingDetailOrigin: Rect? = null
    @JvmField var activeTransition: PlayerTransitionHelper.TransitionHandle? = null
    @JvmField var pendingPlayerTransition = false
    @JvmField var transitionSerial = 0
    @JvmField val savedOnboardingFocusability: MutableMap<ViewGroup, Int> = IdentityHashMap()
    @JvmField val savedOnboardingViewFocusable: MutableMap<View, Boolean> = IdentityHashMap()
    @JvmField var startupCreatedAt = 0L
    @JvmField var startupFirstFrameAt = 0L
    @JvmField var startupReadMs = 0L
    @JvmField var startupNavigationAt = 0L
    @JvmField var startupContentAt = 0L
    @JvmField var startupSourceStartMs = 0L
    @JvmField var startupCuratedBuildMs = 0L
    @JvmField var startupDramaCards = 0
    @JvmField var startupCacheWaitMs = 0L
    @JvmField var startupBuildMs = 0L
    @JvmField internal var startupHomeCache: HomeScreen.StartupCache? = null
    @JvmField var pendingStartupHome: Runnable? = null
    private var startupSourceThread: Thread? = null
    @JvmField var startupResumed = false
    @JvmField @Volatile var codecWarmupAllowed = false
    @JvmField var attachedScalePercent = 0
    @JvmField internal var homeAmbient: HomeAmbient? = null
    @JvmField internal var homeDock: HomeDock? = null
    @JvmField var root: FrameLayout? = null
    @JvmField var body: LinearLayout? = null
    @JvmField var scroll: ScrollView? = null
    @JvmField var current: Screen? = null
    @JvmField var config: Cms.Config? = null
    lateinit var prefs: SharedPreferences
    @JvmField var privateMode = false
    @JvmField var switchingPrivacy = false

    private fun scopePrivateDir(base: File): File {
        if (!privateMode) return base
        val scoped = File(base, "private-space")
        scoped.mkdirs()
        return scoped
    }

    override fun getFilesDir(): File = scopePrivateDir(super.getFilesDir())

    override fun getCacheDir(): File = scopePrivateDir(super.getCacheDir())

    @JvmField var pendingStorageAction: Runnable? = null

    fun superCheckSelfPermission(permission: String): Int = super.checkSelfPermission(permission)

    fun superStartActivity(intent: Intent?, options: Bundle?) {
        super.startActivity(intent, options)
    }

    fun hasFullStoragePermission(): Boolean = KinoMainStoragePermissions.hasFullStoragePermission(this)

    fun hasLegacyStorageWritePermission(): Boolean =
        KinoMainStoragePermissions.hasLegacyStorageWritePermission(this)

    fun storagePermissionStatusText(): String =
        KinoMainStoragePermissions.storagePermissionStatusText(this)

    fun requestRuntimeStoragePermission(onAfter: Runnable?) {
        KinoMainStoragePermissions.requestRuntimeStoragePermission(this, onAfter)
    }

    fun openTvStoragePermissionSettings(): Boolean =
        KinoMainStoragePermissions.openTvStoragePermissionSettings(this)

    fun ensureStoragePermissionForNetdisk(proceed: Runnable?) {
        KinoMainStoragePermissions.ensureStoragePermissionForNetdisk(this, proceed)
    }

    override fun startActivity(intent: Intent?, options: Bundle?) {
        if (intent != null && Intent.ACTION_VIEW == intent.action && intent.data != null) {
            val rawUrl = intent.dataString
            if (TvLanConfigBridge.isLocalProxyConfigUrl(rawUrl)) {
                ui.post { showLanProxyConfigQr(rawUrl, "手机扫码网页配置") }
                return
            }
        }
        if (intent != null && isManageAllFilesAction(intent.action)) {
            try {
                if (intent.resolveActivity(packageManager) != null) {
                    super.startActivity(intent, options)
                    return
                }
            } catch (_: Throwable) {
            }
            if (openTvStoragePermissionSettings()) {
                return
            }
        }
        try {
            super.startActivity(intent, options)
        } catch (err: ActivityNotFoundException) {
            AppLog.w("MainActivity", "startActivity blocked/unhandled: ${err.message}", null)
            toast("系统未找到可处理该操作的应用")
        } catch (err: SecurityException) {
            AppLog.w("MainActivity", "startActivity blocked/unhandled: ${err.message}", null)
            toast("系统未找到可处理该操作的应用")
        }
    }

    fun showLanProxyConfigQr(rawUrl: String?, title: String?) {
        KinoMainStoragePermissions.showLanProxyConfigQr(this, rawUrl, title)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        KinoMainStoragePermissions.handlePermissionsResult(this, requestCode, grantResults)
    }

    override fun checkSelfPermission(permission: String): Int {
        if (CspEngine.isStoragePermission(permission) && CspEngine.hasGrantedAllFilesAccess()) {
            return PackageManager.PERMISSION_GRANTED
        }
        return super.checkSelfPermission(permission)
    }

    override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
        if (CspEngine.isStoragePermission(permission) && CspEngine.hasGrantedAllFilesAccess()) {
            return PackageManager.PERMISSION_GRANTED
        }
        return super.checkPermission(permission, pid, uid)
    }

    @JvmField var reduced = false
    @JvmField var prepared = false
    @JvmField var playing = false
    @JvmField var foreground = false
    @JvmField var generation = 0
    @JvmField var playbackSessionId = 0
    @JvmField var stoppedTvPlayback: PlaybackController.StoppedPlayback? = null
    @JvmField var blackScreenRecoveryCount = 0
    @JvmField internal var playbackOutputState: PlaybackOutputState? = null
    @JvmField val engines: LinkedHashMap<String, SourceEngine> = LinkedHashMap(16, 0.75f, true)
    @JvmField val engineInitializations: SingleFlight<SourceEngine> = SingleFlight()
    @JvmField
    internal val homeData: MutableMap<String, HomeScreen.Snapshot> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, HomeScreen.Snapshot>(16, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, HomeScreen.Snapshot>?
                ): Boolean = size > MAX_HOME_SNAPSHOTS
            }
        )
    @JvmField internal var appDialog: AppDialog? = null
    @JvmField var playbackLayer: FrameLayout? = null
    @JvmField internal var miniDetails: MiniDetails? = null
    @JvmField var miniMode = false
    @JvmField var changingMiniEpisode = false
    @JvmField var playerOverlay: FrameLayout? = null
    @JvmField var quietResolveGeneration = -1
    @JvmField var controlsVisible = true
    @JvmField var playerLocked = false
    @JvmField var hideControls: Runnable? = null
    @JvmField var hideLockButton: Runnable? = null
    @JvmField internal var playerChrome: PlayerChrome? = null
    @JvmField var player: MoviePlayer? = null
    @JvmField var embyReporter: EmbyLibrary.Reporter? = null
    @JvmField var configOrigin = ""
    @JvmField var playStatus: TextView? = null
    @JvmField var playClock: TextView? = null
    @JvmField internal val seekGesture: SeekGesture = SeekGesture()
    @JvmField var seekStatus = ""
    @JvmField var seekLightCapsuleMode = false
    @JvmField var seekGestureSerial = 0
    @JvmField var suppressBackUpAfterSeekCancel = false
    @JvmField var activeSeekKeyCode = 0
    @JvmField
    val seekPulse: Runnable =
        object : Runnable {
            override fun run() {
                if (!seekGesture.active) return
                if (player == null ||
                    !prepared ||
                    current == null ||
                    !current!!.player ||
                    miniMode ||
                    !foreground
                ) {
                    finishSeek(false)
                    return
                }
                seekGesture.advance(SystemClock.uptimeMillis())
                previewSeek()
                if (!seekLightCapsuleMode) {
                    scheduleHide()
                }
                ui.postDelayed(this, 100)
            }
        }

    public class Screen(@JvmField var render: Runnable?) {
        @JvmField var focus: String? = null
        @JvmField var homeReturnFocus: String? = null
        @JvmField var scroll = 0
        @JvmField var episodeFocus = -1
        @JvmField var episodeFocusLine = ""
        @JvmField val selection: EpisodeSelection = EpisodeSelection()
        @JvmField var player = false
        @JvmField var home = false
        @JvmField var explicitlySelectedHomeSite: String? = null
        @JvmField internal var homeState: HomeScreen.State? = null
        @JvmField internal var retainedHome: HomeScreen? = null
        @JvmField var retainedSearch: GlobalSearchScreen? = null
        @JvmField var retainedDetailRoot: FrameLayout? = null
        @JvmField var retainedDetailFocus: View? = null

        /** True while a listing redirect (folder / action / cross-search) has not drawn a page. */
        @JvmField var redirect = false
    }

    /** Opens a list card without leaving an invisible redirect page in the back stack. */
    fun openListing(s: Cms.Site?, v: Cms.Video?) {
        if (v == null) return
        TvEpisodeFirstPaint.fromClick { routeListing(s, v) }
    }

    private fun routeListing(s: Cms.Site?, v: Cms.Video) {
        if ("folder".equals(v.tag, ignoreCase = true)) {
            open(Screen { videos(s, v.id, v.title, 1, null) }, true)
            return
        }
        if (shouldOpenAsTvCuratedDetail(isTvDevice(), s, v)) {
            TvDetailHost.openCurated(this, toCuratedDetailVideo(v))
            return
        }
        if (!v.action.isNullOrEmpty()) {
            sourceAction(s, v.action)
            return
        }
        if ("action".equals(v.tag, ignoreCase = true) && !v.id.isNullOrEmpty()) {
            sourceAction(s, v.id)
            return
        }
        if (v.id != null && v.id.startsWith("msearch:")) {
            crossSearch(Cms.searchTitle(v))
            return
        }
        if (SourceController.isConfigOrNetdiskActionCard(s, v)) {
            SourceController.sourceAction(this, s, v.id, true)
            return
        }
        open(Screen { detail(s, v) }, true)
    }

    /**
     * Called by a detail redirect that will not draw its own page. Restores the page underneath so
     * Back never re-runs the redirect forever.
     */
    fun dropRedirect() {
        if (current != null && current!!.redirect && back.isNotEmpty()) current = back.pop()
    }

    /**
     * Detail pages reached for a folder, action or cross-search card hand over to the real page.
     * The invisible detail screen is removed first, so Back returns to the list instead of
     * re-opening the folder in a loop.
     */
    fun redirectListing(s: Cms.Site?, v: Cms.Video?): Boolean {
        if (!isRedirectListing(v) && !SourceController.isConfigOrNetdiskActionCard(s, v)) {
            return false
        }
        current?.redirect = true
        if (back.isEmpty() && v != null && "folder".equals(v.tag, ignoreCase = true)) {
            open(Screen { videos(s, v.id, v.title, 1, null) }, false)
            return true
        }
        dropRedirect()
        openListing(s, v)
        return true
    }

    fun interface Work<T> {
        @Throws(Exception::class)
        fun run(): T
    }

    public fun interface Done<in T> {
        @Throws(Exception::class)
        fun accept(value: T)
    }

    @JvmField var layoutReady = false
    @JvmField var layoutIntro = false
    @JvmField var usableWidth = 0
    @JvmField var usableHeight = 0
    @JvmField var formFactor = TvLayoutPolicy.FORM_TV

    private var lowRamTvCached: Boolean? = null

    fun isTvDevice(): Boolean = true

    override fun isLowRamTv(): Boolean {
        var cached = lowRamTvCached
        if (cached == null) {
            var lowRam = false
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                if (am != null) {
                    lowRam =
                        GlobalSearchScreen.isLowRamMemoryClass(
                            am.isLowRamDevice,
                            am.memoryClass,
                            Runtime.getRuntime().maxMemory()
                        )
                }
            } catch (_: Exception) {
            }
            cached = lowRam
            lowRamTvCached = cached
        }
        return cached
    }

    fun isPortrait(): Boolean = TvLayoutPolicy.isPortrait(windowWidth(), windowHeight())

    fun useBottomDock(): Boolean =
        TvLayoutPolicy.useBottomDock(windowWidth(), windowHeight(), formFactor)

    fun useTopDock(): Boolean = !useLeftDock()

    fun useLeftDock(): Boolean = ::prefs.isInitialized && prefs.getInt(Prefs.TV_NAVIGATION_MODE, 0) == 1

    fun navigationBarHeight(): Int = 0

    fun windowWidth(): Int =
        if (usableWidth > 0) usableWidth else resources.displayMetrics.widthPixels

    fun windowHeight(): Int =
        if (usableHeight > 0) usableHeight else resources.displayMetrics.heightPixels

    override fun attachBaseContext(base: Context) {
        val screen = DisplayMetrics()
        (base.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
            .defaultDisplay
            .getMetrics(screen)
        val detectedForm =
            detectFormFactor(base, screen.widthPixels, screen.heightPixels, screen.densityDpi)
        formFactor = detectedForm
        val percent = base.getSharedPreferences(Prefs.FILE, 0).getInt(Prefs.UI_SCALE_PERCENT, 100)
        attachedScalePercent = percent
        val hint = viewportHint
        if (hint != null && hint[0] == screen.widthPixels && hint[1] == screen.heightPixels) {
            screen.widthPixels = hint[2]
            screen.heightPixels = hint[3]
        }
        val layout = Configuration(base.resources.configuration)
        layout.densityDpi =
            TvLayoutPolicy.deviceDensityDpi(
                screen.widthPixels,
                screen.heightPixels,
                percent,
                detectedForm
            )
        val density = layout.densityDpi / 160f
        if (detectedForm == TvLayoutPolicy.FORM_TV) {
            layout.screenWidthDp = (max(screen.widthPixels, screen.heightPixels) / density).roundToInt()
            layout.screenHeightDp = (min(screen.widthPixels, screen.heightPixels) / density).roundToInt()
        } else {
            layout.screenWidthDp = (screen.widthPixels / density).roundToInt()
            layout.screenHeightDp = (screen.heightPixels / density).roundToInt()
        }
        layout.smallestScreenWidthDp = min(layout.screenWidthDp, layout.screenHeightDp)
        super.attachBaseContext(base.createConfigurationContext(layout))
    }

    override fun onCreate(b: Bundle?) {
        setTheme(R.style.AppTheme)
        super.onCreate(b)
        startupCreatedAt = SystemClock.elapsedRealtime()
        window?.setFormat(PixelFormat.RGBA_8888)
        privateMode = PrivacySpace.active
        if (privateMode) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        activeActivity = this
        installPluginCrashGuard()
        requestedOrientation =
            if (isTvDevice()) {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_USER
            }
        configStore = ConfigStore(filesDir)
        multiSourceStore = TvMultiSourceStore(filesDir)
        @Suppress("DEPRECATION")
        window?.decorView?.systemUiVisibility = 5894
        val sp = getSharedPreferences(if (privateMode) "movie-private" else Prefs.FILE, MODE_PRIVATE)
        prefs = sp
        com.poixtig.kino.core.KinoSettingsRepository.bindPreferences(sp)
        CrashReportStore.noteExitState(this, CrashReportStore.ExitPhase.STARTUP, -1, -1)
        // Keep the watch guard tiny and ordered with onPause/onDestroy cleanup. The actual
        // restore, recursive cache cleanup, reads and subscription parsing run on a worker.
        com.poixtig.kino.core.KinoHttpClient.configureDiskCache(java.io.File(cacheDir, "okhttp_http_cache"), 32L * 1024 * 1024)
        val priorBootCrashes = recordStartupBootGuard(cacheDir)
        reduced = sp.getBoolean(Prefs.REDUCED, false)
        // Defer heavy cold-start pinyin/YAML parsing past initial TV navigation and any open
        // modal picker so worker & GC never starve the UI/RenderThread during cold opens.
        val deferredPhonetic =
            object : Runnable {
                private var deferCount = 0

                override fun run() {
                    if (isFinishing || isDestroyed) return
                    if (isOwnModalDialogShowing() || (isRecentlyInteracting(3500L) && deferCount < 6)) {
                        deferCount++
                        ui.postDelayed(this, 2500L)
                        return
                    }
                    ensurePhoneticInitialized()
                }
            }
        ui.postDelayed(deferredPhonetic, 5500L)
        layoutIntro = b == null || b.getBoolean("layout_initial_launch", false)
        if (b != null) {
            pendingRestoreHistoryKey = b.getString("kino_restore_history_key", "") ?: ""
            pendingRestoreTitle = b.getString("kino_restore_title", "") ?: ""
            pendingRestoreEpisode = b.getString("kino_restore_episode", "") ?: ""
        }
        val initialRoot = newGlassBackdropRoot()
        root = initialRoot
        initialRoot.setBackgroundColor(DARK)
        presentRoot(initialRoot, false)
        if (isTvDevice()) {
            observeStartupDraw()
            TvFocusSound.prewarm(this)
            initialRoot.viewTreeObserver.addOnGlobalFocusChangeListener { oldFocus, newFocus ->
                TvFocusSound.onFocusMoved(this@MainActivity, oldFocus, newFocus)
            }
        }
        initialRoot.addOnLayoutChangeListener(
            object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    view: View,
                    l: Int,
                    t: Int,
                    r: Int,
                    bottom: Int,
                    ol: Int,
                    ot: Int,
                    or: Int,
                    ob: Int
                ) {
                    val width = r - l
                    val height = bottom - t
                    if (width <= 0 || height <= 0) return
                    view.removeOnLayoutChangeListener(this)
                    usableWidth = width
                    usableHeight = height
                    val expected =
                        TvLayoutPolicy.deviceDensityDpi(
                            width,
                            height,
                            sp.getInt(Prefs.UI_SCALE_PERCENT, 100),
                            formFactor
                        )
                    if (viewportHint == null && expected != resources.displayMetrics.densityDpi) {
                        val display = DisplayMetrics()
                        @Suppress("DEPRECATION")
                        windowManager.defaultDisplay.getMetrics(display)
                        viewportHint = intArrayOf(display.widthPixels, display.heightPixels, width, height)
                        recreate()
                        return
                    }
                    // Resolving enabled sources gates every actionable home entry. The
                    // general worker pool runs at background priority alongside cache jobs.
                    startupSourceThread =
                        Thread(
                            {
                                try {
                                    Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
                                } catch (_: SecurityException) {
                                    // Some vendor builds keep the priority inherited from UI thread.
                                }
                                loadStartupSources(priorBootCrashes)
                            },
                            "tv-startup-sources"
                        ).also { it.start() }
                }
            }
        )
    }

    private fun loadStartupSources(priorBootCrashes: Int) {
        KinoMainSourceBootstrap.loadStartupSources(this, priorBootCrashes)
    }

    fun openStartupHomeIfResumed() {
        if (!startupResumed || pendingStartupHome == null || isFinishing || isDestroyed) return
        val ready = pendingStartupHome!!
        pendingStartupHome = null
        ready.run()
        if (pendingRestoreHistoryKey.isNotEmpty()) {
            ui.postDelayed({ offerProcessDeathResumeIfNeeded() }, 650L)
        }
    }

    private fun offerProcessDeathResumeIfNeeded() {
        KinoMainStartupAndCrashGuard.offerProcessDeathResumeIfNeeded(this)
    }

    fun finishStartup(priorBootCrashes: Int) {
        val sp = prefs ?: return
        if (!sp.getBoolean("tv_top_nav_default_v1", false)) {
            val migration = sp.edit()
            if (!sp.contains(Prefs.TV_NAVIGATION_MODE)) {
                migration.putInt(Prefs.TV_NAVIGATION_MODE, 0).putInt(Prefs.TV_DOCK_POSITION, 1)
            }
            migration.putBoolean("tv_top_nav_default_v1", true).apply()
        }
        WatchHistory.historyCorrupted = sp.getBoolean(WatchHistory.CORRUPTED_PREF, false)
        if (WatchHistory.historyCorrupted) {
            ui.post { toast("检测到观看历史数据损坏，已自动备份至本地。为保护数据，已暂停历史更新与云端覆盖。") }
        }
        reduced = sp.getBoolean(Prefs.REDUCED, false)
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memClass = am.memoryClass
                images.resize(ImageDecodePolicy.cacheBytes(memClass))
                KinoImageBudget.registerTrimHandler { level -> ImageLoader.trimMemory(this, level) }
                ImmersivePoster.applyMemoryBudget(memClass)
                val artPool = artwork as? ThreadPoolExecutor
                if (artPool != null) {
                    val lowRam =
                        GlobalSearchScreen.isLowRamMemoryClass(
                            am.isLowRamDevice,
                            memClass,
                            Runtime.getRuntime().maxMemory()
                        )
                    resizeStartupArtworkPool(artPool, if (lowRam) 8 else 12)
                }
            }
            if (isTvDevice()) {
                ImageLoader.prewarmDiskIndexAsync(this)
                ImmersivePoster.prewarmDiskIndexAsync(this)
            }
        } catch (_: Exception) {
        }
        val crashedSite = sp.getString(Prefs.LOADING_SITE, "")
        val recoveredFromCrash = !crashedSite.isNullOrEmpty()
        if (recoveredFromCrash || priorBootCrashes >= 2) {
            val selected = sp.getString(Prefs.SELECTED_SITE, "")
            if (HomeScreen.canRestoreDeferredLibrary(
                    isTvDevice() && !privateMode,
                    config,
                    selected,
                    crashedSite
                )
            ) {
                // The public home can show this source without executing the failed operation.
                sp.edit().putString(Prefs.LOADING_SITE, "").apply()
            } else {
                clearRecoveredCrashSite(sp)
            }
        }
        if (!reduced && !recoveredFromCrash && priorBootCrashes == 0 && config != null) {
            val savedKey = sp.getString(Prefs.SELECTED_SITE, "")
            if (!savedKey.isNullOrEmpty()) {
                for (s in config!!.sites) {
                    if (s != null &&
                        savedKey == s.key &&
                        available(s) &&
                        shouldPrewarmSiteOnStartup(s)
                    ) {
                        worker.execute {
                            try {
                                engine(s)
                            } catch (_: Throwable) {
                            }
                        }
                        break
                    }
                }
            }
        }
        val buildStart = SystemClock.elapsedRealtime()
        open(Screen { home() }, false)
        startupBuildMs = SystemClock.elapsedRealtime() - buildStart
        startupHomeCache = null
        layoutReady = true
        ui.postDelayed({ clearStartupBootGuard(cacheDir) }, 3500)
        ui.postDelayed(
            {
                if (isFinishing || isDestroyed) return@postDelayed
                if (!reduced && !recoveredFromCrash && priorBootCrashes < 2) {
                    prewarmSearchSourcesOnStartup()
                }
            },
            1400L
        )
        ui.postDelayed(
            {
                if (isFinishing || isDestroyed) return@postDelayed
                worker.execute { MagnetStream.cleanStaleSessions(this@MainActivity) }
                TvCacheManager.runStartupAutoCleanAsync(this@MainActivity)
                if (!privateMode) {
                    CatalogScreen.prewarmTvHistoryThemeAsync(this@MainActivity)
                    CloudSyncDialog.pullOnStartup(this@MainActivity)
                    CrashReportDialog.maybePromptOnStartup(this@MainActivity)
                    if (priorBootCrashes < 2) {
                        SourceController.runDailyAutoUpdateIfNeeded(this@MainActivity, false)
                    }
                }
            },
            4200L
        )
        if (recoveredFromCrash) {
            toast("上次加载该片源时异常退出，已自动重置片源选择")
        } else if (priorBootCrashes >= 2) {
            toast("检测到连续异常退出，已清理临时缓存并重置片源")
        } else if (priorBootCrashes == 1) {
            toast("检测到上次异常退出，已自动清理临时缓存")
        }
    }

    private fun prewarmSearchSourcesOnStartup() {
        KinoMainStartupAndCrashGuard.prewarmSearchSourcesOnStartup(this)
    }

    private fun observeStartupDraw() {
        val decor = window.decorView
        val visible = Rect()
        decor.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (startupFirstFrameAt == 0L) {
                        startupFirstFrameAt = SystemClock.elapsedRealtime()
                    }
                    val modal = appDialog != null && appDialog!!.isShowing
                    val focus = if (modal) appDialog!!.currentFocus else currentFocus
                    if (!layoutReady ||
                        !foreground ||
                        current == null ||
                        focus == null ||
                        !focus.isShown ||
                        !focus.isFocusable
                    ) {
                        return true
                    }
                    if (startupNavigationAt == 0L) {
                        startupNavigationAt = SystemClock.elapsedRealtime()
                    }
                    val cur = current!!
                    if (!cur.home && !modal) return true
                    if (cur.homeState != null && !modal) {
                        val home = cur.retainedHome
                        val libraryOnDemand =
                            home != null &&
                                home.libraryAction != null &&
                                home.libraryAction!!.isShown &&
                                home.libraryAction!!.isEnabled
                        if (!startupHomeReady(
                                cur.homeState!!.ready,
                                libraryOnDemand,
                                !cur.homeState!!.ready &&
                                    libraryOnDemand &&
                                    visibleStartupRecommendation(home!!, visible)
                            )
                        ) {
                            return true
                        }
                    }
                    startupContentAt = SystemClock.elapsedRealtime()
                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                    if (Log.isLoggable("KinoStartupPerf", Log.DEBUG)) {
                        Log.i(
                            "KinoStartupPerf",
                            "first_frame_ms=${startupFirstFrameAt - startupCreatedAt}" +
                                " nav_ms=${startupNavigationAt - startupCreatedAt}" +
                                " home_ms=${startupContentAt - startupCreatedAt}" +
                                " source_read_ms=$startupReadMs" +
                                " cache_wait_ms=$startupCacheWaitMs" +
                                " home_build_ms=$startupBuildMs" +
                                " source_start_ms=$startupSourceStartMs" +
                                " curated_build_ms=$startupCuratedBuildMs" +
                                " first_shelf_cards=$startupDramaCards"
                        )
                    }
                    reportFullyDrawn()
                    if (cur.home && !modal) {
                        schedulePlaybackCodecWarmup(decor)
                    }
                    return true
                }
            }
        )
    }

    private fun schedulePlaybackCodecWarmup(decor: View) {
        KinoMainStartupAndCrashGuard.schedulePlaybackCodecWarmup(this, decor)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!layoutReady || root == null) return
        root!!.post { syncRootDimensions() }
        ui.postDelayed({ syncRootDimensions() }, 140)
    }

    fun syncRootDimensions() {
        val r = root
        if (isFinishing || isDestroyed || r == null || !layoutReady) return
        val w = r.width
        val h = r.height
        if (w <= 0 || h <= 0) return
        val orientationFlipped = (w < h) != (usableWidth < usableHeight)
        if (w != usableWidth || h != usableHeight) {
            usableWidth = w
            usableHeight = h
            if (current != null && current!!.player) {
                playerChrome?.relayout()
                playbackControls?.let { it.resize(it.videoWidth, it.videoHeight) }
            } else if (current != null && orientationFlipped) {
                refresh()
            }
        }
    }

    fun watchRootLayout(targetRoot: FrameLayout?) {
        if (targetRoot == null) return
        targetRoot.addOnLayoutChangeListener { view, l, t, r, b, _, _, _, _ ->
            val w = r - l
            val h = b - t
            if (w <= 0 || h <= 0 || !layoutReady || view !== root) return@addOnLayoutChangeListener
            if (w != usableWidth || h != usableHeight) {
                ui.post { syncRootDimensions() }
            }
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putBoolean("layout_initial_launch", !layoutReady && layoutIntro)
        if (current != null && current!!.player && playbackControls != null && !isLive()) {
            savePlaybackHistory(true)
            playingBookmark?.let { bm ->
                out.putString("kino_restore_history_key", bm.key())
                out.putString("kino_restore_title", bm.title ?: "")
                out.putString("kino_restore_episode", bm.episode ?: "")
            }
        }
        super.onSaveInstanceState(out)
    }

    fun dp(x: Float): Int = (x * resources.displayMetrics.density).roundToInt()

    fun dp(x: Int): Int = dp(x.toFloat())

    fun glass(view: View, radius: Float) {
        GlassworkSurface.attach(
            view,
            root,
            dp(radius).toFloat(),
            {
                glassFreezeController.shouldReduceTransparency(
                    (::prefs.isInitialized && prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false))
                )
            }
        )
    }

    fun bg(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    fun text(s: String?, size: Float, color: Int): TextView =
        TextView(this).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }

    fun vertical(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

    fun row(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
        }

    fun gap(p: LinearLayout, n: Int) {
        p.addView(View(this), LinearLayout.LayoutParams(1, dp(n)))
    }

    fun paragraph(s: String?) {
        val t = text(s, 16f, MUTED)
        t.setLineSpacing(dp(5).toFloat(), 1f)
        body?.let { b ->
            b.addView(t)
            gap(b, 14)
        }
    }

    fun button(label: String?, key: String?, action: Runnable?): Button {
        val b = Button(this)
        b.text = label
        b.textSize = 15f
        b.setTextColor(WHITE)
        b.isAllCaps = false
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        b.stateListAnimator = null
        b.outlineProvider = null
        b.minHeight = dp(48)
        b.minimumHeight = dp(48)
        b.setPadding(dp(20), dp(9), dp(20), dp(9))
        b.background = bg(0xff242429.toInt(), 12f)
        b.tag = key
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isFocusable = true
        b.isFocusableInTouchMode = true
        b.setOnClickListener { action?.run() }
        pressFeedback(b)
        b.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                this,
                b,
                f,
                0xff242429.toInt(),
                WHITE,
                12,
                WHITE,
                DARK,
                false,
                1f
            )
        }
        return b
    }

    fun pressFeedback(view: View) {
        view.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_DOWN) {
                v.requestFocus()
                FocusMotion.press(this, v, true)
            } else if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                FocusMotion.press(this, v, false)
            }
            false
        }
        view.setOnKeyListener { v, key, event ->
            FocusMotion.key(this, v, key, event)
            false
        }
    }

    fun navButton(label: String?, key: String?, action: Runnable): Button {
        val b = button(label, key, action)
        b.textSize = 13.5f
        b.isSingleLine = true
        b.ellipsize = TextUtils.TruncateAt.END
        b.minWidth = 0
        b.minimumWidth = 0
        b.setPadding(dp(14), dp(6), dp(14), dp(6))
        b.minHeight = dp(38)
        b.minimumHeight = dp(38)
        if (isTvDevice()) {
            TvPageSurface.button(this, b, 20)
            return b
        }
        val pill = bg(0xff282832.toInt(), 19f)
        pill.setStroke(max(1, dp(1)), 0x26ffffff)
        b.background = pill
        b.setTextColor(0xffe6e6ee.toInt())
        b.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                this,
                b,
                f,
                0xff282832.toInt(),
                WHITE,
                19,
                0xffe6e6ee.toInt(),
                DARK,
                false,
                1f
            )
        }
        return b
    }

    fun chooseOrImport() {
        if (hasZeroEnabledSubscriptions() || hasNoEnabledVodSitesWithEnabledSubscriptions()) {
            SourcePicker.showManageSubscriptions(this)
            return
        }
        if (config == null) importDialog() else chooseSources()
    }

    fun addButton(p: LinearLayout?, b: Button) {
        val lp = LinearLayout.LayoutParams(-2, -2)
        lp.setMargins(dp(4), dp(5), dp(10), dp(8))
        p?.addView(b, lp)
    }

    fun statusBarHeight(): Int {
        var best = 0
        try {
            val insets = window?.decorView?.rootWindowInsets
            if (insets != null) {
                @Suppress("DEPRECATION")
                best = max(best, insets.systemWindowInsetTop)
                if (Build.VERSION.SDK_INT >= 28 && insets.displayCutout != null) {
                    best = max(best, insets.displayCutout!!.safeInsetTop)
                }
            }
        } catch (_: Exception) {
        }
        try {
            val resId = Resources.getSystem().getIdentifier("status_bar_height", "dimen", "android")
            if (resId > 0) {
                best = max(best, Resources.getSystem().getDimensionPixelSize(resId))
            }
        } catch (_: Exception) {
        }
        try {
            val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
            if (resId > 0) {
                best = max(best, resources.getDimensionPixelSize(resId))
            }
        } catch (_: Exception) {
        }
        return best
    }

    /**
     * Persistent TV stage host that switches between retained fullscreen roots (Home / Search /
     * History) without toggling View.INVISIBLE <-> View.VISIBLE.
     */
    @JvmField internal var tvStage: MainActivitySurfaceSupport.TvStageLayout? = null
    @JvmField var tvHistoryHostCache: Any? = null
    @JvmField var retainedHistoryRoot: FrameLayout? = null

    fun attachPrewarmedHistoryRoot(historyRoot: FrameLayout?) {
        val stage = tvStage
        if (privateMode || historyRoot == null || stage == null) return
        val old = retainedHistoryRoot
        if (old != null && old !== historyRoot) {
            if (old.parent === stage && old !== root) {
                stage.removeView(old)
            }
        }
        retainedHistoryRoot = historyRoot
        if (historyRoot.parent == null) {
            historyRoot.visibility = View.VISIBLE
            historyRoot.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            historyRoot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            stage.addView(historyRoot, 0, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /**
     * Measures and lays out an occluded pre-warmed TV history root in place without disturbing
     * TvStageLayout.activeRoot or invalidating Home's hardware RenderNodes.
     */
    fun layoutPrewarmedHistoryRoot(historyRoot: FrameLayout?) {
        val stage = tvStage
        if (privateMode || historyRoot == null || stage == null) return
        if (historyRoot.parent !== stage || stage.activeRoot === historyRoot) return
        val w = stage.width
        val h = stage.height
        if (w <= 0 || h <= 0) return
        val wSpec = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        historyRoot.measure(wSpec, hSpec)
        historyRoot.layout(0, 0, w, h)
    }

    fun detachRetainedHistoryRoot() {
        val old = retainedHistoryRoot
        retainedHistoryRoot = null
        tvHistoryHostCache = null
        if (old != null && old !== root) {
            (old.parent as? ViewGroup)?.removeView(old)
        }
    }

    private fun hasRetainedHomeInBackStack(): Boolean = retainedHomeRootInBackStack() != null

    private fun retainedHomeRootInBackStack(): FrameLayout? {
        for (s in back) {
            val retainedRoot = if (s != null && s.home) s.retainedHome?.retainedRoot else null
            if (retainedRoot != null) return retainedRoot
        }
        return null
    }

    private fun retainedSearchRootInBackStack(): FrameLayout? {
        for (s in back) {
            val retainedRoot = s?.retainedSearch?.retainedRoot
            if (retainedRoot != null) return retainedRoot
        }
        return null
    }

    private fun retainedDetailRootInBackStack(): FrameLayout? {
        for (s in back) {
            val retainedRoot = s?.retainedDetailRoot
            if (retainedRoot != null) return retainedRoot
        }
        return null
    }

    private fun isSearchRetainedInBackStack(screen: GlobalSearchScreen?): Boolean {
        if (screen == null) return false
        for (s in back) {
            if (s != null && s.retainedSearch === screen && screen.retainedRoot != null) {
                return true
            }
        }
        return false
    }

    private fun occludeOrRemoveStageSiblings(
        stage: MainActivitySurfaceSupport.TvStageLayout,
        skipRoot: FrameLayout?,
        keepHome: FrameLayout?,
        keepSearch: FrameLayout?,
        keepHistory: FrameLayout?,
        keepDetail: FrameLayout? = null
    ) {
        for (i in stage.childCount - 1 downTo 0) {
            val child = stage.getChildAt(i)
            if (skipRoot != null && child === skipRoot) continue
            if ((keepHome != null && child === keepHome) ||
                (keepSearch != null && child === keepSearch) ||
                (keepHistory != null && child === keepHistory) ||
                (keepDetail != null && child === keepDetail)
            ) {
                if (child is ViewGroup && child.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                    child.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
                if (child.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                    child.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            } else {
                stage.removeViewAt(i)
            }
        }
    }

    private fun activateStageRoot(nextRoot: FrameLayout) {
        if (nextRoot.visibility != View.VISIBLE) {
            nextRoot.visibility = View.VISIBLE
        }
        if (nextRoot.descendantFocusability != ViewGroup.FOCUS_AFTER_DESCENDANTS) {
            nextRoot.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        if (nextRoot.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            nextRoot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }

    /**
     * Presents nextRoot inside a persistent TV stage container so navigating from Home to
     * secondary pages keeps HomeScreen.retainedRoot (and GlobalSearchScreen.retainedRoot)
     * attached underneath, eliminating full-tree rebuilds on BACK.
     */
    fun presentRoot(nextRoot: FrameLayout?, preserveRetainedHome: Boolean) {
        if (nextRoot == null) return
        val stage =
            tvStage
                ?: MainActivitySurfaceSupport.TvStageLayout(this).also {
                    it.setBackgroundColor(TvTheme.BACKGROUND)
                    it.clipChildren = false
                    it.clipToPadding = false
                    setContentView(it)
                    tvStage = it
                    com.poixtig.kino.compose.KinoComposeAppRoot.ensureInstalled(this)
                }
        val keepHome = if (preserveRetainedHome) retainedHomeRootInBackStack() else null
        val keepSearch = if (preserveRetainedHome) retainedSearchRootInBackStack() else null
        val keepDetail = retainedDetailRootInBackStack()
        val keepHistoryAllowed =
            !privateMode && retainedHistoryRoot != null && (current == null || !current!!.player)
        val keepHistory = if (keepHistoryAllowed) retainedHistoryRoot else null
        if (nextRoot.parent === stage) {
            occludeOrRemoveStageSiblings(stage, nextRoot, keepHome, keepSearch, keepHistory, keepDetail)
            activateStageRoot(nextRoot)
            stage.setActiveRoot(nextRoot)
            return
        }
        occludeOrRemoveStageSiblings(stage, null, keepHome, keepSearch, keepHistory, keepDetail)
        (nextRoot.parent as? ViewGroup)?.removeView(nextRoot)
        activateStageRoot(nextRoot)
        stage.setActiveRoot(nextRoot)
        stage.addView(nextRoot, FrameLayout.LayoutParams(-1, -1))
    }

    /**
     * Fast TV page host for split-pane screens (e.g. GlobalSearchScreen) that manage their own
     * internal scrolling: skips creating a redundant outer TvScrollView and full-screen HomeAmbient.
     */
    fun renderDirectTvPage() {
        preparePage(false)
        val nextRoot = newGlassBackdropRoot()
        root = nextRoot
        nextRoot.clipChildren = false
        nextRoot.clipToPadding = false
        nextRoot.setBackgroundColor(TvTheme.BACKGROUND)
        homeAmbient = null
        scroll = null
        homeDock = null
        val nextBody = vertical()
        body = nextBody
        nextBody.clipChildren = false
        nextBody.clipToPadding = false
        nextRoot.addView(nextBody, FrameLayout.LayoutParams(-1, -1))
        presentRoot(nextRoot, isTvDevice() && hasRetainedHomeInBackStack())
        watchRootLayout(nextRoot)
    }

    /**
     * Reuses a pre-built or retained direct TV page root without allocating a fresh backdrop root
     * or duplicate layout-change listeners.
     */
    fun presentDirectTvRoot(
        existingRoot: FrameLayout,
        existingBody: LinearLayout,
        attachLayoutWatcher: Boolean
    ) {
        preparePage(false)
        root = existingRoot
        homeAmbient = null
        scroll = null
        homeDock = null
        body = existingBody
        presentRoot(existingRoot, isTvDevice() && hasRetainedHomeInBackStack())
        if (attachLayoutWatcher) {
            watchRootLayout(existingRoot)
        }
    }

    private fun pauseOccludedHomeAnimations() {
        homeAmbient?.setStagePaused(true)
        (scroll as? TvScrollView)?.cancelMotion()
    }

    fun preparePage(navigation: Boolean) {
        cancelActiveTransition()
        clearPlaybackLoading()
        cancelArtwork()
        cancelPageRequests()
        current?.home = navigation
        tvInitialFocus = null
        searchScreen?.let { ss ->
            if (!navigation && isSearchRetainedInBackStack(ss)) {
                ss.pauseForChildPage()
            } else {
                ss.close()
            }
            searchScreen = null
        }
        stopWeb()
        stopMagnet()
        releasePlayer()
        if (navigation) pendingHistoryMigration = null else pauseOccludedHomeAnimations()
        generation++
    }

    @JvmOverloads
    fun renderPage(title: String?, eyebrow: String?, navigation: Boolean = false) {
        preparePage(navigation)
        val nextRoot = newGlassBackdropRoot()
        root = nextRoot
        nextRoot.clipChildren = false
        nextRoot.clipToPadding = false
        nextRoot.setBackgroundColor(if (isTvDevice()) TvTheme.BACKGROUND else DARK)
        val tvBgMode = HomeAmbient.effectiveBgMode(this)
        if (!navigation) TvPageSurface.applyBackdrop(this, nextRoot, tvBgMode)
        if (tvBgMode == Prefs.BG_MODE_WALLPAPER) {
            nextRoot.addView(ImageLoader.createAtmosphere(this), FrameLayout.LayoutParams(-1, -1))
        }
        homeAmbient = null
        val wantAmbient =
            if (isTvDevice()) {
                navigation && (tvBgMode == Prefs.BG_MODE_ADAPTIVE || tvBgMode == Prefs.BG_MODE_GRADIENT)
            } else {
                navigation &&
                    (prefs?.getBoolean(Prefs.HOME_AMBIENT, true) ?: true) &&
                    !(prefs?.getBoolean(Prefs.WALLPAPER_ENABLED, false) ?: false)
            }
        if (wantAmbient) {
            val ambient = HomeAmbient(this)
            homeAmbient = ambient
            nextRoot.addView(ambient, FrameLayout.LayoutParams(-1, -1))
        }
        val tvScroll = TvScrollView(this)
        scroll = tvScroll
        tvScroll.isVerticalScrollBarEnabled = false
        tvScroll.clipChildren = false
        tvScroll.clipToPadding = false
        tvScroll.isFillViewport = true
        val nextBody =
            if (isTvDevice()) {
                TvScrollView.ViewportLinearLayout(this, tvScroll)
            } else {
                vertical()
            }
        body = nextBody
        nextBody.clipChildren = false
        nextBody.clipToPadding = false
        nextBody.setPadding(dp(46), dp(26), dp(46), dp(44))
        tvScroll.addView(nextBody, FrameLayout.LayoutParams(-1, -2))
        nextRoot.addView(tvScroll, FrameLayout.LayoutParams(-1, -1))
        presentRoot(nextRoot, isTvDevice() && !navigation && hasRetainedHomeInBackStack())
        watchRootLayout(nextRoot)
        homeDock = null
        if (navigation) {
            val dock = HomeDock(this)
            homeDock = dock
            if (useBottomDock()) {
                nextBody.setPadding(dp(18), statusBarHeight() + dp(14), dp(18), dp(86))
            } else if (dock.tvTopLabeled) {
                nextBody.setPadding(
                    dock.leftSafeInsetPx(),
                    dock.topSafeInsetPx(),
                    dock.rightSafeInsetPx(),
                    dp(36)
                )
            } else if (useTopDock()) {
                nextBody.setPadding(dp(34), dp(18), dp(34), dp(36))
            } else if (useLeftDock()) {
                nextBody.setPadding(dock.leftSafeInsetPx(), dp(18), dock.rightSafeInsetPx(), dp(36))
            } else {
                nextBody.setPadding(dp(34), dp(18), dp(34), dp(36))
            }
            if (!dock.tvLeft && !dock.tvTopLabeled && !title.isNullOrEmpty()) {
                gap(nextBody, 14)
            }
        }
        if (!title.isNullOrEmpty()) {
            if (!isTvDevice() && !eyebrow.isNullOrEmpty()) {
                val eye = text(eyebrow, 12f, 0xffa9c9f3.toInt())
                eye.letterSpacing = .15f
                nextBody.addView(eye)
                gap(nextBody, 10)
            }
            val heading = text(title, if (isTvDevice()) 28f else 36f, TvTheme.TEXT)
            heading.setTypeface(null, Typeface.BOLD)
            nextBody.addView(heading)
            gap(nextBody, if (isTvDevice()) 14 else 16)
        }
        if (!reduced) {
            nextBody.translationY = dp(4).toFloat()
            nextBody.animate()
                .translationY(0f)
                .setDuration(140)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
    }

    /**
     * Soft home backdrop: a cool light from the top, deepening toward the bottom, with gentle side
     * shading. Sits above the poster colors or wallpaper and below all content.
     */
    fun homeGradient(): View {
        val glowActive = homeAmbient != null && homeAmbient!!.visibility == View.VISIBLE
        val verticalGrad =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                if (glowActive) {
                    intArrayOf(0x10000000, 0x00000000, 0x08060910, 0x22060910, 0x48060910)
                } else {
                    intArrayOf(0x1c000000, 0x00000000, 0x18080a0f, 0x66080a0f, 0xb8080a0f.toInt())
                }
            )
        val sidesGrad =
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                if (glowActive) {
                    intArrayOf(0x22000000, 0x00000000, 0x00000000, 0x14000000)
                } else {
                    intArrayOf(0x38000000, 0x00000000, 0x00000000, 0x26000000)
                }
            )
        return View(this).apply {
            tag = "home-gradient"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = LayerDrawable(arrayOf<Drawable>(verticalGrad, sidesGrad))
        }
    }

    fun available(s: Cms.Site?): Boolean = SourceController.available(this, s)

    @JvmField var engineEpoch = 0

    @Throws(Exception::class)
    fun engine(s: Cms.Site?): SourceEngine = SourceController.engine(this, s!!)

    @Synchronized
    @Throws(IOException::class)
    fun ensureProxy(snapshot: Cms.Config?) {
        SourceController.ensureProxy(this, snapshot)
    }

    fun closeEngines() {
        SourceController.closeEngines(this)
    }

    fun consumePendingDetailOrigin(): Rect? {
        val rect = pendingDetailOrigin
        pendingDetailOrigin = null
        return rect
    }

    fun cancelActiveTransition() {
        transitionSerial++
        pendingPlayerTransition = false
        val handle = activeTransition
        activeTransition = null
        handle?.cancel()
        glassFreezeController.forceUnfreeze()
    }

    public class DetailPortalSelection(
        @JvmField val ambientPosterView: View?,
        @JvmField val portalCardView: View?,
        @JvmField val posterOriginPx: RectF?,
        @JvmField val posterBitmap: Bitmap?
    )

    fun openScreenNow(s: Screen, history: Boolean) {
        KinoMainNavigationController.openScreenNow(this, s, history)
    }

    fun open(s: Screen, history: Boolean) {
        KinoMainNavigationController.open(this, s, history)
    }

    fun capture() {
        KinoMainNavigationController.capture(this)
    }

    /** Last focus placed by the app rather than the user; late content may replace only this. */
    @JvmField var autoFocus: View? = null

    /**
     * Explicit initial TV focus target set by the current page renderer (e.g. left settings rail or
     * Update primary CTA).
     */
    @JvmField var tvInitialFocus: View? = null

    fun restore(s: Screen?) {
        if (s != null) KinoMainNavigationController.restore(this, s)
    }

    fun refresh() {
        capture()
        val s = current ?: return
        s.render?.run()
        restore(s)
    }

    fun renderReturn(screen: Screen?) {
        KinoMainNavigationController.renderReturn(this, screen)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!KinoMainNavigationController.handleBackPressed(this)) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    @JvmField var firstBackUp = 0L
    @JvmField var lastBackUp = -1L
    @JvmField var quickBackCount = 0
    @JvmField
    val pendingExitConfirmation: Runnable = Runnable {
        if (!isFinishing && hasWindowFocus()) showExitConfirmation()
    }

    fun handleQuickExit(event: KeyEvent?): Boolean =
        KinoMainToastAndExitController.handleQuickExit(this, event)

    fun confirmExitApp() {
        KinoMainToastAndExitController.confirmExitApp(this)
    }

    private fun showExitConfirmation() {
        KinoMainToastAndExitController.showExitConfirmation(this)
    }

    @JvmField @Volatile var allowSystemFinish = false

    fun exitApp() {
        allowSystemFinish = true
        super.finish()
    }

    private fun interceptPluginFinish(method: String) {
        // Source extensions share the host Activity. A failed or stale source request can
        // call finish from any thread, even after the user has opened a different screen.
        AppLog.w(
            "PluginGuard",
            "ignored unexpected Activity.$method() from extension",
            Throwable()
        )
    }

    private fun allowPluginOrSystemFinish(): Boolean = allowSystemFinish || switchingPrivacy

    override fun finish() {
        if (allowPluginOrSystemFinish()) super.finish() else interceptPluginFinish("finish")
    }

    override fun finishAffinity() {
        if (allowPluginOrSystemFinish()) super.finishAffinity() else interceptPluginFinish("finishAffinity")
    }

    override fun finishAndRemoveTask() {
        if (allowPluginOrSystemFinish()) {
            super.finishAndRemoveTask()
        } else {
            interceptPluginFinish("finishAndRemoveTask")
        }
    }

    fun minimizePlayback() {
        PlaybackController.minimizePlayback(this)
    }

    fun expandPlayback() {
        PlaybackController.expandPlayback(this)
    }

    fun toast(message: String?) {
        KinoMainToastAndExitController.toast(this, message)
    }

    fun cancelPageRequests() {
        KinoSourceRuntime.cancelAllPageJobs()
        for (request in pageRequests) request.cancel(true)
        pageRequests.clear()
        (pageWorker as? ThreadPoolExecutor)?.purge()
        (worker as? ThreadPoolExecutor)?.purge()
        (details as? ThreadPoolExecutor)?.purge()
    }

    fun submitPage(task: Runnable): Future<*> {
        val request = RequestScope.submit(pageWorker, task)
        for (i in pageRequests.size - 1 downTo 0) {
            if (pageRequests[i].isDone) pageRequests.removeAt(i)
        }
        pageRequests.add(request)
        return request
    }

    fun loadDetail(site: Cms.Site?, id: String?, done: Done<Cms.Video>) {
        if (site != null && id != null) SourceController.loadDetail(this, site, id, done)
    }

    fun loadDetail(site: Cms.Site?, id: String?, done: Done<Cms.Video>, onError: Done<Throwable>?) {
        if (site != null && id != null) SourceController.loadDetail(this, site, id, done, onError)
    }

    fun <T> load(label: String?, task: Work<T>, done: Done<T>) {
        SourceController.load(this, label ?: "", task, done)
    }

    fun message(e: Throwable?): String = SourceController.message(e)

    fun notice(s: String?) {
        if (isTvDevice()) {
            com.poixtig.kino.compose.KinoComposeAppRoot.showNotice(this, message = s)
            return
        }
        AppDialog.Builder(this).setMessage(s).setPositiveButton("知道了", null).show()
    }

    fun learnTitles(videos: List<Cms.Video>?) {
        SourceController.learnTitles(this, videos)
    }

    fun ensurePhoneticInitialized() {
        if (phoneticInitScheduled.compareAndSet(false, true)) {
            initializePhonetic()
            if (!privateMode) {
                HotTitleCatalog.ensureLoadedAsync(this, null)
            }
        }
    }

    fun initializePhonetic() {
        KinoMainStartupAndCrashGuard.initializePhonetic(this)
    }

    fun sourceAction(site: Cms.Site?, action: String?) {
        SourceController.sourceAction(this, site, action ?: "")
    }

    fun pickDanmaku() {
        SourceController.pickDocument(this, 43, "这台电视没有文件选择器。")
    }

    fun pickSubtitle() {
        SourceController.pickDocument(this, 42, "这台电视没有文件选择器，可安装文件管理器后再导入字幕。")
    }

    fun home() {
        KinoMainSourceBootstrap.home(this)
    }

    fun contentHome(site: Cms.Site?) {
        PlaybackControls.resetTvSessionSpeed()
        if (site != null) HomeScreen(this, site).show()
    }

    fun chooseSources() {
        SourcePicker.show(this)
    }

    fun multiSourceRevision(): Long = if (::multiSourceStore.isInitialized) multiSourceStore.currentRevision() else 0L

    fun hasZeroEnabledSubscriptions(): Boolean {
        val store = multiSourceStore
        if (privateMode || store == null) return false
        val st = store.readState()
        return st.initialized && st.subscriptions.isNotEmpty() && st.enabledCount() == 0
    }

    fun hasNoEnabledVodSitesWithEnabledSubscriptions(): Boolean {
        val store = multiSourceStore
        if (privateMode || store == null) return false
        val st = store.readState()
        if (!st.initialized || st.enabledCount() <= 0) return false
        return config?.sites.isNullOrEmpty()
    }

    fun isSiteEnabledInMultiSource(siteKey: String?): Boolean {
        val store = multiSourceStore
        if (store == null || privateMode) return true
        return store.isSiteCurrentlyEnabled(siteKey)
    }

    /**
     * Applies a newly built multi-source effective configuration on the UI thread, preserving
     * active playback sessions while updating browsing, search, and home catalog anchor cleanly.
     */
    fun applyMultiSourceEffectiveBuild(
        built: TvMultiSourceStore.EffectiveBuild?,
        keepCatalogAnchor: Boolean,
        anchorRelTopPx: Int,
        fallbackScrollY: Int,
        statusToast: String?
    ) {
        KinoMainSourceBootstrap.applyMultiSourceEffectiveBuild(
            this,
            built,
            keepCatalogAnchor,
            anchorRelTopPx,
            fallbackScrollY,
            statusToast
        )
    }

    fun importDialog() {
        phoneConfig?.close()
        phoneConfig = PhoneConfigDialog(this).also { it.show() }
    }

    fun addressImportDialog() {
        SourceController.addressImportDialog(this)
    }

    fun pickConfig() {
        SourceController.pickDocument(this, 41, "请用手机扫码选择配置文件")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(request, result, data)
        SourceController.onActivityResult(this, request, result, data)
    }

    @Throws(Exception::class)
    fun saveConfig(c: Cms.Config, origin: String?) {
        SourceController.saveConfig(this, c, origin)
    }

    fun categories(s: Cms.Site) {
        CatalogScreen.categories(this, s)
    }

    fun searchDialog(s: Cms.Site?) {
        globalSearchDialog()
    }

    fun videos(s: Cms.Site?, cat: String?, title: String?, page: Int, search: String?) {
        if (s != null) CatalogScreen.videos(this, s, cat, title, page, search)
    }

    fun cancelArtwork() {
        ImageLoader.cancel(this)
    }

    @JvmOverloads
    fun poster(address: String?, image: ImageView, detail: Boolean = false) {
        ImageLoader.poster(this, address, image, detail)
    }

    @JvmOverloads
    fun detail(s: Cms.Site?, listing: Cms.Video?, ready: Cms.Video? = null) {
        if (s != null && listing != null) DetailScreen.show(this, s, listing, ready)
        if (root != null && Build.VERSION.SDK_INT > 23) {
            activeTransition = PlayerTransitionHelper.animateTvPageFade(root!!, true, reduced, null)
        }
    }

    fun renderEpisodes(site: Cms.Site?, video: Cms.Video?, lineIndex: Int, page: Int, panel: LinearLayout) {
        DetailScreen.renderEpisodes(this, site, video, lineIndex, page, panel, null)
    }

    fun liveSources() {
        LiveController.liveSources(this)
    }

    fun playLive(source: LiveCatalog.Source, channel: LiveCatalog.Channel, stream: LiveCatalog.Stream) {
        LiveController.playLive(this, source, channel, stream)
    }

    fun isLive(): Boolean = LiveController.isLive(this)

    fun isCast(): Boolean = false

    fun liveStep(direction: Int): Boolean = LiveController.liveStep(this, direction)

    fun chooseLiveChannel() {
        LiveController.chooseLiveChannel(this)
    }

    fun chooseLiveStream() {
        LiveController.chooseLiveStream(this)
    }

    fun clearLiveNumber() {
        LiveController.clearLiveNumber(this)
    }

    fun commitLiveNumber() {
        LiveController.commitLiveNumber(this)
    }

    fun liveKey(event: KeyEvent?): Boolean {
        if (liveSession == null || miniMode || current == null || !current!!.player) return false
        return event != null && LiveController.liveKey(this, event)
    }

    fun globalSearchDialog() {
        openSearch("")
    }

    fun openSearch(initial: String?) {
        markUserInteraction()
        ensurePhoneticInitialized()
        if (config == null) {
            importDialog()
            return
        }
        PlaybackControls.resetTvSessionSpeed()
        val screen = GlobalSearchScreen(this, initial)
        val s =
            Screen {
                screen.resumeOrShow()
                searchScreen = screen
            }
        s.retainedSearch = screen
        open(s, true)
    }

    fun crossSearch(keyword: String?) {
        openSearch(keyword)
    }

    fun minePage() {
        PlaybackControls.resetTvSessionSpeed()
        FavoritesScreen(this).show()
    }

    fun stopMagnet() {
        if (magnetStream == null) return
        PlaybackController.stopMagnet(this)
    }

    fun stopWeb() {
        if (webResolver == null) return
        PlaybackController.stopWeb(this)
    }

    fun resolvePlayer(s: Cms.Site?, v: Cms.Video?, line: Cms.Line?, ep: Cms.Episode?) {
        PlaybackController.resolvePlayer(this, s, v, line, ep)
    }

    fun clearPlaybackLoading() {
        if (playbackLoading == null && playbackLoadingFocus == null) return
        PlaybackController.clearPlaybackLoading(this)
    }

    fun openPlayer(s: Cms.Site?, v: Cms.Video?, e: Cms.Episode?) {
        codecWarmupAllowed = false
        PlaybackController.openPlayer(this, s, v, e)
    }

    fun playerPage(s: Cms.Site?, v: Cms.Video?, ep: Cms.Episode?) {
        MediaOptions.copyRecoveryState(null, activeEpisode)
        MediaOptions.copyRecoveryState(null, ep)
        PlaybackController.playerPage(this, s, v, ep)
    }

    fun changeEpisode(
        site: Cms.Site?,
        video: Cms.Video?,
        line: Cms.Line?,
        episode: Cms.Episode?,
        position: Int
    ) {
        PlaybackController.changeEpisode(this, site, video, line, episode, position)
    }

    fun leavePlayback() {
        PlaybackController.leavePlayback(this)
    }

    fun showControls(visible: Boolean) {
        PlaybackController.showControls(this, visible)
    }

    fun scheduleHide() {
        PlaybackController.scheduleHide(this)
    }

    fun time(ms: Int): String = PlaybackController.formatTime(ms)

    fun togglePlayback() {
        PlaybackController.togglePlayback(this)
    }

    fun beginSeek(direction: Int) {
        PlaybackController.beginSeek(this, direction)
    }

    fun previewSeek() {
        PlaybackController.previewSeek(this)
    }

    fun finishSeek(commit: Boolean) {
        PlaybackController.finishSeek(this, commit)
    }

    fun historyPersistence(): WatchHistory.Persistence =
        KinoMainNavigationController.historyPersistence(this)

    @JvmField var cachedWatchHistoryRaw: String? = null
    @JvmField var cachedWatchHistoryEntries: List<WatchHistory.Entry>? = null

    fun invalidateWatchHistoryCache() {
        KinoMainNavigationController.invalidateWatchHistoryCache(this)
    }

    fun prewarmWatchHistoryCacheAsync() {
        KinoMainNavigationController.prewarmWatchHistoryCacheAsync(this)
    }

    fun watchHistory(): List<WatchHistory.Entry> = KinoMainNavigationController.watchHistory(this)

    @JvmOverloads
    fun clearWatchHistory(onUiComplete: Runnable? = null) {
        KinoMainNavigationController.clearWatchHistory(this, onUiComplete)
    }

    fun removeWatchHistory(key: String?, onUiComplete: Runnable?) {
        if (key != null) KinoMainNavigationController.removeWatchHistory(this, key, onUiComplete)
    }

    fun overwriteWatchHistory(validJson: String?): Boolean =
        KinoMainNavigationController.overwriteWatchHistory(this, validJson)

    fun savePlaybackHistory(force: Boolean) {
        PlaybackController.savePlaybackHistory(this, force)
    }

    fun historyLabel(e: WatchHistory.Entry): String = CatalogScreen.historyLabel(e)

    fun resumeHistory(e: WatchHistory.Entry) {
        CatalogScreen.resumeHistory(this, e)
    }

    fun playBookmark(site: Cms.Site?, video: Cms.Video?, bookmark: WatchHistory.Entry?) {
        if (site != null && video != null && bookmark != null) CatalogScreen.playBookmark(this, site, video, bookmark)
    }

    fun historyPage() {
        CatalogScreen.historyPage(this)
    }

    fun releasePlayer() {
        if (player == null &&
            playbackControls == null &&
            playerChrome == null &&
            playbackSessionId == 0 &&
            !prepared &&
            !playing
        ) {
            return
        }
        PlaybackController.releasePlayer(this)
    }

    fun smoothHomeScroll(y: Int) {
        val sc = scroll ?: return
        if (sc is TvScrollView) {
            sc.moveTo(y)
        } else if (reduced) {
            sc.scrollTo(0, y)
        } else {
            sc.smoothScrollTo(0, y)
        }
    }

    fun jumpHomeTop() {
        KinoMainNavigationController.jumpHomeTop(this)
    }

    fun markUserInteraction() {
        lastUserInteractionUptimeMs = SystemClock.uptimeMillis()
    }

    fun isRecentlyInteracting(windowMs: Long): Boolean {
        val last = lastUserInteractionUptimeMs
        if (last <= 0L) return false
        val delta = SystemClock.uptimeMillis() - last
        return delta in 0L until windowMs
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        markUserInteraction()
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (com.poixtig.kino.compose.KinoComposeAppRoot.dispatchOverlayKeyEvent(this, event)) {
            return true
        }
        if (KinoMainNavigationController.dispatchKeyEventBeforeSuper(this, event)) {
            return true
        }
        if (event != null &&
            isTvDevice() &&
            !isOwnModalDialogShowing() &&
            com.poixtig.kino.compose.KinoComposeSettingsScreen.dispatchTvKey(this, event)
        ) {
            return true
        }
        val trackBoundary =
            event != null &&
                event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0 &&
                FocusMotion.isDpadDirectionKey(event.keyCode)
        val rawBeforeFocus = if (trackBoundary) currentFocus else null
        val beforeFocus =
            if (rawBeforeFocus != null &&
                (rawBeforeFocus.javaClass.name.startsWith("androidx.compose.") ||
                    rawBeforeFocus is androidx.compose.ui.platform.ComposeView)
            ) {
                null
            } else {
                rawBeforeFocus
            }
        val scrollAncestor =
            if (beforeFocus != null && FocusMotion.isBoundaryFeedbackEligible(this, beforeFocus)) {
                FocusMotion.findScrollableAncestor(beforeFocus)
            } else {
                null
            }
        val prevScrollX = scrollAncestor?.scrollX ?: 0
        val prevScrollY = scrollAncestor?.scrollY ?: 0
        val handled = super.dispatchKeyEvent(event)
        if (trackBoundary && beforeFocus != null && currentFocus === beforeFocus) {
            val scrolled =
                scrollAncestor != null &&
                    (scrollAncestor.scrollX != prevScrollX || scrollAncestor.scrollY != prevScrollY)
            if (!scrolled) {
                FocusMotion.nudgeBoundary(this, beforeFocus, event!!.keyCode)
            }
        }
        return handled
    }

    fun isOwnModalDialogShowing(): Boolean =
        (sourceDialog != null && sourceDialog!!.isShowing) ||
            (appDialog != null && appDialog!!.isShowing) ||
            (accountDialog != null && accountDialog!!.isShowing)

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (!focus) {
            markerHost?.abort()
            playerChrome?.cancelEpisodeHoldSwitch()
            finishSeek(false)
            if (!isOwnModalDialogShowing()) {
                PluginDialogStyler.watch(this)
            }
        } else if (isTvDevice()) {
            val inTouch = runCatching { window?.decorView?.isInTouchMode }.getOrNull()
            AppLog.i("TvFocusDiag", "activity_focus_gained inTouch=$inTouch")
            com.poixtig.kino.compose.KinoComposeSettingsScreen.onActivityWindowFocusGained(this)
            com.poixtig.kino.compose.KinoComposeDetailBridge.onActivityWindowFocusGained(this)
        }
        SourceController.onActivityFocusChanged(this, focus)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        KinoMainNavigationController.onTrimMemory(this, level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        KinoMainNavigationController.onLowMemory(this)
    }

    @JvmField @Volatile var lastUserInteractionUptimeMs = 0L
    private var tvBackgroundServiceDeferCount = 0

    private val deferredTvBackgroundServices: Runnable =
        object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed || !foreground) return
                if (!layoutReady || isOwnModalDialogShowing()) {
                    ui.postDelayed(this, 1500L)
                    return
                }
                val sinceKeyMs = SystemClock.uptimeMillis() - lastUserInteractionUptimeMs
                if (lastUserInteractionUptimeMs > 0L &&
                    sinceKeyMs in 0L until 1800L &&
                    tvBackgroundServiceDeferCount < 2
                ) {
                    tvBackgroundServiceDeferCount++
                    ui.postDelayed(this, 1500L)
                    return
                }
                tvBackgroundServiceDeferCount = 0
                if (isTvDevice() &&
                    !privateMode &&
                    (!::prefs.isInitialized || prefs.getBoolean(Prefs.COMPANION_AUTO_START, true))
                ) {
                    KinoCompanionServer.start(this@MainActivity)
                }
            }
        }

    override fun onStart() {
        super.onStart()
        activeActivity = this
        foreground = true
        playbackOutputState?.onForegroundChanged(true, SystemClock.elapsedRealtime())
        CspEngine.syncAllPluginActivities(this)
        if (!layoutReady) {
            tvBackgroundServiceDeferCount = 0
            ui.removeCallbacks(deferredTvBackgroundServices)
            ui.postDelayed(deferredTvBackgroundServices, 1500L)
        }
        UpdateManager.get(this).listen {
            updateScreen?.refresh()
            if (foreground &&
                current != null &&
                current!!.home &&
                appDialog == null &&
                UpdateManager.get(this).consumeNotice()
            ) {
                toast("发现新版，可在设置 → 软件更新查看")
            }
        }
        ui.removeCallbacks(automaticUpdate)
        ui.postDelayed(automaticUpdate, 4000)
    }

    override fun onResume() {
        super.onResume()
        activeActivity = this
        foreground = true
        startupResumed = true
        openStartupHomeIfResumed()
        PlaybackController.restoreStoppedPlayback(this)
        playbackOutputState?.onForegroundChanged(true, SystemClock.elapsedRealtime())
        CspEngine.syncAllPluginActivities(this)
        if (!layoutReady) {
            tvBackgroundServiceDeferCount = 0
            ui.removeCallbacks(deferredTvBackgroundServices)
            ui.postDelayed(deferredTvBackgroundServices, 1500L)
        }
        if (layoutReady && !privateMode) {
            SourceController.runDailyAutoUpdateIfNeeded(this, false)
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean {
        if (event != null && event.actionMasked == MotionEvent.ACTION_DOWN) {
            playbackControls?.cancelCommittedSeekPreview()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onPause() {
        codecWarmupAllowed = false
        playbackControls?.cancelCommittedSeekPreview()
        startupResumed = false
        clearStartupBootGuard(cacheDir)
        cancelActiveTransition()
        markerHost?.abort()
        playerChrome?.cancelEpisodeHoldSwitch()
        savePlaybackHistory(true)
        super.onPause()
    }

    override fun onStop() {
        clearStartupBootGuard(cacheDir)
        cancelActiveTransition()
        PrivacySpace.cancelPrompt(this)
        playerChrome?.cancelEpisodeHoldSwitch()
        finishSeek(false)
        if (playbackLoading != null) {
            pendingHistoryMigration = null
            clearPlaybackLoading()
            cancelPageRequests()
            stopWeb()
        }
        UpdateManager.get(this).listen(null)
        ui.removeCallbacks(automaticUpdate)
        phoneConfig?.let { session ->
            session.close()
            session.dialog?.dismiss()
        }
        CrashReportDialog.closeActiveShareSession()
        if (isFinishing || privateMode) {
            KinoCompanionServer.stopIfOwner(this)
        }
        TvQrInputHelper.dismissActive()
        searchScreen?.let { ss ->
            ss.closeQrServer()
            if (ss.qrDialog != null && ss.qrDialog!!.isShowing) {
                ss.qrDialog!!.dismiss()
            }
        }
        LiveController.cancelLiveStep(this)
        clearLiveNumber()
        savePlaybackHistory(true)
        if (layoutReady && isFinishing && !privateMode && !switchingPrivacy) {
            CloudSyncDialog.pushOnExit(this)
        }
        foreground = false
        playbackOutputState?.let { st ->
            val nowMs = SystemClock.elapsedRealtime()
            st.onForegroundChanged(false, nowMs)
            st.onPlayStateChanged(false, false, nowMs)
        }
        super.onStop()
        PlaybackController.suspendStoppedPlayback(this)
        val p = player
        if (p != null) {
            try {
                p.pause()
                playing = false
                embyReporter?.update(p.getCurrentPosition().toLong(), true)
                playStatus?.text = "已暂停 · 按确认继续"
            } catch (e: Exception) {
                AppLog.w("MainActivity", "pause player onStop failed", e)
            }
        }
    }

    override fun onDestroy() {
        KinoCompanionServer.stopIfOwner(this)
        CloudSyncDialog.cancel(this)
        if (privateMode && !switchingPrivacy) {
            VideoMarkerRepository.clearPrivate()
            if (isFinishing) {
                VideoSkipStore.clearPrivateRecords()
                SubtitlePreferenceStore.clearPrivateRecords()
                PrivacySpace.active = false
            }
        }
        if (activeActivity === this) activeActivity = null
        cancelActiveTransition()
        clearPlaybackLoading()
        TvQrInputHelper.dismissActive()
        SourcePicker.clearCachedShell(this)
        detachRetainedHistoryRoot()
        phoneConfig?.close()
        TvLanConfigBridge.disarm()
        pendingStartupHome = null
        searchScreen?.close()
        stopWeb()
        stopMagnet()
        generation++
        releasePlayer()
        pendingHistoryMigration = null
        if (layoutReady && !privateMode && !switchingPrivacy && (isFinishing || activeActivity == null)) {
            CloudSyncDialog.pushOnExit(this)
        }
        closeEngines()
        cancelArtwork()
        cancelPageRequests()
        details.shutdownNow()
        startupSourceThread?.interrupt()
        worker.shutdownNow()
        artwork.shutdownNow()
        phoneticWork.shutdownNow()
        ui.removeCallbacksAndMessages(null)
        images.evictAll()
        ImmersivePoster.trimMemory(TRIM_MEMORY_COMPLETE)
        clearStartupBootGuard(cacheDir)
        super.onDestroy()
    }

    fun settings() {
        SettingsScreen(this).show()
    }

    companion object {
        const val WHITE = 0xfff5f5f7.toInt()
        const val MUTED = 0xffa1a1aa.toInt()
        const val DARK = 0xff101013.toInt()
        const val REQ_STORAGE_PERMISSION = 1409
        const val MAX_HOME_SNAPSHOTS = 8
        const val STARTUP_BOOT_GUARD_FILE = "startup_boot_guard_v1"
        const val FIRST_RUN_DECLARATION =
            "本产品仅为播放工具，不内置、不提供、不托管任何影视资源或配置地址。请自行合法获取内容与配置，并确保拥有相应使用权。"

        // Assets only. Never publish an Activity's learned/private index into this template.

        @JvmField var codecWarmupSubmitted = false
        @JvmField var viewportHint: IntArray? = null

        /** Foreground activity that source extensions may need for dialogs; cleared on destroy. */
        @JvmField @Volatile var activeActivity: MainActivity? = null
        @JvmField val WATCH_HISTORY_CACHE_LOCK: Any = Any()

        private fun boundedTvPool(maxThreads: Int, threadName: String): ThreadPoolExecutor =
            KinoMainPoolAndFormFactorSupport.boundedTvPool(maxThreads, threadName)

        @JvmStatic
        fun isManageAllFilesAction(action: String?): Boolean =
            KinoUiLayoutPolicy.isManageAllFilesAction(action)

        @JvmStatic
        fun storagePermissionFallbackActions(sdkInt: Int): List<String> =
            KinoUiLayoutPolicy.storagePermissionFallbackActions(sdkInt)

        /**
         * Extension background threads must never take the whole app down. Main-thread errors and
         * crashes without extension frames still reach the system handler unchanged.
         */
        @JvmStatic
        fun isPluginBackgroundCrash(thread: Thread?, error: Throwable?, mainThread: Thread?): Boolean =
            ListingRoute.isPluginBackgroundCrash(thread, error, mainThread)

        @JvmStatic
        fun installPluginCrashGuard() {
            KinoMainStartupAndCrashGuard.installPluginCrashGuard()
        }

        @JvmStatic
        fun hasDexClassLoaderFrame(error: Throwable?): Boolean =
            KinoMainStartupAndCrashGuard.hasDexClassLoaderFrame(error)

        @JvmStatic
        fun shouldOpenAsTvCuratedDetail(tvMode: Boolean, site: Cms.Site?, v: Cms.Video?): Boolean =
            KinoMainStartupAndCrashGuard.shouldOpenAsTvCuratedDetail(tvMode, site, v)

        @JvmStatic
        fun toCuratedDetailVideo(v: Cms.Video): Cms.Video =
            KinoMainStartupAndCrashGuard.toCuratedDetailVideo(v)

        @JvmStatic
        fun isRedirectListing(v: Cms.Video?): Boolean =
            v != null && ListingRoute.isRedirect(v.tag, v.action, v.id)

        @JvmStatic
        fun detectFormFactor(base: Context?, widthPixels: Int, heightPixels: Int, densityDpi: Int): Int =
            KinoMainPoolAndFormFactorSupport.detectFormFactor(base!!, widthPixels, heightPixels, densityDpi)

        @JvmStatic
        fun resizeStartupArtworkPool(pool: ThreadPoolExecutor, cap: Int) {
            if (cap > pool.maximumPoolSize) pool.maximumPoolSize = cap
            pool.corePoolSize = cap
            if (cap < pool.maximumPoolSize) pool.maximumPoolSize = cap
        }

        @JvmStatic
        fun startupHomeReady(
            libraryReady: Boolean,
            libraryOnDemand: Boolean,
            visibleRecommendation: Boolean
        ): Boolean = libraryReady || (libraryOnDemand && visibleRecommendation)

        private fun visibleStartupAction(action: View?, visible: Rect): Boolean =
            action != null &&
                action.isClickable &&
                action.isFocusable &&
                action.isEnabled &&
                action.isShown &&
                action.getGlobalVisibleRect(visible)

        private fun visibleStartupRecommendation(home: HomeScreen, visible: Rect): Boolean {
            if (visibleStartupAction(home.curatedHeroBtn, visible)) return true
            for (poster in home.curatedDramaCards) {
                if (visibleStartupAction(poster, visible)) return true
            }
            for (poster in home.curatedMovieCards) {
                if (visibleStartupAction(poster, visible)) return true
            }
            return false
        }

        @JvmStatic
        fun resolveDetailPortalSelection(detailLayer: View?): DetailPortalSelection? =
            KinoMainNavigationController.resolveDetailPortalSelection(detailLayer)

        @JvmStatic
        fun extractDetailPosterBitmap(posterView: View?): Bitmap? =
            KinoMainNavigationController.extractDetailPosterBitmap(posterView)

        @JvmStatic
        fun shouldPostOnboardingContainerFocus(tvMode: Boolean): Boolean = !tvMode

        @JvmStatic
        fun findVisibleFocusableByTag(node: View?, tag: Any?): View? =
            KinoMainNavigationController.findVisibleFocusableByTag(node, tag)

        @JvmStatic
        fun computeToastLayout(
            containerW: Int,
            dockW: Int,
            dockH: Int,
            dockGravity: Int,
            dockBottomMargin: Int,
            dockRightMargin: Int,
            dp10: Int,
            dp24: Int,
            dp32: Int,
            minWidthPx: Int,
            maxCapPx: Int
        ): IntArray =
            KinoUiLayoutPolicy.computeToastLayout(
                containerW,
                dockW,
                dockH,
                dockGravity,
                dockBottomMargin,
                dockRightMargin,
                dp10,
                dp24,
                dp32,
                minWidthPx,
                maxCapPx
            )

        @JvmStatic
        fun shouldPrewarmSiteOnStartup(s: Cms.Site?): Boolean =
            s != null && (s.supported() || HttpT4Engine.eligible(s))

        @JvmStatic
        fun recordStartupBootGuard(cacheDir: File?): Int =
            KinoMainNavigationController.recordStartupBootGuard(cacheDir)

        @JvmStatic
        fun clearStartupBootGuard(cacheDir: File?) {
            KinoMainNavigationController.clearStartupBootGuard(cacheDir)
        }

        @JvmStatic
        fun purgeVolatileCrashCaches(cacheDir: File?) {
            KinoMainNavigationController.purgeVolatileCrashCaches(cacheDir)
        }

        @JvmStatic
        fun clearRecoveredCrashSite(prefs: SharedPreferences?) {
            KinoMainNavigationController.clearRecoveredCrashSite(prefs)
        }

        @JvmStatic
        fun isMenuShortPress(action: Int, canceled: Boolean, flags: Int): Boolean =
            KinoMainNavigationController.isMenuShortPress(action, canceled, flags)
    }
}
