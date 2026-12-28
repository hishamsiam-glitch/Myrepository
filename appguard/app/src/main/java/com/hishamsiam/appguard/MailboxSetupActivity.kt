package com.hishamsiam.appguard

import android.app.Activity
import android.os.Bundle
import android.view.MenuItem
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Shared-mailbox credentials. The same account is entered on the parent phone
 * and on every tablet; it is only a relay, so a dedicated Gmail account with
 * an app password is the recommended setup.
 */
class MailboxSetupActivity : Activity() {

    private lateinit var store: Store
    private val io = Executors.newSingleThreadExecutor()

    private data class Preset(val name: String, val imap: String, val imapPort: Int, val smtp: String, val smtpPort: Int, val ssl: Boolean)
    private val presets = listOf(
        Preset("Custom", "", 993, "", 465, true),
        Preset("Gmail / Google Workspace", "imap.gmail.com", 993, "smtp.gmail.com", 465, true),
        Preset("Outlook / Hotmail / Office 365", "outlook.office365.com", 993, "smtp.office365.com", 587, false),
        Preset("Yahoo Mail", "imap.mail.yahoo.com", 993, "smtp.mail.yahoo.com", 465, true),
        Preset("iCloud Mail", "imap.mail.me.com", 993, "smtp.mail.me.com", 587, false),
        Preset("Zoho Mail", "imap.zoho.com", 993, "smtp.zoho.com", 465, true),
    )

    private fun et(id: Int) = findViewById<EditText>(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_mailbox)
        store = Store.get(this)
        actionBar?.setDisplayHomeAsUpEnabled(true)

        val childRow = findViewById<View>(R.id.childNameRow)
        if (store.role == Role.CHILD) {
            childRow.visibility = View.VISIBLE
            et(R.id.etChildName).setText(store.childName)
            findViewById<TextView>(R.id.tvDeviceId).text = getString(R.string.device_id_line, store.deviceId)
        } else childRow.visibility = View.GONE

        val cfg = store.mailConfig
        et(R.id.etMailUser).setText(cfg.user)
        et(R.id.etMailPass).setText(cfg.password)
        et(R.id.etImapHost).setText(cfg.imapHost)
        et(R.id.etImapPort).setText(cfg.imapPort.toString())
        et(R.id.etSmtpHost).setText(cfg.smtpHost)
        et(R.id.etSmtpPort).setText(cfg.smtpPort.toString())
        findViewById<Switch>(R.id.swSmtpSsl).isChecked = cfg.smtpSsl

        val spinner = findViewById<Spinner>(R.id.spPreset)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, presets.map { it.name })
        val initial = presets.indexOfFirst { it.imap.isNotEmpty() && it.imap == cfg.imapHost }
        spinner.setSelection(if (initial >= 0) initial else if (cfg.imapHost.isEmpty()) 1 else 0, false)
        if (cfg.imapHost.isEmpty()) applyPreset(presets[1])
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { applyPreset(presets[position]) }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        findViewById<Button>(R.id.btnTest).setOnClickListener { v ->
            save()
            val result = findViewById<TextView>(R.id.tvResult)
            result.text = "Connecting…"; v.isEnabled = false
            val c = store.mailConfig
            io.execute {
                val msg = runCatching { MailClient(c).test() }.getOrElse { "Failed: ${it.message ?: it.javaClass.simpleName}" }
                runOnUiThread { result.text = msg; v.isEnabled = true }
            }
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            save()
            Toast.makeText(this, R.string.s_saved, Toast.LENGTH_SHORT).show()
            Sync.syncNow(this)
            finish()
        }
    }

    private fun applyPreset(p: Preset) {
        if (p.imap.isEmpty()) return
        et(R.id.etImapHost).setText(p.imap); et(R.id.etImapPort).setText(p.imapPort.toString())
        et(R.id.etSmtpHost).setText(p.smtp); et(R.id.etSmtpPort).setText(p.smtpPort.toString())
        findViewById<Switch>(R.id.swSmtpSsl).isChecked = p.ssl
    }

    private fun save() {
        if (store.role == Role.CHILD) store.childName = et(R.id.etChildName).text.toString()
        store.mailConfig = MailConfig(
            user = et(R.id.etMailUser).text.toString(),
            password = et(R.id.etMailPass).text.toString(),
            imapHost = et(R.id.etImapHost).text.toString(),
            imapPort = et(R.id.etImapPort).text.toString().toIntOrNull() ?: 993,
            smtpHost = et(R.id.etSmtpHost).text.toString(),
            smtpPort = et(R.id.etSmtpPort).text.toString().toIntOrNull() ?: 465,
            smtpSsl = findViewById<Switch>(R.id.swSmtpSsl).isChecked,
        )
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) { save(); finish(); return true }
        return super.onOptionsItemSelected(item)
    }
}
