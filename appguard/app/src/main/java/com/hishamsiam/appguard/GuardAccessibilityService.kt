package com.hishamsiam.appguard

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Child tablets only. Watches what is on screen, counts usage, and covers any
 * app or website the rules do not allow with [BlockedActivity]. Also hosts the
 * timer that re-checks limits and runs a mailbox sync every few minutes.
 */
class GuardAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "AppGuard.A11y"
        @Volatile var instance: GuardAccessibilityService? = null
        val isRunning: Boolean get() = instance != null
        private const val TICK_MS = 15_000L
        private const val DEBOUNCE_MS = 1_500L
        private const val SYNC_MS = 3 * 60_000L
    }

    private lateinit var store: Store
    private lateinit var policy: Policy
    private lateinit var usage: Usage
    private val handler = Handler(Looper.getMainLooper())
    private var lastBlockKey: String? = null
    private var lastBlockAt = 0L
    private var lastSyncAt = 0L
    private var lastTickAt = 0L
    @Volatile var lastForeground: String = ""
        private set

    private val tick = object : Runnable {
        override fun run() {
            try { periodic() } catch (e: Exception) { Log.w(TAG, "tick failed", e) }
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        store = Store.get(this)
        policy = Policy(this)
        usage = Usage(this)
        instance = this
        serviceInfo = (serviceInfo ?: AccessibilityServiceInfo()).apply {
            eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            notificationTimeout = 150
        }
        lastTickAt = System.currentTimeMillis()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_MS)
        SyncJob.schedule(this)
        Log.i(TAG, "connected")
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (!::store.isInitialized) return
        val evPkg = event.packageName?.toString() ?: return
        if (evPkg == packageName) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val fg = foregroundPackage() ?: evPkg
                lastForeground = fg
                evaluate(fg)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> {
                if (!Apps.isBrowser(evPkg)) return
                val fg = foregroundPackage() ?: return
                if (fg != evPkg) return
                evaluate(fg)
            }
        }
    }

    /** Every [TICK_MS]: count usage, re-check the app in front, and sync the mailbox now and then. */
    private fun periodic() {
        val now = System.currentTimeMillis()
        val elapsed = ((now - lastTickAt) / 1000).toInt().coerceIn(0, 60)
        lastTickAt = now
        val screenOn = (getSystemService(POWER_SERVICE) as PowerManager).isInteractive
        val fg = foregroundPackage()
        if (fg != null) lastForeground = fg
        if (screenOn && fg != null && fg != packageName && elapsed > 0) {
            usage.add(fg, elapsed)
            evaluate(fg)
        }
        if (store.mailConfig.isConfigured && now - lastSyncAt >= SYNC_MS) {
            lastSyncAt = now
            Sync.syncNow(this)
        }
    }

    private fun evaluate(pkg: String) {
        if (pkg == packageName) return
        if (Apps.isBrowser(pkg)) {
            val appDecision = policy.evaluateApp(pkg)
            if (!appDecision.allowed) { block(Target.app(pkg), pkg, appDecision); return }
            val host = currentBrowserHost(pkg) ?: return
            val d = policy.evaluateHost(host)
            if (!d.allowed) block(Target.web(host), pkg, d)
            return
        }
        val d = policy.evaluateApp(pkg)
        if (!d.allowed) block(Target.app(pkg), pkg, d)
    }

    private fun block(target: Target, sourcePkg: String, d: Decision) {
        val now = System.currentTimeMillis()
        if (target.key == lastBlockKey && now - lastBlockAt < DEBOUNCE_MS) return
        lastBlockKey = target.key
        lastBlockAt = now
        Log.i(TAG, "blocking ${target.key}: ${d.reason}")
        val i = Intent(this, BlockedActivity::class.java)
            .putExtra(BlockedActivity.EXTRA_KIND, target.kind.name)
            .putExtra(BlockedActivity.EXTRA_ID, target.id)
            .putExtra(BlockedActivity.EXTRA_SOURCE_PKG, sourcePkg)
            .putExtra(BlockedActivity.EXTRA_REASON, d.reason)
            .putExtra(BlockedActivity.EXTRA_DETAIL, d.detail)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        try { startActivity(i) } catch (e: Exception) { Log.w(TAG, "cannot start block screen", e) }
    }

    /** Package of the focused application window, ignoring keyboards and system overlays. */
    private fun foregroundPackage(): String? {
        try {
            val ws = windows ?: return rootInActiveWindow?.packageName?.toString()
            var fallback: String? = null
            for (w in ws) {
                if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val p = w.root?.packageName?.toString() ?: continue
                if (w.isFocused || w.isActive) return p
                if (fallback == null) fallback = p
            }
            return fallback ?: rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            return rootInActiveWindow?.packageName?.toString()
        }
    }

    /** Reads the address bar of a known browser and returns the host it shows, if any. */
    private fun currentBrowserHost(pkg: String): String? {
        val root = rootInActiveWindow ?: return null
        if (root.packageName?.toString() != pkg) return null
        try {
            for (id in Apps.BROWSERS[pkg] ?: emptyList()) {
                val nodes = root.findAccessibilityNodeInfosByViewId(id) ?: continue
                for (n in nodes) {
                    val text = n.text?.toString() ?: n.contentDescription?.toString() ?: continue
                    hostOf(text)?.let { return it }
                }
            }
            return findUrlField(root, 0)
        } catch (_: Exception) {
            return null
        }
    }

    private fun findUrlField(node: AccessibilityNodeInfo?, depth: Int): String? {
        if (node == null || depth > 14) return null
        val cls = node.className?.toString() ?: ""
        if (node.isEditable || cls.endsWith("EditText") || cls.endsWith("UrlBar")) {
            node.text?.toString()?.let { t -> hostOf(t)?.let { return it } }
        }
        for (i in 0 until node.childCount) {
            val h = findUrlField(node.getChild(i), depth + 1)
            if (h != null) return h
        }
        return null
    }

    private fun hostOf(text: String): String? {
        val t = text.trim()
        if (t.isEmpty() || t.contains(' ') && !t.startsWith("http")) return null
        val host = Domains.normalize(t.substringBefore(' '))
        return if (Domains.looksLikeHost(host)) host else null
    }

    fun goBack() { performGlobalAction(GLOBAL_ACTION_BACK) }
}
