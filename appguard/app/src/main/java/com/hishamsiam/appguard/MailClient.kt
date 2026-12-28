package com.hishamsiam.appguard

import java.util.Date
import java.util.Properties
import javax.mail.Authenticator
import javax.mail.Flags
import javax.mail.Folder
import javax.mail.Message
import javax.mail.Multipart
import javax.mail.Part
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.search.AndTerm
import javax.mail.search.ComparisonTerm
import javax.mail.search.ReceivedDateTerm
import javax.mail.search.SubjectTerm

/** One AppGuard message found in the shared mailbox. */
data class MailItem(val messageId: String, val subject: String, val body: String, val date: Long, val type: String)

/**
 * JavaMail wrapper for the shared family mailbox. The parent and all tablets
 * use the same account; it is just a relay, so every message is sent to the
 * account itself and tagged with an X-AppGuard-Type header.
 */
class MailClient(private val cfg: MailConfig) {

    companion object {
        const val SUBJECT_PREFIX = "[AppGuard] "
        const val HEADER_TYPE = "X-AppGuard-Type"
        const val TYPE_CONFIG = "CONFIG"
        const val TYPE_STATUS = "STATUS"
        const val TYPE_REQUEST = "REQUEST"
        private const val TIMEOUT = "25000"
    }

    private fun session(): Session {
        val p = Properties()
        p["mail.store.protocol"] = "imaps"
        p["mail.imaps.host"] = cfg.imapHost
        p["mail.imaps.port"] = cfg.imapPort.toString()
        p["mail.imaps.ssl.enable"] = "true"
        p["mail.imaps.connectiontimeout"] = TIMEOUT
        p["mail.imaps.timeout"] = TIMEOUT
        p["mail.imaps.partialfetch"] = "false"
        p["mail.smtp.host"] = cfg.smtpHost
        p["mail.smtp.port"] = cfg.smtpPort.toString()
        p["mail.smtp.auth"] = "true"
        p["mail.smtp.connectiontimeout"] = TIMEOUT
        p["mail.smtp.timeout"] = TIMEOUT
        p["mail.smtp.writetimeout"] = TIMEOUT
        if (cfg.smtpSsl) {
            p["mail.smtp.ssl.enable"] = "true"
        } else {
            p["mail.smtp.starttls.enable"] = "true"
            p["mail.smtp.starttls.required"] = "true"
        }
        return Session.getInstance(p, object : Authenticator() {
            override fun getPasswordAuthentication() = PasswordAuthentication(cfg.user, cfg.password)
        })
    }

    /** Sends [body] to the mailbox itself with subject "[AppGuard] <type> <subjectTail>". */
    fun send(type: String, subjectTail: String, body: String) {
        val msg = MimeMessage(session())
        msg.setFrom(InternetAddress(cfg.user))
        msg.setRecipients(Message.RecipientType.TO, InternetAddress.parse(cfg.user))
        msg.subject = "$SUBJECT_PREFIX$type $subjectTail"
        msg.setText(body, "utf-8")
        msg.setHeader(HEADER_TYPE, type)
        msg.sentDate = Date()
        Transport.send(msg)
    }

    /**
     * Lists AppGuard messages received in the last [days] days. With [deleteTypes]
     * the listed messages of those types are deleted (archived, on Gmail) after
     * being read, which keeps the relay mailbox small.
     */
    fun fetch(days: Int, deleteTypes: Set<String> = emptySet(), keepNewestConfigs: Int = Int.MAX_VALUE): List<MailItem> {
        val out = ArrayList<MailItem>()
        val store = session().getStore("imaps")
        store.connect(cfg.imapHost, cfg.imapPort, cfg.user, cfg.password)
        try {
            val inbox = store.getFolder("INBOX")
            inbox.open(if (deleteTypes.isEmpty() && keepNewestConfigs == Int.MAX_VALUE) Folder.READ_ONLY else Folder.READ_WRITE)
            try {
                val since = Date(System.currentTimeMillis() - days * 24L * 60 * 60 * 1000)
                val term = AndTerm(SubjectTerm(SUBJECT_PREFIX.trim()), ReceivedDateTerm(ComparisonTerm.GE, since))
                val found = try { inbox.search(term) } catch (_: Exception) {
                    val n = inbox.messageCount
                    inbox.getMessages(maxOf(1, n - 199), n)
                }
                val items = ArrayList<Pair<Message, MailItem>>()
                for (m in found) {
                    val subject = m.subject ?: continue
                    if (!subject.startsWith(SUBJECT_PREFIX)) continue
                    val type = m.getHeader(HEADER_TYPE)?.firstOrNull()?.trim()
                        ?: subject.removePrefix(SUBJECT_PREFIX).substringBefore(' ')
                    val date = (m.receivedDate ?: m.sentDate)?.time ?: continue
                    val id = m.getHeader("Message-ID")?.firstOrNull()?.trim() ?: "$subject:$date"
                    items.add(m to MailItem(id, subject, extractText(m), date, type))
                }
                items.sortBy { it.second.date }
                val configs = items.filter { it.second.type == TYPE_CONFIG }
                val staleConfigs = if (configs.size > keepNewestConfigs) configs.dropLast(keepNewestConfigs).toSet() else emptySet()
                for ((m, item) in items) {
                    out.add(item)
                    if (deleteTypes.contains(item.type) || staleConfigs.contains(m to item)) {
                        runCatching { m.setFlag(Flags.Flag.DELETED, true) }
                    }
                }
            } finally { inbox.close(true) }
        } finally { store.close() }
        return out
    }

    /** Connects to both servers; returns a human-readable summary or throws. */
    fun test(): String {
        val s = session()
        val store = s.getStore("imaps")
        store.connect(cfg.imapHost, cfg.imapPort, cfg.user, cfg.password)
        val count = try {
            val inbox = store.getFolder("INBOX"); inbox.open(Folder.READ_ONLY)
            val c = inbox.messageCount; inbox.close(false); c
        } finally { store.close() }
        val t = s.getTransport("smtp")
        t.connect(cfg.smtpHost, cfg.smtpPort, cfg.user, cfg.password)
        t.close()
        return "Mailbox OK ($count messages in INBOX, SMTP login OK)"
    }

    private fun extractText(part: Part): String = try {
        when {
            part.isMimeType("text/plain") -> (part.content as? String) ?: ""
            part.isMimeType("multipart/*") -> {
                val mp = part.content as Multipart
                var s = ""
                for (i in 0 until mp.count) { s = extractText(mp.getBodyPart(i)); if (s.isNotBlank()) break }
                s
            }
            else -> ""
        }
    } catch (_: Exception) { "" }
}
