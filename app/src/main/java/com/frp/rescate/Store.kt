package com.frp.rescate

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

const val WA = "com.whatsapp"
const val WB = "com.whatsapp.w4b"

const val K_TEXT = 0
const val K_IMG = 1
const val K_VID = 2
const val K_AUD = 3

/** del: 0 = normal, 1 = borrado, 2 = probablemente borrado */
data class ChatSum(val pkg: String, val chat: String, val last: String, val ts: Long, val dels: Int)
data class Msg(
    val id: Long, val pkg: String, val chat: String, val sender: String,
    val body: String, val ts: Long, val del: Int, val deletedAt: Long, val kind: Int
)
data class CallItem(val pkg: String, val caller: String, val ts: Long)
data class StItem(
    val id: Long, val pkg: String, val name: String, val path: String, val video: Boolean,
    val modified: Long, val seen: Long, val goneAt: Long
)
data class ReplyItem(val who: String, val q: String, val a: String, val src: String, val ts: Long)
data class Media(val id: Long, val msgId: Long, val kind: Int, val path: String)

fun kindOf(body: String): Int {
    val l = body.lowercase().trim()
    return when {
        body.startsWith("🎤") || body.startsWith("🎵") || l.contains("mensaje de voz") ||
            l.contains("nota de voz") || l.startsWith("audio") || l.contains("voice message") -> K_AUD
        body.startsWith("🎥") || body.startsWith("📹") || l.startsWith("video") || l.startsWith("gif") -> K_VID
        body.startsWith("📷") || l.startsWith("foto") || l.startsWith("imagen") || l.startsWith("photo") -> K_IMG
        else -> K_TEXT
    }
}

private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "rescate.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE msg(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, chat TEXT NOT NULL, " +
                "sender TEXT NOT NULL, body TEXT NOT NULL, ts INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, " +
                "deleted_at INTEGER NOT NULL DEFAULT 0, kind INTEGER NOT NULL DEFAULT 0, UNIQUE(pkg, chat, sender, ts, body))"
        )
        db.execSQL("CREATE INDEX idx_msg_chat ON msg(pkg, chat, ts)")
        db.execSQL(
            "CREATE TABLE calls(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, caller TEXT NOT NULL, ts INTEGER NOT NULL)"
        )
        createMedia(db)
        createV3(db)
    }

    private fun createV3(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS st(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, name TEXT NOT NULL, " +
                "path TEXT NOT NULL, video INTEGER NOT NULL, modified INTEGER NOT NULL, seen INTEGER NOT NULL, " +
                "gone_at INTEGER NOT NULL DEFAULT 0, UNIQUE(pkg, name))"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS replies(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, who TEXT NOT NULL, " +
                "q TEXT NOT NULL, a TEXT NOT NULL, src TEXT NOT NULL, ts INTEGER NOT NULL)"
        )
    }

    private fun createMedia(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS media(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, name TEXT NOT NULL, " +
                "kind INTEGER NOT NULL, path TEXT NOT NULL, ts INTEGER NOT NULL, msg_id INTEGER NOT NULL DEFAULT 0, UNIQUE(pkg, name))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE msg ADD COLUMN kind INTEGER NOT NULL DEFAULT 0")
            createMedia(db)
        }
        if (oldVersion < 3) createV3(db)
    }
}

object Store {
    private var db: Db? = null
    lateinit var filesDir: File
    val version = MutableStateFlow(0)

    fun init(ctx: Context) {
        if (db != null) return
        val app = ctx.applicationContext
        db = Db(app)
        filesDir = app.filesDir
        Prefs.init(app)
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("borrados", "Mensajes borrados", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel("tienda", "Respuestas automáticas", NotificationManager.IMPORTANCE_DEFAULT)
        )
        nm.createNotificationChannel(
            NotificationChannel("llamadas", "Llamadas rechazadas", NotificationManager.IMPORTANCE_LOW)
        )
    }

    fun bump() {
        version.value = version.value + 1
    }

    private val w get() = db!!.writableDatabase
    private val r get() = db!!.readableDatabase

    // ───────── Mensajes ─────────

