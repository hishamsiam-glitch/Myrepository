package com.hishamsiam.appguard

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast

/** Full-screen "blocked" page shown over any app or website the rules do not allow. */
class BlockedActivity : Activity() {

    companion object {
        const val EXTRA_KIND = "kind"
        const val EXTRA_ID = "id"
        const val EXTRA_SOURCE_PKG = "source"
        const val EXTRA_REASON = "reason"
        const val EXTRA_DETAIL = "detail"
        private const val RECHECK_MS = 30_000L
    }

    private lateinit var store: Store
    private lateinit var policy: Policy
    private lateinit var target: Target
    private var sourcePkg: String? = null
    private var reason = ""
    private var detail = ""
    private val handler = Handler(Looper.getMainLooper())

    private val changeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { closeIfAllowed(); render() }
    }

    private val recheck = object : Runnable {
        override fun run() { closeIfAllowed(); render(); handler.postDelayed(this, RECHECK_MS) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_blocked)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = Store.get(this)
        policy = Policy(this)
        readIntent(intent)

        findViewById<Button>(R.id.btnRequest).setOnClickListener { sendRequest() }
        findViewById<Button>(R.id.btnCheck).setOnClickListener { v ->
            v.isEnabled = false
            Sync.syncNow(this) { msg -> v.isEnabled = true; status(msg); closeIfAllowed(); render() }
        }
        findViewById<Button>(R.id.btnHome).setOnClickListener { goHome() }
        findViewById<Button>(R.id.btnBack).setOnClickListener {
            val svc = GuardAccessibilityService.instance
            if (svc != null) { finish(); handler.postDelayed({ svc.goBack() }, 150) } else goHome()
        }
        findViewById<Button>(R.id.btnAdminUnlock).setOnClickListener { adminUnlock() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
        render()
    }

    private fun readIntent(i: Intent) {
        val kind = runCatching { Kind.valueOf(i.getStringExtra(EXTRA_KIND) ?: "APP") }.getOrDefault(Kind.APP)
        val id = i.getStringExtra(EXTRA_ID) ?: packageName
        target = if (kind == Kind.APP) Target.app(id) else Target.web(id)
        sourcePkg = i.getStringExtra(EXTRA_SOURCE_PKG)
        reason = i.getStringExtra(EXTRA_REASON) ?: ""
        detail = i.getStringExtra(EXTRA_DETAIL) ?: ""
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(Sync.ACTION_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(changeReceiver, filter)
        handler.postDelayed(recheck, RECHECK_MS)
        closeIfAllowed()
        render()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(recheck)
        runCatching { unregisterReceiver(changeReceiver) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { goHome() }

    private fun goHome() {
        finish()
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun decisionNow(): Decision = when (target.kind) {
        Kind.APP -> policy.evaluateApp(target.id)
        Kind.WEB -> policy.evaluateHost(target.id)
    }

    private fun closeIfAllowed() { if (decisionNow().allowed) finish() }

    private fun render() {
        val d = decisionNow()
        if (!d.allowed) { reason = d.reason; detail = d.detail }
        val icon = findViewById<ImageView>(R.id.targetIcon)
        val name = findViewById<TextView>(R.id.targetName)
        val idView = findViewById<TextView>(R.id.targetId)
        if (target.kind == Kind.APP) {
            icon.setImageDrawable(Apps.icon(this, target.id) ?: getDrawable(R.drawable.ic_shield))
            name.text = Apps.label(this, target.id)
            idView.text = target.id
        } else {
            icon.setImageDrawable(getDrawable(R.drawable.ic_shield))
            name.text = target.id
            idView.text = sourcePkg?.let { Apps.label(this, it) } ?: ""
        }
        findViewById<TextView>(R.id.message).text = reason.ifBlank { getString(R.string.blocked_app_msg) }
        findViewById<TextView>(R.id.detail).text = detail

        val sent = store.sentRequests()[target.key]
        val btnRequest = findViewById<Button>(R.id.btnRequest)
        if (sent != null) {
            btnRequest.setText(R.string.btn_requested)
            btnRequest.isEnabled = false
            status(getString(R.string.request_sent_at, Sync.fmt(sent)))
        } else {
            btnRequest.setText(R.string.btn_request)
            btnRequest.isEnabled = store.mailConfig.isConfigured
            status(if (store.mailConfig.isConfigured) "" else getString(R.string.request_no_mail))
        }
        findViewById<View>(R.id.btnCheck).visibility = if (store.mailConfig.isConfigured) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnBack).visibility = if (target.kind == Kind.WEB) View.VISIBLE else View.GONE
    }

    private fun sendRequest() {
        val btn = findViewById<Button>(R.id.btnRequest)
        btn.isEnabled = false
        status(getString(R.string.request_sending))
        Sync.sendRequest(this, target) { result ->
            result.onSuccess { render() }
                .onFailure { e -> btn.isEnabled = true; status(getString(R.string.request_failed, e.message ?: e.javaClass.simpleName)) }
        }
    }

    private fun adminUnlock() {
        PinDialog.verify(this) {
            val options = arrayOf("15 minutes", "30 minutes", "1 hour", "2 hours", "Rest of today")
            val minutes = intArrayOf(15, 30, 60, 120, -1)
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.unlock_for, policy.labelFor(target)))
                .setItems(options) { _, which ->
                    val until = if (minutes[which] > 0) System.currentTimeMillis() + minutes[which] * 60_000L else endOfToday()
                    store.addLocalGrant(Grant(target, until, "pin"))
                    Sync.notifyChanged(this)
                    Toast.makeText(this, getString(R.string.unlocked_until, Sync.fmt(until)), Toast.LENGTH_LONG).show()
                    finish()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun endOfToday(): Long {
        val c = java.util.Calendar.getInstance()
        c.add(java.util.Calendar.DAY_OF_YEAR, 1)
        c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0)
        return c.timeInMillis
    }

    private fun status(text: String) { findViewById<TextView>(R.id.statusText).text = text }
}
