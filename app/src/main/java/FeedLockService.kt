package com.caasi.feedlock

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.net.toUri

/**
 * FeedLock (fork) — Instagram without the algorithm.
 *
 * Unlike upstream (which only whitelisted DM screens and therefore also blocked Stories),
 * this fork is a blacklist:
 *   - Reels tab      -> blocked, bounced back to the Home tab
 *   - Home tab       -> feed hidden under an overlay, Stories tray left visible and usable
 *   - Search/Explore -> Explore grid hidden, search bar left usable (search results are shown)
 *   - everything else (DMs, Stories viewer, profiles, single posts, notifications) -> untouched
 *     (profiles opened from Home/Explore are recognised as sub-pages by their back button)
 *
 * Screens are recognised primarily by Instagram's internal view IDs (language independent),
 * with content-description fallbacks in English and Italian.
 */
class FeedLockService : AccessibilityService() {

    private enum class Screen { HOME, REELS, EXPLORE, OTHER }

    private val igPkg = "com.instagram.android"
    private fun igId(name: String) = "$igPkg:id/$name"

    // Bottom navigation tabs (view IDs, then fallback content descriptions EN/IT)
    private val tabIds = mapOf(
        Screen.HOME to listOf("feed_switcher", "feed_tab"),
        Screen.REELS to listOf("clips_tab"),
        Screen.EXPLORE to listOf("search_tab"),
    )
    private val tabLabels = mapOf(
        Screen.HOME to listOf("home"),
        Screen.REELS to listOf("reels", "reel"),
        Screen.EXPLORE to listOf("search and explore", "explore", "search", "cerca ed esplora", "esplora", "cerca"),
    )

    // Stories tray on Home (the overlay starts right below it)
    private val storiesTrayIds = listOf("clips_stories_tray_container", "reels_tray_container", "stories_tray", "reels_tray")
    private val storyWords = listOf("story", "stories", "storia", "storie", "tray container")

    // Instagram 4xx: the Reels tab is gone, Reels live in Home under a "Feed | For you" switch
    private val forYouLabels = listOf("for you", "per te")
    private val clipsViewerIds = listOf("clips_viewer_view_pager", "root_clips_layout")

    // Search bar on the Explore tab
    private val searchBarIds = listOf("action_bar_search_edit_text", "search_edit_text")

    private var windowManager: WindowManager? = null
    private lateinit var audioManager: AudioManager
    private val handler = Handler(Looper.getMainLooper())

    private var feedOverlay: View? = null
    private var feedOverlayShowing = false
    private var feedOverlayTop = -1
    private var feedOverlayBottom = -1

    private var messageOverlay: View? = null
    private var messageOverlayShowing = false

    private var originalVolume = -1
    private var lastRedirect = 0L
    private val REDIRECT_COOLDOWN_MS = 1500L
    private val EVALUATE_DELAY_MS = 80L

    private var lastScreen: Screen? = null
    private var debuggable = false

    private val evaluateRunnable = Runnable { evaluate() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

        val inflater = LayoutInflater.from(this)
        feedOverlay = inflater.inflate(R.layout.overlay_reels_block, null)
        messageOverlay = inflater.inflate(R.layout.overlay_message, null)
        Log.d(TAG, "Service connected (debug dump: $debuggable)")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        if (event.packageName?.toString() == packageName) return
        val type = event.eventType
        if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return

        // Trailing debounce: Instagram fires content-changed events constantly,
        // we only look at the screen once it settles for a moment.
        handler.removeCallbacks(evaluateRunnable)
        handler.postDelayed(evaluateRunnable, EVALUATE_DELAY_MS)
    }

