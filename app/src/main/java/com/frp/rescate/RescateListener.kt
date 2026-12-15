package com.frp.rescate

import android.app.Notification
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Calendar

class RescateListener : NotificationListenerService() {

    private data class Snap(val sender: String, val body: String, val ts: Long) {
        val id get() = "$sender|$ts|$body"
    }

    /** Última foto de los mensajes que mostraba la notificación de cada chat. */
    private val snaps = HashMap<String, List<Snap>>()
    private val pendingRemovals = HashMap<String, Runnable>()
    private val main = Handler(Looper.getMainLooper())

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

    private fun chatOf(sbn: StatusBarNotification): String? {
        val n = sbn.notification
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        val raw = style?.conversationTitle?.toString()
            ?: n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return null
        val chat = cleanChat(raw)
        return if (isSystemTitle(chat)) null else chat
    }

    private fun handleMessages(sbn: StatusBarNotification) {
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val pkg = sbn.packageName
        val extras = n.extras
        val chat = chatOf(sbn) ?: return
        val key = "$pkg|$chat"

        // Si había una eliminación pendiente para este chat, era solo una actualización
        pendingRemovals.remove(key)?.let { main.removeCallbacks(it) }

        var changed = false
        var hasMedia = false
        var newest: Snap? = null
        var isGroup = false
        val current = ArrayList<Snap>()

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        if (style != null && style.messages.isNotEmpty()) {
            isGroup = style.isGroupConversation
            val me = style.user.name?.toString()
            for (m in style.messages) {
                val body = m.text?.toString()?.trim() ?: continue
                if (body.isEmpty() || isCallText(body)) continue
                val sender = m.person?.name?.toString()?.takeIf { it.isNotBlank() } ?: chat
                if (isDeletedText(body)) {
                    // WhatsApp cambió el mensaje por "Se eliminó este mensaje"
                    val original = Store.markDeleted(pkg, chat, sender, m.timestamp, null)
                    if (original != null) {
                        announce(chat, sender, original); changed = true
                    }
                    continue
                }
                current.add(Snap(sender, body, m.timestamp))
                if (Store.insertMsg(pkg, chat, sender, body, m.timestamp)) {
                    changed = true
                    if (kindOf(body) != K_TEXT) hasMedia = true
                    val self = me != null && m.person?.name?.toString() == me
                    if (!self) newest = Snap(sender, body, m.timestamp)
                }
            }
        } else {
            val body = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim() ?: return
            if (body.isEmpty() || isCallText(body)) return
            if (isDeletedText(body)) return
            if (Store.insertMsg(pkg, chat, chat, body, sbn.postTime)) {
                changed = true
                if (kindOf(body) != K_TEXT) hasMedia = true
                newest = Snap(chat, body, sbn.postTime)
            }
        }

        // Comparar con lo que mostraba antes: lo que desapareció sin razón fue borrado
        val prev = snaps[key]
        if (prev != null && current.isNotEmpty()) {
            val curIds = current.map { it.id }.toHashSet()
            val prevIds = prev.map { it.id }.toHashSet()
            val removed = prev.filter { it.id !in curIds }
            val added = current.filter { it.id !in prevIds }
            val oldest = current.minOf { it.ts }
            for (r in removed) {
                // Si llegaron mensajes nuevos, los que salen por arriba son solo por espacio
                if (added.isEmpty() || r.ts >= oldest) {
                    val original = Store.markDeleted(pkg, chat, r.sender, r.ts, r.body)
                    if (original != null) {
                        announce(chat, r.sender, original); changed = true
                    }
                }
            }
        }
        if (current.isNotEmpty()) snaps[key] = current

        if (hasMedia) Grabber.schedule(this) else Grabber.tick(this)
        if (changed) Store.bump()
        newest?.let { AutoReply.onIncoming(this, n, pkg, chat, it.sender, it.body, isGroup) }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        val pkg = sbn.packageName
        if (pkg != WA && pkg != WB) return
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val chat = chatOf(sbn) ?: return
        val key = "$pkg|$chat"
        val prev = snaps[key] ?: return

        // Esperamos un momento: a veces WhatsApp quita la notificación y la vuelve a poner
        // (si la vuelve a poner, la comparación de arriba detecta lo borrado).
        val removedAt = System.currentTimeMillis()
        val canGuess = reason == REASON_APP_CANCEL && hasUsageAccess(this)
        val task = Runnable {
            pendingRemovals.remove(key)
            snaps.remove(key)
            // WhatsApp quitó solo la notificación de UN mensaje y NO abriste WhatsApp: lo borraron
            if (canGuess && prev.size == 1 && !whatsappWasOpen(pkg, removedAt)) {
                var any = false
                for (s in prev) {
                    val original = Store.markDeleted(pkg, chat, s.sender, s.ts, s.body, state = 2)
                    if (original != null) {
                        announce(chat, s.sender, original, probable = true); any = true
                    }
                }
                if (any) Store.bump()
            }
        }
        pendingRemovals.remove(key)?.let { main.removeCallbacks(it) }
        pendingRemovals[key] = task
        main.postDelayed(task, 2_500)
    }

    /** ¿Abriste WhatsApp justo cuando desapareció la notificación? Entonces la leíste, no la borraron. */
    private fun whatsappWasOpen(pkg: String, at: Long): Boolean {
        return try {
            val usm = getSystemService(UsageStatsManager::class.java)
            val events = usm.queryEvents(at - 20_000, System.currentTimeMillis())
            val e = UsageEvents.Event()
            var open = false
            while (events.hasNextEvent()) {
                events.getNextEvent(e)
                if (e.packageName != pkg) continue
                when (e.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED -> open = true
                    UsageEvents.Event.ACTIVITY_PAUSED -> if (e.timeStamp < at - 3_000) open = false
                }
            }
            open
        } catch (e: Exception) {
            true // ante la duda, no marcar como borrado
        }
    }

    private fun announce(chat: String, sender: String, original: String, probable: Boolean = false) {
        val who = if (sender == chat) sender else "$sender en $chat"
        Store.notify(this, "borrados", if (probable) "$who borró un mensaje (probable)" else "$who borró un mensaje", original)
    }

    private fun cleanChat(s: String): String =
        s.replace(Regex("""\s*\(\d+\s+[^)]*\)\s*$"""), "").replace(Regex("""^\d+\s+mensajes? nuevos? de\s+"""), "").trim()

    private fun isSystemTitle(s: String): Boolean {
        val l = s.lowercase()
        return l == "whatsapp" || l == "whatsapp business" || l.isBlank() ||
            l.contains("copia de seguridad") || l.contains("backup") || l.contains("buscando mensajes")
    }

    private fun isCallText(s: String): Boolean {
        val l = s.lowercase()
        return Regex("""^(\d+\s+)?(video)?llamadas?( de voz| de video)? perdidas?$""").matches(l) ||
            l.contains("missed voice call") || l.contains("missed video call") || l.contains("missed call") ||
            l.startsWith("llamada entrante") || l.startsWith("videollamada entrante") || l.startsWith("llamada en curso")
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