    fun insertMsg(pkg: String, chat: String, sender: String, body: String, ts: Long): Boolean {
        val cv = ContentValues().apply {
            put("pkg", pkg); put("chat", chat); put("sender", sender); put("body", body); put("ts", ts)
            put("kind", kindOf(body))
        }
        return w.insertWithOnConflict("msg", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    /**
     * Marca como borrado el mensaje exacto (misma persona y misma hora; y mismo texto si se da).
     * Devuelve el texto original, o null si no lo teníamos o ya estaba marcado.
     */
    fun markDeleted(pkg: String, chat: String, sender: String, ts: Long, body: String?, state: Int = 1): String? {
        val sql = "SELECT id, body FROM msg WHERE pkg=? AND chat=? AND sender=? AND ts=? AND deleted=0" +
            (if (body != null) " AND body=?" else "") + " ORDER BY id DESC LIMIT 1"
        val args = if (body != null) arrayOf(pkg, chat, sender, ts.toString(), body)
        else arrayOf(pkg, chat, sender, ts.toString())
        r.rawQuery(sql, args).use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0)
                val text = c.getString(1)
                w.execSQL(
                    "UPDATE msg SET deleted=?, deleted_at=? WHERE id=?",
                    arrayOf<Any>(state, System.currentTimeMillis(), id)
                )
                return text
            }
        }
        return null
    }

    fun chats(query: String): List<ChatSum> {
        val out = ArrayList<ChatSum>()
        val q = "%${query.trim()}%"
        val sql = if (query.isBlank())
            "SELECT pkg, chat, body, MAX(ts) AS t, SUM(deleted>0) FROM msg GROUP BY pkg, chat ORDER BY t DESC"
        else
            "SELECT pkg, chat, body, MAX(ts) AS t, SUM(deleted>0) FROM msg WHERE chat LIKE ? OR body LIKE ? GROUP BY pkg, chat ORDER BY t DESC"
        val args = if (query.isBlank()) null else arrayOf(q, q)
        r.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(ChatSum(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4)))
            }
        }
        return out
    }

    private const val COLS = "id, pkg, chat, sender, body, ts, deleted, deleted_at, kind"

    private fun readMsgs(sql: String, args: Array<String>?): List<Msg> {
        val out = ArrayList<Msg>()
        r.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Msg(
                        c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                        c.getLong(5), c.getInt(6), c.getLong(7), c.getInt(8)
                    )
                )
            }
        }
        return out
    }

    fun messages(pkg: String, chat: String): List<Msg> =
        readMsgs("SELECT $COLS FROM msg WHERE pkg=? AND chat=? ORDER BY ts ASC, id ASC", arrayOf(pkg, chat))

    fun deletedList(): List<Msg> =
        readMsgs("SELECT $COLS FROM msg WHERE deleted>0 ORDER BY deleted_at DESC LIMIT 300", null)

    fun deletedToday(): Int {
        r.rawQuery("SELECT COUNT(*) FROM msg WHERE deleted>0 AND deleted_at>=?", arrayOf(startOfDay().toString())).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    // ───────── Multimedia rescatada ─────────

    fun mediaKnown(pkg: String, name: String): Boolean {
        r.rawQuery("SELECT 1 FROM media WHERE pkg=? AND name=? LIMIT 1", arrayOf(pkg, name)).use { c ->
            return c.moveToFirst()
        }
    }

    private fun findMsgFor(pkg: String, kind: Int, ts: Long): Long {
        r.rawQuery(
            "SELECT id FROM msg WHERE pkg=? AND kind=? AND ts BETWEEN ? AND ? " +
                "AND id NOT IN (SELECT msg_id FROM media) ORDER BY ABS(ts-?) LIMIT 1",
            arrayOf(pkg, kind.toString(), (ts - 180_000).toString(), (ts + 60_000).toString(), ts.toString())
        ).use { c -> return if (c.moveToFirst()) c.getLong(0) else 0L }
    }

    /** Guarda el archivo copiado y lo une al mensaje de ese tipo más cercano en el tiempo. */
    fun addMedia(pkg: String, name: String, kind: Int, path: String, ts: Long) {
        val cv = ContentValues().apply {
            put("pkg", pkg); put("name", name); put("kind", kind); put("path", path); put("ts", ts)
            put("msg_id", findMsgFor(pkg, kind, ts))
        }
        w.insertWithOnConflict("media", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Une archivos ya copiados que aún no tienen mensaje (por si el archivo llegó antes que el aviso). */
    fun relinkOrphans() {
        data class O(val id: Long, val pkg: String, val kind: Int, val ts: Long)
        val list = ArrayList<O>()
        r.rawQuery(
            "SELECT id, pkg, kind, ts FROM media WHERE msg_id=0 AND ts>?",
            arrayOf((System.currentTimeMillis() - 600_000).toString())
        ).use { c -> while (c.moveToNext()) list.add(O(c.getLong(0), c.getString(1), c.getInt(2), c.getLong(3))) }
        for (o in list) {
            val id = findMsgFor(o.pkg, o.kind, o.ts)
            if (id != 0L) w.execSQL("UPDATE media SET msg_id=? WHERE id=?", arrayOf<Any>(id, o.id))
        }
    }

    private fun readMedia(sql: String, args: Array<String>?): Map<Long, Media> {
        val out = HashMap<Long, Media>()
        r.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) out[c.getLong(1)] = Media(c.getLong(0), c.getLong(1), c.getInt(2), c.getString(3))
        }
        return out
    }

    fun mediaForChat(pkg: String, chat: String): Map<Long, Media> = readMedia(
        "SELECT m.id, m.msg_id, m.kind, m.path FROM media m JOIN msg g ON g.id=m.msg_id WHERE g.pkg=? AND g.chat=?",
        arrayOf(pkg, chat)
    )

    fun mediaForDeleted(): Map<Long, Media> = readMedia(
        "SELECT m.id, m.msg_id, m.kind, m.path FROM media m JOIN msg g ON g.id=m.msg_id WHERE g.deleted>0", null
    )

    /** Borra copias de más de 3 días cuyo mensaje NO fue borrado (para no llenar el celular). */
    fun cleanupMedia() {
        val old = System.currentTimeMillis() - 3L * 24 * 3600 * 1000
        val gone = ArrayList<Pair<Long, String>>()
        r.rawQuery(
            "SELECT m.id, m.path FROM media m LEFT JOIN msg g ON g.id=m.msg_id WHERE m.ts<? AND (g.deleted IS NULL OR g.deleted=0)",
            arrayOf(old.toString())
        ).use { c -> while (c.moveToNext()) gone.add(c.getLong(0) to c.getString(1)) }
        for ((id, path) in gone) {
            File(path).delete()
            w.execSQL("DELETE FROM media WHERE id=?", arrayOf<Any>(id))
        }
    }

    // ───────── Estados (copias privadas para detectar borrados) ─────────

    fun stKnown(pkg: String, name: String): Boolean {
        r.rawQuery("SELECT 1 FROM st WHERE pkg=? AND name=? LIMIT 1", arrayOf(pkg, name)).use { return it.moveToFirst() }
    }

    fun stAdd(pkg: String, name: String, path: String, video: Boolean, modified: Long) {
        val cv = ContentValues().apply {
            put("pkg", pkg); put("name", name); put("path", path); put("video", if (video) 1 else 0)
            put("modified", modified); put("seen", System.currentTimeMillis())
        }
        w.insertWithOnConflict("st", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** Revisa cuáles desaparecieron. Devuelve cuántos se borraron antes de 24 h. */
    fun stSync(pkg: String, present: Set<String>): Int {
        val now = System.currentTimeMillis()
        var deleted = 0
        val rows = ArrayList<Triple<Long, String, Pair<Long, String>>>()
        r.rawQuery("SELECT id, name, modified, path FROM st WHERE pkg=? AND gone_at=0", arrayOf(pkg)).use { c ->
            while (c.moveToNext()) rows.add(Triple(c.getLong(0), c.getString(1), c.getLong(2) to c.getString(3)))
        }
        for ((id, name, mp) in rows) {
            if (name in present) continue
            val (modified, path) = mp
            if (now - modified < 23L * 3600_000) {
                w.execSQL("UPDATE st SET gone_at=? WHERE id=?", arrayOf<Any>(now, id)); deleted++
            } else {
                File(path).delete()
                w.execSQL("DELETE FROM st WHERE id=?", arrayOf<Any>(id))
            }
        }
        // Borrados guardados más de 7 días: se limpian
        val old = ArrayList<Pair<Long, String>>()
        r.rawQuery("SELECT id, path FROM st WHERE gone_at>0 AND gone_at<?", arrayOf((now - 7L * 86_400_000).toString())).use { c ->
            while (c.moveToNext()) old.add(c.getLong(0) to c.getString(1))
        }
        for ((id, path) in old) {
            File(path).delete(); w.execSQL("DELETE FROM st WHERE id=?", arrayOf<Any>(id))
        }
        return deleted
    }

    fun stDeleted(): List<StItem> {
        val out = ArrayList<StItem>()
        r.rawQuery("SELECT id, pkg, name, path, video, modified, seen, gone_at FROM st WHERE gone_at>0 ORDER BY gone_at DESC", null).use { c ->
            while (c.moveToNext()) out.add(
                StItem(c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1, c.getLong(5), c.getLong(6), c.getLong(7))
            )
        }
        return out.filter { File(it.path).exists() }
    }

    fun stRemove(id: Long) {
        r.rawQuery("SELECT path FROM st WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) File(it.getString(0)).delete() }
        w.execSQL("DELETE FROM st WHERE id=?", arrayOf<Any>(id))
    }

    // ───────── Respuestas automáticas ─────────

    fun logReply(pkg: String, who: String, q: String, a: String, src: String) {
        val cv = ContentValues().apply {
            put("pkg", pkg); put("who", who); put("q", q); put("a", a); put("src", src); put("ts", System.currentTimeMillis())
        }
        w.insert("replies", null, cv)
    }

    fun repliesToday(): List<ReplyItem> {
        val out = ArrayList<ReplyItem>()
        r.rawQuery("SELECT who, q, a, src, ts FROM replies WHERE ts>=? ORDER BY ts DESC LIMIT 200", arrayOf(startOfDay().toString())).use { c ->
            while (c.moveToNext()) out.add(ReplyItem(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4)))
        }
        return out
    }

    /** Mensajes recientes del chat, para darle contexto a la IA. */
    fun recentText(pkg: String, chat: String, n: Int): List<Msg> =
        readMsgs("SELECT $COLS FROM msg WHERE pkg=? AND chat=? ORDER BY ts DESC LIMIT $n", arrayOf(pkg, chat)).reversed()

    // ───────── Llamadas ─────────

    fun insertCall(pkg: String, caller: String) {
        val cv = ContentValues().apply {
            put("pkg", pkg); put("caller", caller); put("ts", System.currentTimeMillis())
        }
        w.insert("calls", null, cv)
    }

    fun callsToday(): List<CallItem> {
        val out = ArrayList<CallItem>()
        r.rawQuery(
            "SELECT pkg, caller, ts FROM calls WHERE ts>=? ORDER BY ts DESC LIMIT 100",
            arrayOf(startOfDay().toString())
        ).use { c ->
            while (c.moveToNext()) out.add(CallItem(c.getString(0), c.getString(1), c.getLong(2)))
        }
        return out
    }

    fun startOfDay(): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private var notifId = 1000

    fun notify(ctx: Context, channel: String, title: String, text: String) {
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return
        val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return
        val pi = android.app.PendingIntent.getActivity(
            ctx, 0, intent, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(0xFFFF3D5A.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            nm.notify(notifId++, n)
        } catch (_: SecurityException) {
        }
    }
}

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("frp_rescate", Context.MODE_PRIVATE)
    }

    var blockOn: Boolean
        get() = sp.getBoolean("block_on", false)
        set(v) = sp.edit().putBoolean("block_on", v).apply()
    var blockPkg: String
        get() = sp.getString("block_pkg", WB) ?: WB
        set(v) = sp.edit().putString("block_pkg", v).apply()
    var allowFav: Boolean
        get() = sp.getBoolean("allow_fav", false)
        set(v) = sp.edit().putBoolean("allow_fav", v).apply()
    var favs: String
        get() = sp.getString("favs", "") ?: ""
        set(v) = sp.edit().putString("favs", v).apply()
    var notifyCall: Boolean
        get() = sp.getBoolean("notify_call", true)
        set(v) = sp.edit().putBoolean("notify_call", v).apply()
    var onlyHours: Boolean
        get() = sp.getBoolean("only_hours", false)
        set(v) = sp.edit().putBoolean("only_hours", v).apply()
    var startH: Int
        get() = sp.getInt("start_h", 8)
        set(v) = sp.edit().putInt("start_h", v).apply()
    var endH: Int
        get() = sp.getInt("end_h", 19)
        set(v) = sp.edit().putInt("end_h", v).apply()

    // Respuestas automáticas
    var autoOn: Boolean
        get() = sp.getBoolean("auto_on", false)
        set(v) = sp.edit().putBoolean("auto_on", v).apply()
    var autoPkg: String
        get() = sp.getString("auto_pkg", WB) ?: WB
        set(v) = sp.edit().putString("auto_pkg", v).apply()
    var rulesJson: String
        get() = sp.getString("rules", DEFAULT_RULES) ?: DEFAULT_RULES
        set(v) = sp.edit().putString("rules", v).apply()
    var aiOn: Boolean
        get() = sp.getBoolean("ai_on", false)
        set(v) = sp.edit().putBoolean("ai_on", v).apply()
    var apiKey: String
        get() = sp.getString("api_key", "") ?: ""
        set(v) = sp.edit().putString("api_key", v.trim()).apply()
    var aiPrompt: String
        get() = sp.getString("ai_prompt", DEFAULT_PROMPT) ?: DEFAULT_PROMPT
        set(v) = sp.edit().putString("ai_prompt", v).apply()
    var model1: String
        get() = sp.getString("model1", "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"
        set(v) = sp.edit().putString("model1", v.trim()).apply()
    var model2: String
        get() = sp.getString("model2", "gemini-2.5-flash-lite") ?: "gemini-2.5-flash-lite"
        set(v) = sp.edit().putString("model2", v.trim()).apply()
    var aiLimit: Int
        get() = sp.getInt("ai_limit", 200)
        set(v) = sp.edit().putInt("ai_limit", v).apply()
    var fallbackMsg: String
        get() = sp.getString("fallback", "¡Hola! Ya te atiendo en un momento 🙌") ?: ""
        set(v) = sp.edit().putString("fallback", v).apply()
    var autoHours: Boolean
        get() = sp.getBoolean("auto_hours", false)
        set(v) = sp.edit().putBoolean("auto_hours", v).apply()
    var autoSkipOn: Boolean
        get() = sp.getBoolean("auto_skip_on", true)
        set(v) = sp.edit().putBoolean("auto_skip_on", v).apply()
    var autoSkip: String
        get() = sp.getString("auto_skip", "") ?: ""
        set(v) = sp.edit().putString("auto_skip", v).apply()
    var autoCooldown: Boolean
        get() = sp.getBoolean("auto_cool", true)
        set(v) = sp.edit().putBoolean("auto_cool", v).apply()
    var autoNotify: Boolean
        get() = sp.getBoolean("auto_notify", true)
        set(v) = sp.edit().putBoolean("auto_notify", v).apply()

    fun lastReply(key: String): Long = sp.getLong("lr_$key", 0)
    fun setLastReply(key: String, t: Long) = sp.edit().putLong("lr_$key", t).apply()

    /** Cuenta los usos de IA del día. Devuelve false si ya se pasó del límite. */
    fun takeAiQuota(): Boolean {
        val day = Store.startOfDay()
        val n = if (sp.getLong("ai_day", 0) == day) sp.getInt("ai_n", 0) else 0
        if (n >= aiLimit) return false
        sp.edit().putLong("ai_day", day).putInt("ai_n", n + 1).apply()
        return true
    }

    fun aiUsedToday(): Int = if (sp.getLong("ai_day", 0) == Store.startOfDay()) sp.getInt("ai_n", 0) else 0

    // Stickers
    var packsJson: String
        get() = sp.getString("packs", "[]") ?: "[]"
        set(v) = sp.edit().putString("packs", v).apply()

    /** Carpeta "Media" de WhatsApp (sirve para estados y para rescatar audios/fotos). */
    fun media(pkg: String): String? = sp.getString("media_$pkg", null)
    fun setMedia(pkg: String, uri: String) = sp.edit().putString("media_$pkg", uri).apply()
}

const val DEFAULT_RULES = """[
{"keys":"precio, precios, cuánto, cuanto, vale, valor","reply":"¡Hola! Te comparto los precios: [LINK DE TU CATÁLOGO]. ¿Cuál te interesa?"},
{"keys":"horario, abierto, abren, cierran, hora","reply":"Atendemos de lunes a sábado, de 8:00 a. m. a 7:00 p. m."},
{"keys":"envío, envio, domicilio, llega, envían","reply":"Sí hacemos envíos. Pásame tu ciudad y te digo el valor del envío."}
]"""

const val DEFAULT_PROMPT = "Eres el asistente de WhatsApp de mi tienda. Vendemos [TUS PRODUCTOS]. " +
    "Precios en [LINK DE TU CATÁLOGO]. Pagos por [FORMAS DE PAGO]. Horario: lunes a sábado de 8 a. m. a 7 p. m. " +
    "Responde corto (máximo 2 frases), amable y en español de Colombia. No inventes precios ni productos."

fun fmtTime(ts: Long): String {
    val d = Date(ts)
    return if (ts >= Store.startOfDay()) SimpleDateFormat("HH:mm", Locale.getDefault()).format(d)
    else SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(d)
}

fun fmtHour(h: Int): String {
    val suf = if (h < 12) "a. m." else "p. m."
    val hh = when {
        h == 0 -> 12
        h > 12 -> h - 12
        else -> h
    }
    return "$hh:00 $suf"
}

fun appName(pkg: String) = if (pkg == WB) "WhatsApp Business" else "WhatsApp"
