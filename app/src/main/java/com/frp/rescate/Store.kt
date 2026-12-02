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

private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "rescate.db", null, 2) {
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

    /** Carpeta "Media" de WhatsApp (sirve para estados y para rescatar audios/fotos). */
    fun media(pkg: String): String? = sp.getString("media_$pkg", null)
    fun setMedia(pkg: String, uri: String) = sp.edit().putString("media_$pkg", uri).apply()
}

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
