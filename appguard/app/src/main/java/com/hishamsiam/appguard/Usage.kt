package com.hishamsiam.appguard

import android.content.Context
import org.json.JSONObject

/** Per-day, per-package foreground seconds, counted by the accessibility service's tick. */
class Usage(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("appguard_usage", Context.MODE_PRIVATE)

    @Synchronized
    fun add(pkg: String, seconds: Int) {
        val day = Store.today()
        val o = load(day)
        o.put(pkg, o.optInt(pkg) + seconds)
        sp.edit().clear().putString("day", day).putString("data", o.toString()).apply()
    }

    /** Minutes used today by [pkg]. */
    fun minutes(pkg: String): Int = load(Store.today()).optInt(pkg) / 60

    /** Minutes used today over all packages except [exclude]. */
    fun totalMinutes(exclude: Set<String>): Int {
        val o = load(Store.today())
        var s = 0
        o.keys().forEach { k -> if (!exclude.contains(k)) s += o.optInt(k) }
        return s / 60
    }

    fun todayMap(): Map<String, Int> {
        val o = load(Store.today())
        val out = LinkedHashMap<String, Int>()
        o.keys().forEach { k -> val m = o.optInt(k) / 60; if (m > 0) out[k] = m }
        return out
    }

    private fun load(day: String): JSONObject {
        if (sp.getString("day", "") != day) return JSONObject()
        return runCatching { JSONObject(sp.getString("data", "{}") ?: "{}") }.getOrDefault(JSONObject())
    }
}
