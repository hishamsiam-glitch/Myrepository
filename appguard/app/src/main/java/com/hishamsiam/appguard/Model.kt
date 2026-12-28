package com.hishamsiam.appguard

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** Kind of thing a rule applies to. */
enum class Kind { APP, WEB }

/** An app (package name) or a website (domain). */
data class Target(val kind: Kind, val id: String) {
    val key: String get() = "${kind.name.lowercase()}:$id"

    companion object {
        fun app(pkg: String) = Target(Kind.APP, pkg.trim())
        fun web(host: String) = Target(Kind.WEB, Domains.normalize(host))
        fun fromKey(key: String): Target? {
            val i = key.indexOf(':')
            if (i <= 0) return null
            return when (key.substring(0, i)) {
                "app" -> app(key.substring(i + 1))
                "web" -> web(key.substring(i + 1))
                else -> null
            }
        }
    }
}

/**
 * A weekly time window. [days] use ISO numbering (1 = Monday … 7 = Sunday);
 * minutes are from midnight, local time. A window whose end is before its
 * start spans midnight (22:00–06:00 belongs to the day it starts on).
 */
data class Window(val days: Set<Int>, val startMin: Int, val endMin: Int) {

    fun isOpen(cal: Calendar = Calendar.getInstance()): Boolean {
        val today = isoDay(cal)
        val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        if (startMin == endMin) return days.contains(today) // 24 h window
        return if (startMin < endMin) {
            days.contains(today) && now >= startMin && now < endMin
        } else {
            (days.contains(today) && now >= startMin) ||
                (days.contains(yesterday(today)) && now < endMin)
        }
    }

    fun describe(): String = "${daysText()} ${hm(startMin)}–${hm(endMin)}"

    fun daysText(): String = when {
        days.size == 7 -> "Every day"
        days == setOf(1, 2, 3, 4, 5) -> "Mon–Fri"
        days == setOf(6, 7) -> "Sat–Sun"
        else -> days.sorted().joinToString(" ") { DAY_NAMES[it - 1] }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("days", JSONArray(days.sorted()))
        put("start", hm(startMin))
        put("end", hm(endMin))
    }

    companion object {
        val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val ALL_DAYS = setOf(1, 2, 3, 4, 5, 6, 7)

        fun isoDay(cal: Calendar): Int = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1
        private fun yesterday(iso: Int) = if (iso == 1) 7 else iso - 1
        fun hm(min: Int) = "%02d:%02d".format(min / 60, min % 60)
        fun parseHm(s: String): Int {
            val p = s.trim().split(':')
            return (p.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0)
        }

        fun fromJson(o: JSONObject): Window {
            val d = HashSet<Int>()
            val arr = o.optJSONArray("days")
            if (arr != null) for (i in 0 until arr.length()) d.add(arr.getInt(i))
            return Window(if (d.isEmpty()) ALL_DAYS else d, parseHm(o.optString("start", "00:00")), parseHm(o.optString("end", "00:00")))
        }

        fun listFromJson(arr: JSONArray?): MutableList<Window> {
            val out = ArrayList<Window>()
            if (arr != null) for (i in 0 until arr.length()) out.add(fromJson(arr.getJSONObject(i)))
            return out
        }

        fun listToJson(list: List<Window>): JSONArray = JSONArray().apply { list.forEach { put(it.toJson()) } }

        /** True when the list is empty (no restriction) or any window is open now. */
        fun anyOpen(list: List<Window>, cal: Calendar = Calendar.getInstance()): Boolean =
            list.isEmpty() || list.any { it.isOpen(cal) }

        fun describeList(list: List<Window>): String =
            if (list.isEmpty()) "Any time" else list.joinToString(", ") { it.describe() }
    }
}

/** Rule for one app or one website on one device. */
data class Rule(
    var allowed: Boolean = true,
    /** Ignore screen-time windows and limits entirely (e.g. Phone, Calculator). */
    var always: Boolean = false,
    var windows: MutableList<Window> = ArrayList(),
    /** 0 = no daily limit. */
    var dailyMinutes: Int = 0,
    var label: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("allowed", allowed)
        if (always) put("always", true)
        if (windows.isNotEmpty()) put("windows", Window.listToJson(windows))
        if (dailyMinutes > 0) put("dailyMinutes", dailyMinutes)
        if (label.isNotEmpty()) put("label", label)
    }

    fun summary(): String {
        if (!allowed) return "Blocked"
        if (always) return "Always allowed"
        val parts = ArrayList<String>()
        if (windows.isNotEmpty()) parts.add(Window.describeList(windows))
        if (dailyMinutes > 0) parts.add("$dailyMinutes min/day")
        return if (parts.isEmpty()) "Allowed" else parts.joinToString(" · ")
    }

    companion object {
        fun fromJson(o: JSONObject) = Rule(
            allowed = o.optBoolean("allowed", true),
            always = o.optBoolean("always", false),
            windows = Window.listFromJson(o.optJSONArray("windows")),
            dailyMinutes = o.optInt("dailyMinutes", 0),
            label = o.optString("label", ""),
        )
    }
}

