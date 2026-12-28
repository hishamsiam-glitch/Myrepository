package com.hishamsiam.appguard

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/** Parent: everything about one tablet. Saving sends the new rules to all tablets. */
class DeviceRulesActivity : Activity() {

    companion object { const val EXTRA_DEVICE_ID = "deviceId" }

    private lateinit var store: Store
    private lateinit var deviceId: String
    private lateinit var rules: DeviceRules
    private var saved = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_device_rules)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        store = Store.get(this)
        deviceId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: run { finish(); return }
        val cfg = store.config
        val status = store.statuses()[deviceId]
        rules = cfg.devices[deviceId] ?: DeviceRules(name = status?.name ?: deviceId).also {
            // Sensible first rules: block everything except what the parent allows, Settings locked.
            it.mode = DeviceRules.MODE_ALLOWLIST
        }
        title = rules.name.ifBlank { deviceId }

        findViewById<EditText>(R.id.etName).setText(rules.name)
        val spMode = findViewById<Spinner>(R.id.spMode)
        spMode.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(getString(R.string.mode_allowlist), getString(R.string.mode_blocklist)))
        spMode.setSelection(if (rules.mode == DeviceRules.MODE_ALLOWLIST) 0 else 1, false)
        spMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { rules.mode = if (position == 0) DeviceRules.MODE_ALLOWLIST else DeviceRules.MODE_BLOCKLIST }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        val spSites = findViewById<Spinner>(R.id.spSitesMode)
        spSites.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(getString(R.string.sites_allowlist), getString(R.string.sites_blocklist)))
        spSites.setSelection(if (rules.sitesMode == DeviceRules.MODE_ALLOWLIST) 0 else 1, false)
        spSites.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { rules.sitesMode = if (position == 0) DeviceRules.MODE_ALLOWLIST else DeviceRules.MODE_BLOCKLIST }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        findViewById<Switch>(R.id.swBrowsers).apply { isChecked = rules.browsersAllowed; setOnCheckedChangeListener { _, c -> rules.browsersAllowed = c } }
        findViewById<Switch>(R.id.swBlockSettings).apply { isChecked = rules.blockSettings; setOnCheckedChangeListener { _, c -> rules.blockSettings = c } }
        findViewById<EditText>(R.id.etScreenMinutes).setText(if (rules.screenDailyMinutes > 0) rules.screenDailyMinutes.toString() else "")

        findViewById<Button>(R.id.btnScreenWindows).setOnClickListener {
            RuleDialogs.editWindows(this, getString(R.string.screen_time_windows), rules.screenWindows) { rules.screenWindows = it; render() }
        }
        findViewById<Button>(R.id.btnApps).setOnClickListener { stash(); startActivity(Intent(this, RuleListActivity::class.java).putExtra(EXTRA_DEVICE_ID, deviceId).putExtra(RuleListActivity.EXTRA_KIND, Kind.APP.name)) }
        findViewById<Button>(R.id.btnSites).setOnClickListener { stash(); startActivity(Intent(this, RuleListActivity::class.java).putExtra(EXTRA_DEVICE_ID, deviceId).putExtra(RuleListActivity.EXTRA_KIND, Kind.WEB.name)) }
        findViewById<Button>(R.id.btnAddGrant).setOnClickListener { addGrant() }
        findViewById<Button>(R.id.btnCopy).setOnClickListener { copyFrom() }
        findViewById<Button>(R.id.btnRemoveDevice).setOnClickListener {
            AlertDialog.Builder(this).setTitle(R.string.remove_device).setMessage(R.string.remove_device_msg)
                .setPositiveButton(R.string.ok) { _, _ ->
                    val c = store.config; c.devices.remove(deviceId); store.config = c; store.removeStatus(deviceId)
                    saved = true; Sync.pushConfig(this); finish()
                }.setNegativeButton(R.string.cancel, null).show()
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener { save(); finish() }
    }

    override fun onResume() {
        super.onResume()
        // Lists edited in RuleListActivity write straight into the stored config; pick them up.
        store.config.devices[deviceId]?.let { fresh -> rules.apps = fresh.apps; rules.sites = fresh.sites }
        render()
    }

    /** Writes the in-memory rules to the config without pushing, so sub-screens see them. */
    private fun stash() {
        readFields()
        val c = store.config; c.devices[deviceId] = rules; store.config = c
    }

    private fun readFields() {
        rules.name = findViewById<EditText>(R.id.etName).text.toString().trim()
        rules.screenDailyMinutes = findViewById<EditText>(R.id.etScreenMinutes).text.toString().toIntOrNull() ?: 0
    }

    private fun save() {
        readFields()
        val c = store.config; c.devices[deviceId] = rules; store.config = c
        saved = true
        Sync.pushConfig(this) { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
    }

    private fun render() {
        findViewById<TextView>(R.id.tvScreenWindows).text = Window.describeList(rules.screenWindows)
        val allowed = rules.apps.count { it.value.allowed }
        findViewById<Button>(R.id.btnApps).text = getString(R.string.apps_button, allowed, rules.apps.size - allowed)
        val sitesAllowed = rules.sites.count { it.value.allowed }
        findViewById<Button>(R.id.btnSites).text = getString(R.string.sites_button, sitesAllowed, rules.sites.size - sitesAllowed)

        val grants = findViewById<LinearLayout>(R.id.grantsList)
        grants.removeAllViews()
        val active = rules.grants.filter { it.isActive }
        if (active.isEmpty()) {
            val t = TextView(this); t.setText(R.string.grants_empty); t.setTextColor(getColor(R.color.text_secondary)); t.textSize = 13f; grants.addView(t)
        }
        val status = store.statuses()[deviceId]
        for (g in active) {
            val row = LayoutInflater.from(this).inflate(R.layout.item_window, grants, false)
            val label = if (g.target.kind == Kind.APP) status?.apps?.firstOrNull { it.first == g.target.id }?.second ?: rules.apps[g.target.id]?.label?.ifBlank { null } ?: g.target.id else g.target.id
            row.findViewById<TextView>(R.id.windowText).text = "$label · " + getString(R.string.until, Sync.fmtDateTime(g.until))
            row.findViewById<Button>(R.id.btnRemove).setOnClickListener { rules.grants.remove(g); render() }
            grants.addView(row)
        }

        val usage = findViewById<TextView>(R.id.tvUsage)
        if (status == null || status.usageToday.isEmpty()) usage.setText(R.string.usage_none)
        else usage.text = status.usageToday.entries.sortedByDescending { it.value }.take(12)
            .joinToString("\n") { (p, m) -> "• ${status.apps.firstOrNull { it.first == p }?.second ?: p}: $m min" }
    }

    private fun addGrant() {
        val status = store.statuses()[deviceId]
        val apps = (status?.apps ?: emptyList()).sortedBy { it.second.lowercase() }
        val names = apps.map { it.second } + listOf(getString(R.string.grant_website))
        AlertDialog.Builder(this).setTitle(R.string.add_grant).setItems(names.toTypedArray()) { _, which ->
            if (which < apps.size) pickDuration(Target.app(apps[which].first))
            else {
                val et = EditText(this); et.hint = "youtube.com"
                AlertDialog.Builder(this).setTitle(R.string.grant_website).setView(et)
                    .setPositiveButton(R.string.ok) { _, _ -> if (Domains.looksLikeHost(et.text.toString())) pickDuration(Target.web(et.text.toString())) }
                    .setNegativeButton(R.string.cancel, null).show()
            }
        }.show()
    }

    private fun pickDuration(target: Target) {
        val options = arrayOf("15 minutes", "30 minutes", "1 hour", "2 hours", "4 hours", "24 hours")
        val minutes = intArrayOf(15, 30, 60, 120, 240, 1440)
        AlertDialog.Builder(this).setTitle(R.string.grant_duration).setItems(options) { _, which ->
            rules.grants.removeAll { it.target == target }
            rules.grants.add(Grant(target, System.currentTimeMillis() + minutes[which] * 60_000L, "parent"))
            render()
        }.show()
    }

    private fun copyFrom() {
        val cfg = store.config
        val others = cfg.devices.filter { it.key != deviceId }
        if (others.isEmpty()) { Toast.makeText(this, R.string.copy_none, Toast.LENGTH_SHORT).show(); return }
        val ids = others.keys.toList()
        AlertDialog.Builder(this).setTitle(R.string.copy_from).setItems(others.values.map { it.name.ifBlank { "?" } }.toTypedArray()) { _, which ->
            rules.copyFrom(others[ids[which]]!!)
            findViewById<EditText>(R.id.etScreenMinutes).setText(if (rules.screenDailyMinutes > 0) rules.screenDailyMinutes.toString() else "")
            findViewById<Spinner>(R.id.spMode).setSelection(if (rules.mode == DeviceRules.MODE_ALLOWLIST) 0 else 1)
            findViewById<Spinner>(R.id.spSitesMode).setSelection(if (rules.sitesMode == DeviceRules.MODE_ALLOWLIST) 0 else 1)
            findViewById<Switch>(R.id.swBrowsers).isChecked = rules.browsersAllowed
            findViewById<Switch>(R.id.swBlockSettings).isChecked = rules.blockSettings
            render()
        }.show()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { save(); finish(); return true }
        return super.onOptionsItemSelected(item)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { save(); finish() }
}
