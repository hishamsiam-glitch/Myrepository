package com.hishamsiam.appguard

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Parent phone: all tablets, pending requests, and the way into each tablet's rules. */
class ParentMainActivity : Activity() {

    private lateinit var store: Store
    private val handler = Handler(Looper.getMainLooper())
    private val changeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { refresh() }
    }
    private val autoSync = object : Runnable {
        override fun run() { Sync.syncNow(this@ParentMainActivity); handler.postDelayed(this, 60_000L) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_parent_main)
        store = Store.get(this)

        findViewById<Button>(R.id.btnSync).setOnClickListener {
            it.isEnabled = false
            Sync.syncNow(this) { msg -> it.isEnabled = true; toast(msg); refresh() }
        }
        findViewById<Button>(R.id.btnMailbox).setOnClickListener { startActivity(Intent(this, MailboxSetupActivity::class.java)) }
        findViewById<Button>(R.id.btnPin).setOnClickListener {
            PinDialog.create(this) { pin ->
                val cfg = store.config; cfg.pin = pin; store.config = cfg
                Sync.pushConfig(this) { toast(it) }
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (!store.mailConfig.isConfigured) startActivity(Intent(this, MailboxSetupActivity::class.java))
        else if (!store.hasPin) PinDialog.create(this) { pin -> val cfg = store.config; cfg.pin = pin; store.config = cfg; Sync.pushConfig(this) }
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(Sync.ACTION_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(changeReceiver, filter)
        handler.post(autoSync)
        refresh()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(autoSync)
        runCatching { unregisterReceiver(changeReceiver) }
    }

    private fun refresh() {
        val cfg = store.config
        findViewById<TextView>(R.id.statusText).text = when {
            !store.mailConfig.isConfigured -> getString(R.string.parent_no_mailbox)
            !store.hasPin -> getString(R.string.parent_no_pin)
            else -> getString(R.string.parent_ready, cfg.version)
        }
        findViewById<TextView>(R.id.lastSyncText).text = getString(
            R.string.last_sync,
            if (store.lastSyncTime == 0L) getString(R.string.mail_never) else store.lastSyncResult.ifBlank { Sync.fmt(store.lastSyncTime) },
        ) + if (store.configDirty) " · " + getString(R.string.unsent_changes) else ""

        // Requests
        val reqList = findViewById<LinearLayout>(R.id.requestsList)
        reqList.removeAllViews()
        val requests = store.requests()
        findViewById<View>(R.id.requestsCard).visibility = if (requests.isEmpty()) View.GONE else View.VISIBLE
        for (r in requests) {
            val v = LayoutInflater.from(this).inflate(R.layout.item_request, reqList, false)
            v.findViewById<TextView>(R.id.reqTitle).text = getString(R.string.request_title, r.deviceName, r.label)
            v.findViewById<TextView>(R.id.reqSubtitle).text = "${r.target.id} · ${Sync.fmtDateTime(r.time)}"
            v.findViewById<Button>(R.id.btnAllow30).setOnClickListener { grant(r, 30) }
            v.findViewById<Button>(R.id.btnAllow60).setOnClickListener { grant(r, 60) }
            v.findViewById<Button>(R.id.btnAllowAlways).setOnClickListener { allowPermanently(r) }
            v.findViewById<Button>(R.id.btnDeny).setOnClickListener { store.removeRequest(r.id); refresh() }
            reqList.addView(v)
        }

        // Devices
        val devList = findViewById<LinearLayout>(R.id.devicesList)
        devList.removeAllViews()
        val statuses = store.statuses()
        val ids = LinkedHashSet<String>()
        ids.addAll(statuses.keys); ids.addAll(cfg.devices.keys)
        if (ids.isEmpty()) {
            val t = TextView(this); t.setText(R.string.devices_empty); t.setTextColor(getColor(R.color.text_secondary)); t.textSize = 13f
            devList.addView(t)
        }
        for (id in ids) {
            val st = statuses[id]
            val rules = cfg.devices[id]
            val v = LayoutInflater.from(this).inflate(R.layout.item_device, devList, false)
            v.findViewById<TextView>(R.id.devName).text = rules?.name?.ifBlank { null } ?: st?.name?.ifBlank { null } ?: id
            val lines = ArrayList<String>()
            if (st != null) {
                lines.add(getString(R.string.dev_last_seen, Sync.fmtDateTime(st.time)) + (if (st.model.isNotBlank()) " · ${st.model}" else ""))
                if (st.foreground.isNotBlank()) lines.add(getString(R.string.dev_foreground, st.apps.firstOrNull { it.first == st.foreground }?.second ?: st.foreground))
                val total = st.usageToday.values.sum()
                if (total > 0) lines.add(getString(R.string.dev_usage, total))
                if (!st.accessibility) lines.add(getString(R.string.dev_no_a11y))
                if (rules != null && st.configVersion < cfg.version) lines.add(getString(R.string.dev_old_rules, st.configVersion, cfg.version))
            } else lines.add(getString(R.string.dev_never_seen))
            lines.add(if (rules == null) getString(R.string.dev_no_rules) else getString(R.string.dev_rules_summary, rules.apps.count { it.value.allowed }, Window.describeList(rules.screenWindows)))
            v.findViewById<TextView>(R.id.devDetails).text = lines.joinToString("\n")
            v.findViewById<TextView>(R.id.devState).apply {
                text = if (rules == null) "!" else "✓"
                setTextColor(getColor(if (rules == null) R.color.warn else R.color.ok))
            }
            v.setOnClickListener { startActivity(Intent(this, DeviceRulesActivity::class.java).putExtra(DeviceRulesActivity.EXTRA_DEVICE_ID, id)) }
            devList.addView(v)
        }
    }

    private fun grant(r: ChildRequest, minutes: Int) {
        val cfg = store.config
        val rules = cfg.devices.getOrPut(r.deviceId) { DeviceRules(name = r.deviceName) }
        rules.grants.removeAll { it.target == r.target }
        rules.grants.add(Grant(r.target, System.currentTimeMillis() + minutes * 60_000L, "request"))
        store.config = cfg
        store.removeRequest(r.id)
        Sync.pushConfig(this) { toast(it) }
        refresh()
    }

    private fun allowPermanently(r: ChildRequest) {
        val cfg = store.config
        val rules = cfg.devices.getOrPut(r.deviceId) { DeviceRules(name = r.deviceName) }
        val map = if (r.target.kind == Kind.APP) rules.apps else rules.sites
        val rule = map.getOrPut(r.target.id) { Rule(label = r.label) }
        rule.allowed = true
        if (rule.label.isEmpty()) rule.label = r.label
        store.config = cfg
        store.removeRequest(r.id)
        Sync.pushConfig(this) { toast(it) }
        refresh()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