    private fun evaluate() {
        val root = rootInActiveWindow
        if (root == null) {
            return
        }
        val activePkg = root.packageName?.toString()
        if (activePkg != igPkg) {
            // Keyboard / notification shade aren't the active window, so this only
            // triggers when the user actually left Instagram.
            if (activePkg != "com.android.systemui") {
                hideFeedOverlay()
                lastScreen = null
            }
            return
        }

        val screenH = resources.displayMetrics.heightPixels
        val (screen, navTop) = detectScreen(root, screenH)

        if (debuggable && screen != lastScreen) {
            Log.d(TAG, "Screen: $lastScreen -> $screen (navTop=$navTop)")
            dumpTree(root)
        }
        lastScreen = screen

        when (screen) {
            Screen.REELS -> {
                hideFeedOverlay()
                bounceFromReels(root)
            }
            Screen.HOME -> {
                if (isForYouSelected(root)) bounceFromForYou(root)
                val top = storiesTrayBottom(root, screenH)
                showFeedOverlay(top, navTop)
            }
            Screen.EXPLORE -> {
                val search = findSearchBar(root, screenH)
                val searching = search != null && (search.isFocused ||
                    (!search.text.isNullOrBlank() && !search.isShowingHintText))
                if (searching) {
                    hideFeedOverlay()
                } else {
                    val bounds = Rect()
                    search?.getBoundsInScreen(bounds)
                    val top = if (search != null) bounds.bottom + 8 else (screenH * 0.12).toInt()
                    showFeedOverlay(top, navTop)
                }
            }
            Screen.OTHER -> hideFeedOverlay()
        }
    }

    /** Returns which bottom tab is selected (if the tab bar is visible) and the tab bar's top edge. */
    private fun detectScreen(root: AccessibilityNodeInfo, screenH: Int): Pair<Screen, Int> {
        var navTop = -1
        var selected: Screen? = null
        var anyTabVisible = false
        val bounds = Rect()

        for ((screen, ids) in tabIds) {
            for (id in ids) {
                for (node in root.findAccessibilityNodeInfosByViewId(igId(id))) {
                    if (!node.isVisibleToUser) continue
                    anyTabVisible = true
                    node.getBoundsInScreen(bounds)
                    if (navTop < 0 || bounds.top < navTop) navTop = bounds.top
                    if (node.isSelected || hasSelectedDescendant(node)) selected = screen
                }
            }
        }

        // Fallback: look for selected nodes in the bottom 20% whose description matches a tab name
        if (!anyTabVisible) {
            val found = mutableListOf<AccessibilityNodeInfo>()
            collect(root, found) { n ->
                n.getBoundsInScreen(bounds)
                n.isVisibleToUser && bounds.top > screenH * 0.8 && labelOf(n) != null
            }
            for (node in found) {
                val screen = tabScreenForLabel(labelOf(node)!!) ?: continue
                anyTabVisible = true
                node.getBoundsInScreen(bounds)
                if (navTop < 0 || bounds.top < navTop) navTop = bounds.top
                if (node.isSelected) selected = screen
            }
        }

        // No tab bar visible => full-screen thing (Story viewer, DM thread, post, camera): allowed
        if (!anyTabVisible) return Screen.OTHER to -1

        // Some Instagram versions don't expose the selected state: the Stories tray only exists on Home
        if (selected == null && storiesTrayIds.any { id ->
                root.findAccessibilityNodeInfosByViewId(igId(id)).any { it.isVisibleToUser } }) {
            selected = Screen.HOME
        }

        // Each tab keeps its own back stack: a profile opened from Home still has Home selected.
        // Sub-pages have a back button, the tab roots (feed, Explore grid) don't.
        if ((selected == Screen.HOME || selected == Screen.EXPLORE) && hasBackButton(root, screenH)) {
            return Screen.OTHER to navTop
        }
        return (selected ?: Screen.OTHER) to navTop
    }

    private val backIds = listOf("action_bar_button_back")
    private val backLabels = listOf("back", "indietro", "torna indietro")

    private fun hasBackButton(root: AccessibilityNodeInfo, screenH: Int): Boolean {
        val bounds = Rect()
        for (id in backIds) {
            for (node in root.findAccessibilityNodeInfosByViewId(igId(id))) {
                node.getBoundsInScreen(bounds)
                if (node.isVisibleToUser && bounds.top < screenH * 0.15) return true
            }
        }
        val found = mutableListOf<AccessibilityNodeInfo>()
        collect(root, found) { n ->
            val d = labelOf(n)?.lowercase()?.trim() ?: return@collect false
            n.getBoundsInScreen(bounds)
            n.isVisibleToUser && bounds.top < screenH * 0.15 && d in backLabels
        }
        return found.isNotEmpty()
    }

    private fun tabScreenForLabel(label: String): Screen? {
        val l = label.lowercase().trim()
        // Exact match first so "home" in a random description doesn't count
        for ((screen, labels) in tabLabels) if (labels.any { l == it }) return screen
        return null
    }

