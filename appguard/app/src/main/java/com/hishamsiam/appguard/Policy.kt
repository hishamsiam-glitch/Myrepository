package com.hishamsiam.appguard

import android.content.Context
import java.util.Calendar

/** Why something is or is not allowed right now. */
data class Decision(val allowed: Boolean, val reason: String = "", val detail: String = "") {
    companion object {
        val ALLOW = Decision(true)
    }
}

/**
 * Pure decision logic: what a child tablet may show right now, from the rules
 * the parent sent, today's usage, and any temporary grants. Has no Android
 * dependencies so it can be unit-tested on the JVM; [Policy] feeds it.
 *
 * @param usedMinutes minutes of foreground use today for one package
 * @param usedTotalMinutes minutes of foreground use today excluding the given packages
 */
class Evaluator(
    private val rules: DeviceRules?,
    private val systemPackages: Set<String>,
    private val localGrants: List<Grant>,
    private val isBrowser: (String) -> Boolean,
    private val usedMinutes: (String) -> Int,
    private val usedTotalMinutes: (Set<String>) -> Int,
) {
    companion object {
        const val SETTINGS_PKG = "com.android.settings"
    }

    /** Packages that never count against limits: system + always-allowed apps. */
    fun exemptPackages(): Set<String> {
        val s = HashSet(systemPackages)
        rules?.apps?.forEach { (p, rule) -> if (rule.always) s.add(p) }
        return s
    }

    fun grantFor(target: Target): Grant? =
        localGrants.firstOrNull { it.target == target && it.isActive } ?: rules?.activeGrant(target)

    fun evaluateApp(pkg: String, cal: Calendar = Calendar.getInstance()): Decision {
        val r = rules ?: return Decision.ALLOW
        if (systemPackages.contains(pkg)) return Decision.ALLOW
        val rule = r.apps[pkg]
        if (rule != null && rule.always && rule.allowed) return Decision.ALLOW
        grantFor(Target.app(pkg))?.let { return Decision(true, "grant") }
        if (pkg == SETTINGS_PKG && r.blockSettings && (rule == null || !rule.allowed)) {
            return Decision(false, "Settings are locked", "Ask a parent to unlock Settings with the PIN.")
        }

        // Device-wide screen time.
        if (!Window.anyOpen(r.screenWindows, cal)) {
            return Decision(false, "Screen time is over", "Allowed: " + Window.describeList(r.screenWindows))
        }
        if (r.screenDailyMinutes > 0) {
            val used = usedTotalMinutes(exemptPackages())
            if (used >= r.screenDailyMinutes) {
                return Decision(false, "Daily screen time used up", "$used of ${r.screenDailyMinutes} minutes used today")
            }
        }

        // App rule.
        when (r.mode) {
            DeviceRules.MODE_ALLOWLIST -> {
                if (rule == null) {
                    if (isBrowser(pkg) && r.browsersAllowed) { /* filtered per site */ }
                    else return Decision(false, "Not on the allowed list", "Ask a parent to allow this app.")
                } else if (!rule.allowed) return Decision(false, "This app is blocked", "")
            }
            else -> { // blocklist
                if (rule != null && !rule.allowed) return Decision(false, "This app is blocked", "")
            }
        }
        if (rule != null) {
            if (!Window.anyOpen(rule.windows, cal)) {
                return Decision(false, "Not allowed at this time", "Allowed: " + Window.describeList(rule.windows))
            }
            if (rule.dailyMinutes > 0) {
                val used = usedMinutes(pkg)
                if (used >= rule.dailyMinutes) return Decision(false, "Daily limit for this app reached", "$used of ${rule.dailyMinutes} minutes used today")
            }
        }
        return Decision.ALLOW
    }

    fun evaluateHost(host: String, cal: Calendar = Calendar.getInstance()): Decision {
        val r = rules ?: return Decision.ALLOW
        val h = Domains.normalize(host)
        if (h.isEmpty()) return Decision.ALLOW
        // A grant for youtube.com covers m.youtube.com as well.
        if ((localGrants + r.grants).any { it.isActive && it.target.kind == Kind.WEB && Domains.matches(h, it.target.id) }) {
            return Decision(true, "grant")
        }
        val match = r.sites.entries.firstOrNull { Domains.matches(h, it.key) }
        return when (r.sitesMode) {
            DeviceRules.MODE_ALLOWLIST -> {
                if (match == null) Decision(false, "Website not on the allowed list", "Ask a parent to allow $h.")
                else siteRuleDecision(match.value, cal)
            }
            else -> {
                if (match == null) Decision.ALLOW
                else if (!match.value.allowed) Decision(false, "This website is blocked", "")
                else siteRuleDecision(match.value, cal)
            }
        }
    }

    private fun siteRuleDecision(rule: Rule, cal: Calendar): Decision {
        if (!rule.allowed) return Decision(false, "This website is blocked", "")
        if (!Window.anyOpen(rule.windows, cal)) return Decision(false, "Not allowed at this time", "Allowed: " + Window.describeList(rule.windows))
        return Decision.ALLOW
    }
}

/** Android-side wrapper: builds an [Evaluator] from the current store and usage. */
class Policy(private val ctx: Context) {
    private val store = Store.get(ctx)
    private val usage = Usage(ctx)

    companion object {
        const val SETTINGS_PKG = Evaluator.SETTINGS_PKG
    }

    /** Null while the parent has not sent rules for this tablet; nothing is blocked then. */
    fun rules(): DeviceRules? = if (store.protectionEnabled) store.myRules() else null

    private fun evaluator(r: DeviceRules? = rules()) = Evaluator(
        r, Apps.systemPackages(ctx), store.localGrants(), Apps::isBrowser, usage::minutes, usage::totalMinutes,
    )

    fun exemptPackages(r: DeviceRules?): Set<String> = evaluator(r).exemptPackages()
    fun grantFor(r: DeviceRules?, target: Target): Grant? = evaluator(r).grantFor(target)
    fun evaluateApp(pkg: String, cal: Calendar = Calendar.getInstance()): Decision = evaluator().evaluateApp(pkg, cal)
    fun evaluateHost(host: String, cal: Calendar = Calendar.getInstance()): Decision = evaluator().evaluateHost(host, cal)

    fun labelFor(target: Target): String = when (target.kind) {
        Kind.APP -> Apps.label(ctx, target.id)
        Kind.WEB -> target.id
    }
}
