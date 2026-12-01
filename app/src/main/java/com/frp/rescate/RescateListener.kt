package com.frp.rescate

import android.app.Notification
import android.app.PendingIntent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Calendar

class RescateListener : NotificationListenerService() {

    private var lastCallKey = ""
    private var lastCallAt = 0L

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName
        if (pkg != WA && pkg != WB) return
        Store.init(this)
        try {
            val n = sbn.notification
            if (n.category == Notification.CATEGORY_CALL) {
                handleCall(sbn)
            } else {
                handleMessages(sbn)
            }
        } catch (e: Exception) {
            Log.e("FRPRescate", "Error procesando notificación", e)
        }
    }

    // ───────────────────────── Mensajes ─────────────────────────

    private fun handleMessages(sbn: StatusBarNotification) {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val pkg = sbn.packageName
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        var changed = false

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        if (style != null && style.messages.isNotEmpty()) {
            val rawChat = style.conversationTitle?.toString() ?: title ?: return
            val chat = cleanChat(rawChat)
            if (isSystemTitle(chat)) return
            for (m in style.messages) {
                val body = m.text?.toString() ?: continue
                val sender = m.person?.name?.toString()?.takeIf { it.isNotBlank() } ?: chat
                if (handleOne(pkg, chat, sender, body, m.timestamp)) changed = true
            }
        } else {
            val chat = cleanChat(title ?: return)
            if (isSystemTitle(chat)) return
            val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
            if (handleOne(pkg, chat, chat, body, sbn.postTime)) changed = true
        }
        if (changed) Store.bump()
    }

    private fun handleOne(pkg: String, chat: String, sender: String, body: String, ts: Long): Boolean {
        if (body.isBlank()) return false
        if (isDeletedText(body)) {
            val original = Store.markDeleted(pkg, chat, sender, ts) ?: return false
            val who = if (sender == chat) sender else "$sender en $chat"
            Store.notify(this, "borrados", "$who borró un mensaje", original)
            return true
        }
        return Store.insertMsg(pkg, chat, sender, body, ts)
    }

    private fun cleanChat(s: String): String =
        s.replace(Regex("""\s*\(\d+\s+[^)]*\)\s*$"""), "").replace(Regex("""^\d+\s+mensajes? nuevos? de\s+"""), "").trim()

    private fun isSystemTitle(s: String): Boolean {
        val l = s.lowercase()
        return l == "whatsapp" || l == "whatsapp business" || l.isBlank() ||
            l.contains("copia de seguridad") || l.contains("backup") || l.contains("buscando mensajes")
    }

    private fun isDeletedText(s: String): Boolean {
        val l = s.lowercase().trim()
        return l.contains("se eliminó este mensaje") || l.contains("se elimino este mensaje") ||
            l.contains("este mensaje fue eliminado") || l.contains("mensaje eliminado") ||
            l.contains("this message was deleted") || l.contains("esta mensagem foi apagada") ||
            l.contains("mensagem apagada")
    }

    // ───────────────────────── Llamadas ─────────────────────────

    private val declineRx = Regex("rechaz|declin|reject|recusar|ignorar", RegexOption.IGNORE_CASE)
    private val answerRx = Regex("respond|contest|answer|atender|aceptar|accept|atend", RegexOption.IGNORE_CASE)

    private fun handleCall(sbn: StatusBarNotification) {
        if (!Prefs.blockOn) return
        val pkg = sbn.packageName
        if (pkg != Prefs.blockPkg) return

        val n = sbn.notification
        val actions = n.actions ?: return
        // Solo llamadas ENTRANTES: deben tener botón de contestar y de rechazar.
        // (Así nunca cuelga una llamada que tú estés haciendo.)
        val hasAnswer = actions.any { answerRx.containsMatchIn(it.title?.toString() ?: "") }
        val decline = actions.firstOrNull { declineRx.containsMatchIn(it.title?.toString() ?: "") }
        if (!hasAnswer || decline == null) return

        val caller = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "Desconocido"

        if (Prefs.allowFav) {
            val favs = Prefs.favs.lines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val c = caller.lowercase()
            if (favs.any { c.contains(it) }) return
        }
        if (Prefs.onlyHours) {
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            val s = Prefs.startH
            val e = Prefs.endH
            val inside = if (s <= e) h in s until e else (h >= s || h < e)
            if (!inside) return
        }

        try {
            decline.actionIntent?.send()
        } catch (e: PendingIntent.CanceledException) {
            Log.e("FRPRescate", "No se pudo rechazar", e)
            return
        }

        val now = System.currentTimeMillis()
        if (sbn.key == lastCallKey && now - lastCallAt < 15_000) return
        lastCallKey = sbn.key
        lastCallAt = now
        Store.insertCall(pkg, caller)
        Store.bump()
        if (Prefs.notifyCall) {
            Store.notify(this, "llamadas", "Llamada rechazada", "$caller · ${appName(pkg)}")
        }
    }
}