/** A temporary exception the parent granted (or the PIN unlocked locally). */
data class Grant(val target: Target, val until: Long, val note: String = "") {
    val isActive: Boolean get() = until > System.currentTimeMillis()
    fun toJson(): JSONObject = JSONObject().put("target", target.key).put("until", until).put("note", note)

    companion object {
        fun fromJson(o: JSONObject): Grant? {
            val t = Target.fromKey(o.optString("target")) ?: return null
            return Grant(t, o.optLong("until"), o.optString("note", ""))
        }
    }
}

/** Everything the parent decided for one tablet. */
class DeviceRules(
    var name: String = "",
    /** "allowlist": only listed apps with allowed=true run. "blocklist": everything runs except listed apps with allowed=false. */
    var mode: String = MODE_ALLOWLIST,
    var sitesMode: String = MODE_ALLOWLIST,
    var screenWindows: MutableList<Window> = ArrayList(),
    var screenDailyMinutes: Int = 0,
    var apps: MutableMap<String, Rule> = LinkedHashMap(),
    var sites: MutableMap<String, Rule> = LinkedHashMap(),
    var grants: MutableList<Grant> = ArrayList(),
    var browsersAllowed: Boolean = true,
    var blockSettings: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("mode", mode)
        put("sitesMode", sitesMode)
        put("screenWindows", Window.listToJson(screenWindows))
        put("screenDailyMinutes", screenDailyMinutes)
        put("apps", JSONObject().also { o -> apps.forEach { (k, v) -> o.put(k, v.toJson()) } })
        put("sites", JSONObject().also { o -> sites.forEach { (k, v) -> o.put(k, v.toJson()) } })
        put("grants", JSONArray().also { a -> grants.filter { it.isActive }.forEach { a.put(it.toJson()) } })
        put("browsersAllowed", browsersAllowed)
        put("blockSettings", blockSettings)
    }

    fun activeGrant(target: Target): Grant? = grants.firstOrNull { it.target == target && it.isActive }

    fun copyFrom(other: DeviceRules) {
        mode = other.mode; sitesMode = other.sitesMode
        screenWindows = other.screenWindows.map { it.copy() }.toMutableList()
        screenDailyMinutes = other.screenDailyMinutes
        apps = LinkedHashMap(other.apps.mapValues { it.value.copy(windows = it.value.windows.toMutableList()) })
        sites = LinkedHashMap(other.sites.mapValues { it.value.copy(windows = it.value.windows.toMutableList()) })
        browsersAllowed = other.browsersAllowed; blockSettings = other.blockSettings
    }

    companion object {
        const val MODE_ALLOWLIST = "allowlist"
        const val MODE_BLOCKLIST = "blocklist"

        fun fromJson(o: JSONObject): DeviceRules {
            val r = DeviceRules()
            r.name = o.optString("name", "")
            r.mode = o.optString("mode", MODE_ALLOWLIST)
            r.sitesMode = o.optString("sitesMode", MODE_ALLOWLIST)
            r.screenWindows = Window.listFromJson(o.optJSONArray("screenWindows"))
            r.screenDailyMinutes = o.optInt("screenDailyMinutes", 0)
            o.optJSONObject("apps")?.let { a -> a.keys().forEach { k -> r.apps[k] = Rule.fromJson(a.getJSONObject(k)) } }
            o.optJSONObject("sites")?.let { a -> a.keys().forEach { k -> r.sites[k] = Rule.fromJson(a.getJSONObject(k)) } }
            o.optJSONArray("grants")?.let { a -> for (i in 0 until a.length()) Grant.fromJson(a.getJSONObject(i))?.let { r.grants.add(it) } }
            r.browsersAllowed = o.optBoolean("browsersAllowed", true)
            r.blockSettings = o.optBoolean("blockSettings", true)
            return r
        }
    }
}

