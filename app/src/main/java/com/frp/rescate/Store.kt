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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

const val WA = "com.whatsapp"
const val WB = "com.whatsapp.w4b"

data class ChatSum(val pkg: String, val chat: String, val last: String, val ts: Long, val dels: Int)
data class Msg(
    val id: Long, val pkg: String, val chat: String, val sender: String,
    val body: String, val ts: Long, val deleted: Boolean, val deletedAt: Long
)
data class CallItem(val pkg: String, val caller: String, val ts: Long)

private class Db(ctx: Context) : SQLiteOpenHelper(ctx, "rescate.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE msg(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, chat TEXT NOT NULL, " +
                "sender TEXT NOT NULL, body TEXT NOT NULL, ts INTEGER NOT NULL, deleted INTEGER NOT NULL DEFAULT 0, " +
                "deleted_at INTEGER NOT NULL DEFAULT 0, UNIQUE(pkg, chat, sender, ts, body))"
        )
        db.execSQL("CREATE INDEX idx_msg_chat ON msg(pkg, chat, ts)")
        db.execSQL(
            "CREATE TABLE calls(id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT NOT NULL, caller TEXT NOT NULL, ts INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
}

object Store {
    private var db: Db? = null
    val version = MutableStateFlow(0)

    fun init(ctx: Context) {
        if (db != null) return
        val app = ctx.applicationContext
        db = Db(app)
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

    fun insertMsg(pkg: String, chat: String, sender: String, body: String, ts: Long): Boolean {
        val cv = ContentValues().apply {
            put("pkg", pkg); put("chat", chat); put("sender", sender); put("body", body); put("ts", ts)
        }
        return w.insertWithOnConflict("msg", null, cv, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    /** Marca como borrado el mensaje original y devuelve su texto (o null si no lo teníamos). */
    fun markDeleted(pkg: String, chat: String, sender: String, ts: Long): String? {
        val now = System.currentTimeMillis()
        // 1) Coincidencia exacta por hora del mensaje
        r.rawQuery(
            "SELECT id, body FROM msg WHERE pkg=? AND chat=? AND sender=? AND ts=? AND deleted=0 ORDER BY id DESC LIMIT 1",
            arrayOf(pkg, chat, sender, ts.toString())
        ).use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0); val body = c.getString(1)
                w.execSQL("UPDATE msg SET deleted=1, deleted_at=? WHERE id=?", arrayOf<Any>(now, id))
                return body
            }
        }
        // 2) Respaldo: el último mensaje de esa persona en ese chat (últimas 48 h)
        r.rawQuery(
            "SELECT id, body FROM msg WHERE pkg=? AND chat=? AND sender=? AND deleted=0 AND ts<=? AND ts>=? ORDER BY ts DESC LIMIT 1",
            arrayOf(pkg, chat, sender, (ts + 5000).toString(), (ts - 172_800_000L).toString())
        ).use { c ->
            if (c.moveToFirst()) {
                val id = c.getLong(0); val body = c.getString(1)
                w.execSQL("UPDATE msg SET deleted=1, deleted_at=? WHERE id=?", arrayOf<Any>(now, id))
                return body
            }
        }
        return null
    }

    fun chats(query: String): List<ChatSum> {
        val out = ArrayList<ChatSum>()
        val q = "%${query.trim()}%"
        val sql = if (query.isBlank())
            "SELECT pkg, chat, body, MAX(ts) AS t, SUM(deleted) FROM msg GROUP BY pkg, chat ORDER BY t DESC"
        else
            "SELECT pkg, chat, body, MAX(ts) AS t, SUM(deleted) FROM msg WHERE chat LIKE ? OR body LIKE ? GROUP BY pkg, chat ORDER BY t DESC"
        val args = if (query.isBlank()) null else arrayOf(q, q)
        r.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(ChatSum(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4)))
            }
        }
        return out
    }

    private fun readMsgs(sql: String, args: Array<String>?): List<Msg> {
        val out = ArrayList<Msg>()
        r.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(
                    Msg(
                        c.getLong(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                        c.getLong(5), c.getInt(6) == 1, c.getLong(7)
                    )
                )
            }
        }
        return out
    }

    private const val COLS = "id, pkg, chat, sender, body, ts, deleted, deleted_at"

    fun messages(pkg: String, chat: String): List<Msg> =
        readMsgs("SELECT $COLS FROM msg WHERE pkg=? AND chat=? ORDER BY ts ASC, id ASC", arrayOf(pkg, chat))

    fun deletedList(): List<Msg> =
        readMsgs("SELECT $COLS FROM msg WHERE deleted=1 ORDER BY deleted_at DESC LIMIT 300", null)

    fun deletedToday(): Int {
        r.rawQuery("SELECT COUNT(*) FROM msg WHERE deleted=1 AND deleted_at>=?", arrayOf(startOfDay().toString())).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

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

    fun clearAll() {
        w.execSQL("DELETE FROM msg")
        w.execSQL("DELETE FROM calls")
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

    fun tree(pkg: String): String? = sp.getString("tree_$pkg", null)
    fun setTree(pkg: String, uri: String) = sp.edit().putString("tree_$pkg", uri).apply()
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
