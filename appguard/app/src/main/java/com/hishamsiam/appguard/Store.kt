package com.hishamsiam.appguard

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Role { PARENT, CHILD }

data class MailConfig(
    val user: String,
    val password: String,
    val imapHost: String,
    val imapPort: Int,
    val smtpHost: String,
    val smtpPort: Int,
    val smtpSsl: Boolean,
) {
    val isConfigured: Boolean
        get() = user.isNotBlank() && password.isNotBlank() && imapHost.isNotBlank() && smtpHost.isNotBlank()
}

/**
 * All persistent local state, backed by SharedPreferences with JSON blobs.
 * The parent holds the master [FamilyConfig]; a child holds the copy it last
 * received plus its own usage counters and local (PIN) grants.
 */
class Store(context: Context) {
    private val ctx = context.applicationContext
    private val sp: SharedPreferences = ctx.getSharedPreferences("appguard", Context.MODE_PRIVATE)

    companion object {
        @Volatile private var instance: Store? = null
        fun get(context: Context): Store =
            instance ?: synchronized(this) { instance ?: Store(context).also { instance = it } }

        /** The parent flavor ships without the accessibility service; that is how a build knows its role. */
        fun roleOf(ctx: Context): Role = try {
            ctx.packageManager.getServiceInfo(ComponentName(ctx, GuardAccessibilityService::class.java), 0)
            Role.CHILD
        } catch (_: PackageManager.NameNotFoundException) { Role.PARENT }

        fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    }

    val role: Role get() = roleOf(ctx)

    // ----------------------------------------------------------------- common

    var mailConfig: MailConfig
        get() = MailConfig(
            user = sp.getString("mail_user", "") ?: "",
            password = sp.getString("mail_pass", "") ?: "",
            imapHost = sp.getString("imap_host", "") ?: "",
            imapPort = sp.getInt("imap_port", 993),
            smtpHost = sp.getString("smtp_host", "") ?: "",
            smtpPort = sp.getInt("smtp_port", 465),
            smtpSsl = sp.getBoolean("smtp_ssl", true),
        )
        set(c) = sp.edit()
            .putString("mail_user", c.user.trim())
            .putString("mail_pass", c.password)
            .putString("imap_host", c.imapHost.trim())
            .putInt("imap_port", c.imapPort)
            .putString("smtp_host", c.smtpHost.trim())
            .putInt("smtp_port", c.smtpPort)
            .putBoolean("smtp_ssl", c.smtpSsl)
            .apply()

    var lastSyncTime: Long
        get() = sp.getLong("last_sync", 0L)
        set(v) = sp.edit().putLong("last_sync", v).apply()

    var lastSyncResult: String
        get() = sp.getString("last_sync_result", "") ?: ""
        set(v) = sp.edit().putString("last_sync_result", v).apply()

    /** The family configuration: master copy on the parent, last received copy on a child. */
    var config: FamilyConfig
        get() = synchronized(this) { FamilyConfig.parse(sp.getString("config", "") ?: "") ?: FamilyConfig() }
        set(v) = synchronized(this) { sp.edit().putString("config", v.toString()).apply() }

    val hasConfig: Boolean get() = sp.contains("config")

    // ------------------------------------------------------------------ child

    val deviceId: String
        get() {
            sp.getString("device_id", null)?.let { return it }
            val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
            val rnd = SecureRandom()
            val id = (1..8).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
            sp.edit().putString("device_id", id).apply()
            return id
        }

    var childName: String
        get() = sp.getString("child_name", "") ?: ""
        set(v) = sp.edit().putString("child_name", v.trim()).apply()

    var protectionEnabled: Boolean
        get() = sp.getBoolean("protection_enabled", true)
        set(v) = sp.edit().putBoolean("protection_enabled", v).apply()

    /** Rules for this tablet, or null while the parent has not sent any yet. */
    fun myRules(): DeviceRules? = config.devices[deviceId]

    /** PIN comes from the parent's config; a child cannot change it. */
    fun checkPin(pin: String): Boolean {
        val p = config.pin
        return p.isNotEmpty() && p == pin
    }
    val hasPin: Boolean get() = config.pin.isNotEmpty()

    /** Grants made on the tablet itself with the PIN (not part of the synced config). */
    @Synchronized
    fun localGrants(): MutableList<Grant> {
        val arr = JSONArray(sp.getString("local_grants", "[]") ?: "[]")
        val out = ArrayList<Grant>()
        for (i in 0 until arr.length()) Grant.fromJson(arr.getJSONObject(i))?.let { if (it.isActive) out.add(it) }
        return out
    }