/** The master document the parent app owns; every tablet receives the whole thing and uses its own entry. */
class FamilyConfig(
    var version: Long = 0,
    var updatedAt: Long = 0,
    var pin: String = "",
    var devices: MutableMap<String, DeviceRules> = LinkedHashMap(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("version", version)
        put("updatedAt", updatedAt)
        put("pin", pin)
        put("devices", JSONObject().also { o -> devices.forEach { (k, v) -> o.put(k, v.toJson()) } })
    }

    override fun toString(): String = toJson().toString()

    companion object {
        fun fromJson(o: JSONObject): FamilyConfig {
            val c = FamilyConfig(o.optLong("version"), o.optLong("updatedAt"), o.optString("pin", ""))
            o.optJSONObject("devices")?.let { d -> d.keys().forEach { k -> c.devices[k] = DeviceRules.fromJson(d.getJSONObject(k)) } }
            return c
        }

        fun parse(s: String): FamilyConfig? = runCatching { fromJson(JSONObject(s)) }.getOrNull()
    }
}

/** A child tablet's report to the parent. */
class DeviceStatus(
    var deviceId: String = "",
    var name: String = "",
    var time: Long = 0,
    var configVersion: Long = 0,
    var foreground: String = "",
    var usageToday: Map<String, Int> = emptyMap(),
    var apps: List<Pair<String, String>> = emptyList(), // pkg to label
    var accessibility: Boolean = false,
    var admin: Boolean = false,
    var model: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("deviceId", deviceId); put("name", name); put("time", time); put("configVersion", configVersion)
        put("foreground", foreground); put("accessibility", accessibility); put("admin", admin); put("model", model)
        put("usageToday", JSONObject().also { o -> usageToday.forEach { (k, v) -> o.put(k, v) } })
        put("apps", JSONArray().also { a -> apps.forEach { (p, l) -> a.put(JSONObject().put("pkg", p).put("label", l)) } })
    }

    override fun toString(): String = toJson().toString()

    companion object {
        fun fromJson(o: JSONObject): DeviceStatus {
            val s = DeviceStatus(
                o.optString("deviceId"), o.optString("name"), o.optLong("time"), o.optLong("configVersion"),
                o.optString("foreground"), accessibility = o.optBoolean("accessibility"), admin = o.optBoolean("admin"),
                model = o.optString("model"),
            )
            val u = LinkedHashMap<String, Int>()
            o.optJSONObject("usageToday")?.let { x -> x.keys().forEach { k -> u[k] = x.optInt(k) } }
            s.usageToday = u
            val apps = ArrayList<Pair<String, String>>()
            o.optJSONArray("apps")?.let { a -> for (i in 0 until a.length()) { val e = a.getJSONObject(i); apps.add(e.optString("pkg") to e.optString("label")) } }
            s.apps = apps
            return s
        }

        fun parse(s: String): DeviceStatus? = runCatching { fromJson(JSONObject(s)) }.getOrNull()
    }
}

/** "Ask parent" from a tablet. */
data class ChildRequest(val deviceId: String, val deviceName: String, val target: Target, val label: String, val time: Long) {
    val id: String get() = "$deviceId|${target.key}|$time"
    fun toJson(): JSONObject = JSONObject().put("deviceId", deviceId).put("deviceName", deviceName)
        .put("target", target.key).put("label", label).put("time", time)
    override fun toString(): String = toJson().toString()

    companion object {
        fun fromJson(o: JSONObject): ChildRequest? {
            val t = Target.fromKey(o.optString("target")) ?: return null
            return ChildRequest(o.optString("deviceId"), o.optString("deviceName"), t, o.optString("label", t.id), o.optLong("time"))
        }
        fun parse(s: String): ChildRequest? = runCatching { fromJson(JSONObject(s)) }.getOrNull()
    }
}

/** Domain helpers shared by the blocker and the rule editors. */
object Domains {
    fun normalize(input: String): String {
        var s = input.trim().lowercase()
        s = s.removePrefix("http://").removePrefix("https://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#')
        s = s.substringBefore(':')
        s = s.removePrefix("www.").trimEnd('.')
        return s
    }

    /** True when [host] is [domain] itself or a subdomain of it. */
    fun matches(host: String, domain: String): Boolean {
        val h = normalize(host); val d = normalize(domain)
        if (d.isEmpty()) return false
        return h == d || h.endsWith(".$d")
    }

    private val hostRegex = Regex("^(?=.{1,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
    private val ipRegex = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun looksLikeHost(s: String): Boolean {
        val n = normalize(s)
        return n.isNotEmpty() && !n.contains(' ') && (hostRegex.matches(n) || ipRegex.matches(n) || n == "localhost")
    }
}
