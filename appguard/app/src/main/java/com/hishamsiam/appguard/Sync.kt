package com.hishamsiam.appguard

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Moves data between the parent and the tablets through the shared mailbox.
 *
 *  parent → tablets : CONFIG  (the whole FamilyConfig, newest version wins)
 *  tablet → parent  : STATUS  (name, usage, installed apps, foreground app)
 *  tablet → parent  : REQUEST (child tapped "Ask parent" on the block screen)
 *
 * All network work runs on one background thread; results are posted to the main thread.
 */
object Sync {
    private const val TAG = "AppGuard.Sync"
    const val ACTION_CHANGED = "com.hishamsiam.appguard.CHANGED"

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)

    /** Runs a full sync for whichever role this build has. */
    fun syncNow(ctx: Context, callback: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        if (!busy.compareAndSet(false, true)) { callback?.let { main.post { it("Already syncing…") } }; return }
        executor.execute {
            val store = Store.get(app)
            val summary = try {
                if (!store.mailConfig.isConfigured) "Mailbox not set up"
                else if (store.role == Role.PARENT) parentSync(app) else childSync(app, sendStatus = true)
            } catch (e: Exception) {
                Log.w(TAG, "sync failed", e)
                "Sync failed: ${e.message ?: e.javaClass.simpleName}"
            } finally { busy.set(false) }
            store.lastSyncTime = System.currentTimeMillis()
            store.lastSyncResult = summary
            notifyChanged(app)
            callback?.let { cb -> main.post { cb(summary) } }
        }
    }

    // ------------------------------------------------------------------ parent

    /** Marks the master config changed and pushes it on the next sync (now). */
    fun pushConfig(ctx: Context, callback: ((String) -> Unit)? = null) {
        val store = Store.get(ctx)
        val cfg = store.config
        cfg.version += 1
        cfg.updatedAt = System.currentTimeMillis()
        cfg.devices.values.forEach { d -> d.grants.removeAll { !it.isActive } }
        store.config = cfg
        store.configDirty = true
        syncNow(ctx, callback)
    }

    private fun parentSync(app: Context): String {
        val store = Store.get(app)
        val client = MailClient(store.mailConfig)
        var pushed = false
        if (store.configDirty) {
            val cfg = store.config
            client.send(MailClient.TYPE_CONFIG, "v${cfg.version}", cfg.toString())
            store.configDirty = false
            pushed = true
        }
        val items = client.fetch(days = 7, deleteTypes = setOf(MailClient.TYPE_STATUS, MailClient.TYPE_REQUEST), keepNewestConfigs = 3)
        // A reinstalled or second parent phone adopts the newest rules already in the mailbox.
        var recovered = false
        if (!store.configDirty) {
            val newest = items.filter { it.type == MailClient.TYPE_CONFIG }.maxByOrNull { it.date }
            val cfg = newest?.let { FamilyConfig.parse(it.body) }
            if (cfg != null && cfg.version > store.config.version) { store.config = cfg; recovered = true }
        }
        var statuses = 0; var requests = 0
        for (it in items) {
            if (store.isProcessed(it.messageId)) continue
            store.markProcessed(it.messageId)
            when (it.type) {
                MailClient.TYPE_STATUS -> DeviceStatus.parse(it.body)?.let { s -> if (s.deviceId.isNotEmpty()) { store.putStatus(s); statuses++ } }
                MailClient.TYPE_REQUEST -> ChildRequest.parse(it.body)?.let { r ->
                    if (store.addRequest(r)) {
                        requests++
                        Notifier.notify(app, r.id.hashCode(), "${r.deviceName} asks for ${r.label}", "Open AppGuard to allow or deny.")
                    }
                }
            }
        }
        return buildString {
            append("Synced ").append(fmt(System.currentTimeMillis()))
            if (pushed) append(" · rules sent")
            if (recovered) append(" · rules v${store.config.version} restored from mailbox")
            if (statuses > 0) append(" · $statuses status update(s)")
            if (requests > 0) append(" · $requests new request(s)")
        }
    }

    // ------------------------------------------------------------------- child

    /** Sends an "Ask parent" request for [target]. */
    fun sendRequest(ctx: Context, target: Target, callback: (Result<Unit>) -> Unit) {
        val app = ctx.applicationContext
        executor.execute {
            val store = Store.get(app)
            val result = runCatching {
                val cfg = store.mailConfig
                if (!cfg.isConfigured) throw IllegalStateException("Mailbox not set up")
                val label = Policy(app).labelFor(target)
                val r = ChildRequest(store.deviceId, store.childName.ifBlank { Build.MODEL }, target, label, System.currentTimeMillis())
                MailClient(cfg).send(MailClient.TYPE_REQUEST, "${r.deviceId} ${r.time}", r.toString())
                store.markRequestSent(target)
            }
            main.post { callback(result.map { }) }
        }
        // Follow up with a sync shortly after, so an immediate answer is picked up quickly.
        main.postDelayed({ syncNow(app) }, 60_000L)
    }

    private fun childSync(app: Context, sendStatus: Boolean): String {
        val store = Store.get(app)
        val client = MailClient(store.mailConfig)
        val items = client.fetch(days = 14)
        val newest = items.filter { it.type == MailClient.TYPE_CONFIG }.maxByOrNull { it.date }
        var applied = false
        if (newest != null) {
            val cfg = FamilyConfig.parse(newest.body)
            if (cfg != null && cfg.version > store.config.version) {
                store.config = cfg
                applied = true
                // A grant or rule change answers an outstanding request.
                val mine = cfg.devices[store.deviceId]
                if (mine != null) {
                    for ((key, _) in store.sentRequests()) {
                        val t = Target.fromKey(key) ?: continue
                        if (mine.activeGrant(t) != null || isNowAllowedByRule(mine, t)) store.clearRequest(t)
                    }
                }
                Notifier.notify(app, 2, "Rules updated", "New rules from your parent are now active (v${cfg.version}).")
            }
        }
        if (sendStatus) {
            client.send(MailClient.TYPE_STATUS, store.deviceId, buildStatus(app).toString())
            store.lastStatusSent = System.currentTimeMillis()
        }
        return "Synced ${fmt(System.currentTimeMillis())}" + (if (applied) " · rules v${store.config.version} applied" else "") +
            (if (store.myRules() == null) " · waiting for rules from parent" else "")
    }

    private fun isNowAllowedByRule(r: DeviceRules, t: Target): Boolean = when (t.kind) {
        Kind.APP -> r.apps[t.id]?.allowed == true
        Kind.WEB -> r.sites.entries.any { Domains.matches(t.id, it.key) && it.value.allowed }
    }

    fun buildStatus(app: Context): DeviceStatus {
        val store = Store.get(app)
        val s = DeviceStatus()
        s.deviceId = store.deviceId
        s.name = store.childName.ifBlank { Build.MODEL }
        s.time = System.currentTimeMillis()
        s.configVersion = store.config.version
        s.foreground = GuardAccessibilityService.instance?.lastForeground ?: ""
        s.usageToday = Usage(app).todayMap()
        s.apps = Apps.launchable(app).filter { it.pkg != app.packageName }.map { it.pkg to it.label }
        s.accessibility = GuardAccessibilityService.isRunning
        s.admin = GuardDeviceAdminReceiver.isAdminActive(app)
        s.model = "${Build.MANUFACTURER} ${Build.MODEL}"
        return s
    }

    fun notifyChanged(app: Context) {
        app.sendBroadcast(Intent(ACTION_CHANGED).setPackage(app.packageName))
    }

    fun fmt(t: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t))
    fun fmtDateTime(t: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(t))
}
