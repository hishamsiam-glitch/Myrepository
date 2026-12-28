package com.hishamsiam.appguard

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Home screen on a child tablet: protection status, setup checklist, today's rules. */
class ChildMainActivity : Activity() {

    private lateinit var store: Store
    private lateinit var policy: Policy

    private val changeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_child_main)
        store = Store.get(this)
        policy = Policy(this)

        findViewById<Button>(R.id.btnSync).setOnClickListener {
            it.isEnabled = false
            Sync.syncNow(this) { msg -> it.isEnabled = true; Toast.makeText(this, msg, Toast.LENGTH_LONG).show(); refresh() }
        }
        findViewById<Button>(R.id.btnParent).setOnClickListener { PinDialog.verify(this) { parentMenu() } }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        if (!store.mailConfig.isConfigured) startActivity(Intent(this, MailboxSetupActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter(Sync.ACTION_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(changeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(changeReceiver, filter)
        refresh()
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(changeReceiver) }
    }

    private fun parentMenu() {
        val items = arrayOf(
            getString(R.string.menu_mailbox),
            getString(R.string.btn_unlock_settings),
            getString(if (store.protectionEnabled) R.string.menu_protection_off else R.string.menu_protection_on),
            getString(R.string.menu_clear_local_grants),
            getString(R.string.s_disable_admin),
        )
        AlertDialog.Builder(this).setTitle(R.string.btn_parent).setItems(items) { _, which ->
            when (which) {
                0 -> startActivity(Intent(this, MailboxSetupActivity::class.java))
                1 -> { store.addLocalGrant(Grant(Target.app(Policy.SETTINGS_PKG), System.currentTimeMillis() + 10 * 60_000L, "pin")); Sync.notifyChanged(this); toast("Settings unlocked for 10 minutes") }
                2 -> { store.protectionEnabled = !store.protectionEnabled; Sync.notifyChanged(this); refresh() }
                3 -> { store.clearLocalGrants(); Sync.notifyChanged(this); refresh() }
                4 -> { GuardDeviceAdminReceiver.deactivate(this); refresh() }
            }
        }.show()
    }

    private fun accessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = "$packageName/${GuardAccessibilityService::class.java.name}"
        return enabled.split(':').any { it.equals(me, true) || it.equals("$packageName/.GuardAccessibilityService", true) }
    }

    private fun notificationsAllowed(): Boolean =
        Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun batteryExempt(): Boolean = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun refresh() {
        val a11y = accessibilityEnabled()
        val rules = store.myRules()
        val protected = a11y && rules != null && store.protectionEnabled
        findViewById<TextView>(R.id.statusText).apply {
            text = when {
                protected -> getString(R.string.status_protected)
                !store.protectionEnabled -> getString(R.string.status_paused)
                rules == null -> getString(R.string.status_waiting_rules)
                else -> getString(R.string.status_unprotected)
            }
            setTextColor(getColor(if (protected) R.color.ok else R.color.danger))
        }
        findViewById<TextView>(R.id.deviceText).text = getString(R.string.device_line, store.childName.ifBlank { Build.MODEL }, store.deviceId)
        findViewById<TextView>(R.id.lastSyncText).text = getString(
            R.string.last_sync,
            if (store.lastSyncTime == 0L) getString(R.string.mail_never) else store.lastSyncResult.ifBlank { Sync.fmt(store.lastSyncTime) },
        )

        val setup = findViewById<LinearLayout>(R.id.setupList)
        setup.removeAllViews()
        addSetup(setup, getString(R.string.setup_mail), store.mailConfig.isConfigured, null) { startActivity(Intent(this, MailboxSetupActivity::class.java)) }
        addSetup(setup, getString(R.string.setup_accessibility), a11y, getString(R.string.setup_accessibility_hint)) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        addSetup(setup, getString(R.string.setup_admin), GuardDeviceAdminReceiver.isAdminActive(this), null) {
            startActivity(GuardDeviceAdminReceiver.requestActivation(this))
        }
        addSetup(setup, getString(R.string.setup_rules), rules != null, getString(R.string.setup_rules_hint)) {
            Sync.syncNow(this) { msg -> toast(msg); refresh() }
        }
        addSetup(setup, getString(R.string.setup_notifications), notificationsAllowed(), null) {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        addSetup(setup, getString(R.string.setup_battery), batteryExempt(), null) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        addSetup(setup, getString(R.string.setup_overlay), Settings.canDrawOverlays(this), null) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        val allDone = store.mailConfig.isConfigured && a11y && GuardDeviceAdminReceiver.isAdminActive(this) && rules != null &&
            notificationsAllowed() && batteryExempt() && Settings.canDrawOverlays(this)
        findViewById<View>(R.id.setupCard).visibility = if (allDone) View.GONE else View.VISIBLE

        // Rules summary
        val summary = findViewById<TextView>(R.id.rulesText)
        if (rules == null) summary.setText(R.string.rules_none)
        else {
            val usage = Usage(this)
            val used = usage.totalMinutes(policy.exemptPackages(rules))
            val sb = StringBuilder()
            sb.append(getString(R.string.rules_screen_time, Window.describeList(rules.screenWindows))).append('\n')
            if (rules.screenDailyMinutes > 0) sb.append(getString(R.string.rules_daily, used, rules.screenDailyMinutes)).append('\n')
            else sb.append(getString(R.string.rules_used, used)).append('\n')
            val allowedApps = rules.apps.filter { it.value.allowed }
            sb.append(getString(if (rules.mode == DeviceRules.MODE_ALLOWLIST) R.string.rules_mode_allow else R.string.rules_mode_block, allowedApps.size, rules.apps.size - allowedApps.size)).append('\n')
            for ((pkg, rule) in allowedApps) {
                sb.append("• ").append(Apps.label(this, pkg)).append(": ").append(rule.summary())
                val m = usage.minutes(pkg)
                if (m > 0) sb.append(" (").append(m).append(" min today)")
                sb.append('\n')
            }
            val grants = (store.localGrants() + rules.grants).filter { it.isActive }
            if (grants.isNotEmpty()) {
                sb.append(getString(R.string.rules_grants)).append('\n')
                for (g in grants) sb.append("• ").append(policy.labelFor(g.target)).append(" ").append(getString(R.string.until, Sync.fmt(g.until))).append('\n')
            }
            summary.text = sb.toString().trimEnd()
        }
    }

    private fun addSetup(parent: LinearLayout, title: String, done: Boolean, hint: String?, onOpen: () -> Unit) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_setup, parent, false)
        v.findViewById<TextView>(R.id.setupState).apply {
            text = if (done) "✓" else "○"
            setTextColor(getColor(if (done) R.color.ok else R.color.warn))
        }
        v.findViewById<TextView>(R.id.setupTitle).text = title
        v.findViewById<TextView>(R.id.setupHint).apply { if (hint != null && !done) { text = hint; visibility = View.VISIBLE } }
        v.findViewById<Button>(R.id.setupButton).apply {
            setText(if (done) R.string.btn_done else R.string.btn_open)
            isEnabled = !done
            setOnClickListener { runCatching { onOpen() }.onFailure { toast(it.message ?: "error") } }
        }
        parent.addView(v)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