    private fun labelOf(n: AccessibilityNodeInfo): String? =
        n.contentDescription?.toString()?.takeIf { it.isNotBlank() }

    private fun hasSelectedDescendant(node: AccessibilityNodeInfo, depth: Int = 0): Boolean {
        if (depth > 3) return false
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            if (c.isSelected || hasSelectedDescendant(c, depth + 1)) return true
        }
        return false
    }

    /** Bottom edge of the Stories tray, or a sensible top for the overlay if the tray isn't visible. */
    private fun storiesTrayBottom(root: AccessibilityNodeInfo, screenH: Int): Int {
        val bounds = Rect()
        for (id in storiesTrayIds) {
            for (node in root.findAccessibilityNodeInfosByViewId(igId(id))) {
                if (!node.isVisibleToUser) continue
                node.getBoundsInScreen(bounds)
                if (bounds.bottom in 1 until screenH / 2) return bounds.bottom
            }
        }
        // Fallback: lowest node in the upper half whose description mentions a story
        val found = mutableListOf<AccessibilityNodeInfo>()
        collect(root, found) { n ->
            val d = n.contentDescription?.toString()?.lowercase() ?: return@collect false
            n.getBoundsInScreen(bounds)
            n.isVisibleToUser && bounds.bottom < screenH / 2 && storyWords.any { d.contains(it) }
        }
        var maxBottom = -1
        for (n in found) {
            n.getBoundsInScreen(bounds)
            if (bounds.bottom > maxBottom) maxBottom = bounds.bottom
        }
        if (maxBottom > 0) return maxBottom
        // Tray scrolled away: cover everything below the top app bar
        for (node in root.findAccessibilityNodeInfosByViewId(igId("merged_feeds_action_bar"))) {
            if (!node.isVisibleToUser) continue
            node.getBoundsInScreen(bounds)
            if (bounds.bottom in 1 until screenH / 2) return bounds.bottom
        }
        return (screenH * 0.10).toInt()
    }

    private fun findSearchBar(root: AccessibilityNodeInfo, screenH: Int): AccessibilityNodeInfo? {
        for (id in searchBarIds) {
            for (node in root.findAccessibilityNodeInfosByViewId(igId(id))) {
                if (node.isVisibleToUser) return node
            }
        }
        val bounds = Rect()
        val found = mutableListOf<AccessibilityNodeInfo>()
        collect(root, found) { n ->
            n.getBoundsInScreen(bounds)
            n.isVisibleToUser && n.isEditable && bounds.top < screenH * 0.25
        }
        return found.firstOrNull()
    }

    private fun collect(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        pred: (AccessibilityNodeInfo) -> Boolean,
    ) = collectRec(node, out, 0, pred)

    private fun collectRec(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
        pred: (AccessibilityNodeInfo) -> Boolean,
    ) {
        if (node == null || depth > 40 || out.size > 50) return
        if (pred(node)) out.add(node)
        for (i in 0 until node.childCount) collectRec(node.getChild(i), out, depth + 1, pred)
    }

    // ---- Actions -------------------------------------------------------------------------

    private fun bounceFromReels(root: AccessibilityNodeInfo) {
        val now = System.currentTimeMillis()
        if (now - lastRedirect < REDIRECT_COOLDOWN_MS) return
        lastRedirect = now

        showMessageOverlay()

        // Preferred: tap the Home tab (stays inside the app, Stories visible)
        val home = tabIds.getValue(Screen.HOME).asSequence()
            .flatMap { root.findAccessibilityNodeInfosByViewId(igId(it)).asSequence() }
            .firstOrNull { it.isVisibleToUser }
        val clicked = home?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        if (!clicked) {
            // Fallback: open the DM inbox via deep link
            try {
                startActivity(Intent(Intent.ACTION_VIEW, "instagram://direct-inbox".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                Log.e(TAG, "Deep link failed: ${e.message}")
                performGlobalAction(GLOBAL_ACTION_BACK)
            }
        }
        handler.postDelayed({ hideMessageOverlay() }, 1200)
    }

    /** Home's "For you" tab is the Reels feed. */
    private fun isForYouSelected(root: AccessibilityNodeInfo): Boolean {
        val titles = root.findAccessibilityNodeInfosByViewId(igId("tab_title"))
        val selected = titles.firstOrNull { it.isVisibleToUser && it.isSelected }
        if (selected != null) {
            val t = (selected.text ?: selected.contentDescription)?.toString()?.lowercase()?.trim()
            return t in forYouLabels
        }
        return clipsViewerIds.any { id ->
            root.findAccessibilityNodeInfosByViewId(igId(id)).any { it.isVisibleToUser }
        }
    }

    private fun bounceFromForYou(root: AccessibilityNodeInfo) {
        val now = System.currentTimeMillis()
        if (now - lastRedirect < REDIRECT_COOLDOWN_MS) return
        lastRedirect = now

        val feedTab = root.findAccessibilityNodeInfosByViewId(igId("tab_title")).firstOrNull {
            it.isVisibleToUser &&
                (it.text ?: it.contentDescription)?.toString()?.lowercase()?.trim() !in forYouLabels
        }
        var target = feedTab
        while (target != null && !target.isClickable) target = target.parent
        val clicked = target?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        Log.d(TAG, "For you -> Feed (clicked=$clicked)")
        if (!clicked) {
            // Fallback: open the DM inbox
            try {
                startActivity(Intent(Intent.ACTION_VIEW, "instagram://direct-inbox".toUri())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                Log.e(TAG, "Deep link failed: ${e.message}")
            }
        }
    }

    private fun overlayParams(height: Int, top: Int, touchable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        y = top
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    /** Covers the area between [top] and the tab bar. Touchable, so the feed underneath can't be scrolled. */
    private fun showFeedOverlay(top: Int, navTop: Int) {
        val view = feedOverlay ?: return
        val screenH = resources.displayMetrics.heightPixels
        val bottom = if (navTop > 0) navTop else screenH
        val height = bottom - top
        if (height <= 0) { hideFeedOverlay(); return }

        // Feed videos keep autoplaying under the overlay: mute them
        if (originalVolume == -1) {
            originalVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        }

        if (feedOverlayShowing && top == feedOverlayTop && bottom == feedOverlayBottom) return
        val params = overlayParams(height, top, touchable = true)
        try {
            if (feedOverlayShowing) windowManager?.updateViewLayout(view, params)
            else { windowManager?.addView(view, params); feedOverlayShowing = true }
            feedOverlayTop = top
            feedOverlayBottom = bottom
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show feed overlay: ${e.message}")
        }
    }

    private fun hideFeedOverlay() {
        if (originalVolume != -1) {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, originalVolume, 0)
            originalVolume = -1
        }
        if (!feedOverlayShowing) return
        try {
            windowManager?.removeView(feedOverlay)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide feed overlay: ${e.message}")
        }
        feedOverlayShowing = false
        feedOverlayTop = -1
        feedOverlayBottom = -1
    }

    private fun showMessageOverlay() {
        val view = messageOverlay ?: return
        if (messageOverlayShowing) return
        try {
            windowManager?.addView(view, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, 0, touchable = false))
            messageOverlayShowing = true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show message overlay: ${e.message}")
        }
    }

    private fun hideMessageOverlay() {
        if (!messageOverlayShowing) return
        try {
            windowManager?.removeView(messageOverlay)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to hide message overlay: ${e.message}")
        }
        messageOverlayShowing = false
    }

    // ---- Debug ---------------------------------------------------------------------------

    /** Debug builds only: logs the view tree so view IDs can be fixed when Instagram updates.
     *  Read it with: adb logcat -s FeedLock */
    private fun dumpTree(node: AccessibilityNodeInfo?, depth: Int = 0) {
        if (node == null || depth > 25) return
        val b = Rect().also { node.getBoundsInScreen(it) }
        val id = node.viewIdResourceName?.substringAfter(":id/") ?: "-"
        val desc = node.contentDescription?.toString()?.take(40) ?: ""
        if (node.isVisibleToUser && (id != "-" || desc.isNotEmpty())) {
            Log.d(TAG, "  ".repeat(depth) + "$id desc='$desc' sel=${node.isSelected} $b")
        }
        for (i in 0 until node.childCount) dumpTree(node.getChild(i), depth + 1)
    }

    override fun onInterrupt() {
        hideFeedOverlay()
        hideMessageOverlay()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        hideFeedOverlay()
        hideMessageOverlay()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "FeedLock"
    }
}