    @Synchronized
    fun addLocalGrant(g: Grant) {
        val list = localGrants().filter { it.target != g.target } + g
        sp.edit().putString("local_grants", JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()).apply()
    }

    @Synchronized
    fun clearLocalGrants() = sp.edit().remove("local_grants").apply()

    /** Requests this tablet sent and has not seen answered (for the block screen's "request sent" state). */
    @Synchronized
    fun sentRequests(): MutableMap<String, Long> {
        val o = JSONObject(sp.getString("sent_requests", "{}") ?: "{}")
        val out = LinkedHashMap<String, Long>()
        val cutoff = System.currentTimeMillis() - 6 * 60 * 60 * 1000L
        o.keys().forEach { k -> val t = o.optLong(k); if (t > cutoff) out[k] = t }
        return out
    }

    @Synchronized
    fun markRequestSent(target: Target) {
        val m = sentRequests(); m[target.key] = System.currentTimeMillis()
        sp.edit().putString("sent_requests", JSONObject(m as Map<*, *>).toString()).apply()
    }

    @Synchronized
    fun clearRequest(target: Target) {
        val m = sentRequests(); m.remove(target.key)
        sp.edit().putString("sent_requests", JSONObject(m as Map<*, *>).toString()).apply()
    }

    var lastStatusSent: Long
        get() = sp.getLong("last_status", 0L)
        set(v) = sp.edit().putLong("last_status", v).apply()

    // ------------------------------------------------------------------ parent

    /** Latest status per device id, as reported by the tablets. */
    @Synchronized
    fun statuses(): MutableMap<String, DeviceStatus> {
        val o = JSONObject(sp.getString("statuses", "{}") ?: "{}")
        val out = LinkedHashMap<String, DeviceStatus>()
        o.keys().forEach { k -> out[k] = DeviceStatus.fromJson(o.getJSONObject(k)) }
        return out
    }

    @Synchronized
    fun putStatus(s: DeviceStatus) {
        val o = JSONObject(sp.getString("statuses", "{}") ?: "{}")
        val old = o.optJSONObject(s.deviceId)?.let { DeviceStatus.fromJson(it) }
        if (old != null && old.time > s.time) return
        // Keep the app list from an older report when the new one omits it.
        if (s.apps.isEmpty() && old != null) s.apps = old.apps
        o.put(s.deviceId, s.toJson())
        sp.edit().putString("statuses", o.toString()).apply()
    }

    @Synchronized
    fun removeStatus(deviceId: String) {
        val o = JSONObject(sp.getString("statuses", "{}") ?: "{}")
        o.remove(deviceId)
        sp.edit().putString("statuses", o.toString()).apply()
    }

    @Synchronized
    fun requests(): MutableList<ChildRequest> {
        val arr = JSONArray(sp.getString("requests", "[]") ?: "[]")
        val out = ArrayList<ChildRequest>()
        for (i in 0 until arr.length()) ChildRequest.fromJson(arr.getJSONObject(i))?.let { out.add(it) }
        return out.sortedByDescending { it.time }.toMutableList()
    }

    @Synchronized
    fun addRequest(r: ChildRequest): Boolean {
        val list = requests()
        if (list.any { it.id == r.id }) return false
        list.removeAll { it.deviceId == r.deviceId && it.target == r.target }
        list.add(r)
        saveRequests(list)
        return true
    }

    @Synchronized
    fun removeRequest(id: String) = saveRequests(requests().filter { it.id != id })

    private fun saveRequests(list: List<ChildRequest>) =
        sp.edit().putString("requests", JSONArray().also { a -> list.forEach { a.put(it.toJson()) } }.toString()).apply()

    var configDirty: Boolean
        get() = sp.getBoolean("config_dirty", false)
        set(v) = sp.edit().putBoolean("config_dirty", v).apply()

    /** Message ids already handled, so a message is never applied twice. */
    @Synchronized
    fun isProcessed(messageId: String): Boolean {
        val arr = JSONArray(sp.getString("processed_ids", "[]") ?: "[]")
        for (i in 0 until arr.length()) if (arr.getString(i) == messageId) return true
        return false
    }

    @Synchronized
    fun markProcessed(messageId: String) {
        val arr = JSONArray(sp.getString("processed_ids", "[]") ?: "[]")
        arr.put(messageId)
        val max = 500
        val trimmed = if (arr.length() > max) JSONArray().also { n -> for (i in arr.length() - max until arr.length()) n.put(arr.getString(i)) } else arr
        sp.edit().putString("processed_ids", trimmed.toString()).apply()
    }
}
