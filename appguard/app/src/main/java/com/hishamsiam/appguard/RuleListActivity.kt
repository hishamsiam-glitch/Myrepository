package com.hishamsiam.appguard

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/**
 * Parent: the app list (as reported by the tablet) or the website list for one
 * device. Tapping a row opens the rule editor; changes are written straight
 * into the stored config and sent when the parent leaves the device screen.
 */
class RuleListActivity : Activity() {

    companion object { const val EXTRA_KIND = "kind" }

    private lateinit var store: Store
    private lateinit var deviceId: String
    private lateinit var kind: Kind
    private lateinit var rules: DeviceRules
    private data class Row(val id: String, val label: String)
    private var all: List<Row> = emptyList()
    private var shown: List<Row> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_rule_list)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        store = Store.get(this)
        deviceId = intent.getStringExtra(DeviceRulesActivity.EXTRA_DEVICE_ID) ?: run { finish(); return }
        kind = Kind.valueOf(intent.getStringExtra(EXTRA_KIND) ?: "APP")
        rules = store.config.devices[deviceId] ?: run { finish(); return }
        title = getString(if (kind == Kind.APP) R.string.title_apps else R.string.title_sites)

        val list = findViewById<ListView>(R.id.list)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, pos, _ -> edit(shown[pos]) }
        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { filter(s?.toString() ?: "") }
        })
        val btnAdd = findViewById<Button>(R.id.btnAdd)
        btnAdd.visibility = if (kind == Kind.WEB) View.VISIBLE else View.GONE
        btnAdd.setOnClickListener { addSite() }
        findViewById<TextView>(R.id.hint).setText(if (kind == Kind.APP) R.string.apps_hint else R.string.sites_hint)
        reload()
    }

    private fun reload() {
        all = if (kind == Kind.APP) {
            val reported = store.statuses()[deviceId]?.apps ?: emptyList()
            val rows = LinkedHashMap<String, Row>()
            reported.forEach { (p, l) -> rows[p] = Row(p, l) }
            rules.apps.forEach { (p, r) -> if (!rows.containsKey(p)) rows[p] = Row(p, r.label.ifBlank { p }) }
            rows.values.sortedWith(compareBy({ rules.apps[it.id]?.allowed != true }, { it.label.lowercase() }))
        } else {
            rules.sites.map { (d, r) -> Row(d, r.label.ifBlank { d }) }.sortedBy { it.id }
        }
        filter(findViewById<EditText>(R.id.search).text.toString())
    }

    private fun filter(q: String) {
        val s = q.trim().lowercase()
        shown = if (s.isEmpty()) all else all.filter { it.label.lowercase().contains(s) || it.id.lowercase().contains(s) }
        adapter.notifyDataSetChanged()
    }

    private fun ruleOf(row: Row): Rule? = if (kind == Kind.APP) rules.apps[row.id] else rules.sites[row.id]

    private fun edit(row: Row) {
        val map = if (kind == Kind.APP) rules.apps else rules.sites
        val existing = map[row.id]
        val rule = existing?.copy(windows = existing.windows.toMutableList()) ?: Rule(allowed = true, label = row.label)
        if (existing == null && rules.mode == DeviceRules.MODE_BLOCKLIST && kind == Kind.APP) rule.allowed = false
        RuleDialogs.editRule(this, row.label, rule, kind == Kind.APP) {
            rule.label = row.label
            map[row.id] = rule
            persist()
            reload()
        }
    }

    private fun addSite() {
        val et = EditText(this); et.hint = "youtube.com"
        AlertDialog.Builder(this).setTitle(R.string.add_site).setView(et)
            .setPositiveButton(R.string.ok) { _, _ ->
                val d = Domains.normalize(et.text.toString())
                if (!Domains.looksLikeHost(d)) { Toast.makeText(this, R.string.bad_site, Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                rules.sites.getOrPut(d) { Rule(allowed = true, label = d) }
                persist(); reload()
                edit(Row(d, d))
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun persist() {
        val c = store.config; c.devices[deviceId] = rules; store.config = c
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_rule, parent, false)
            val row = shown[position]
            val rule = ruleOf(row)
            v.findViewById<TextView>(R.id.ruleLabel).text = row.label
            v.findViewById<TextView>(R.id.ruleId).text = row.id
            val state = v.findViewById<TextView>(R.id.ruleState)
            val text = when {
                rule == null && kind == Kind.APP -> getString(if (rules.mode == DeviceRules.MODE_ALLOWLIST) R.string.rule_not_allowed else R.string.rule_allowed_default)
                rule == null -> ""
                else -> rule.summary()
            }
            state.text = text
            val allowed = rule?.allowed ?: (rules.mode == DeviceRules.MODE_BLOCKLIST)
            state.setTextColor(parent.context.getColor(if (allowed) R.color.ok else R.color.danger))
            v.findViewById<View>(R.id.btnRemoveRule).apply {
                visibility = if (rule != null) View.VISIBLE else View.INVISIBLE
                setOnClickListener {
                    if (kind == Kind.APP) rules.apps.remove(row.id) else rules.sites.remove(row.id)
                    persist(); reload()
                }
            }
            return v
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { finish(); return true }
        return super.onOptionsItemSelected(item)
    }
}
