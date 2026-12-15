package com.frp.rescate

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Calendar

data class Rule(val keys: String, val reply: String)

data class Answer(val text: String, val src: String) // src: REGLA, IA, RESPALDO

object AutoReply {
    private val thread = HandlerThread("frp-auto").apply { start() }
    private val handler = Handler(thread.looper)
    private val lastSent = java.util.concurrent.ConcurrentHashMap<String, String>()

    // ───────── Reglas ─────────

    fun rules(): List<Rule> = try {
        val arr = JSONArray(Prefs.rulesJson)
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Rule(o.optString("keys"), o.optString("reply"))
        }
    } catch (e: Exception) {
        emptyList()
    }

    fun saveRules(list: List<Rule>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("keys", it.keys).put("reply", it.reply)) }
        Prefs.rulesJson = arr.toString()
    }

    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    fun matchRule(text: String): Rule? {
        val t = " " + norm(text).replace(Regex("[^a-z0-9ñ ]"), " ") + " "
        return rules().firstOrNull { r ->
            r.reply.isNotBlank() && r.keys.split(",").map { norm(it).trim() }.filter { it.isNotEmpty() }
                .any { k -> t.contains(" $k ") || (k.length >= 5 && t.contains(k)) }
        }
    }

    // ───────── IA (Gemini) ─────────

    private class Busy : Exception()

    private fun gemini(model: String, prompt: String, userText: String): String? {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
            .put(
                "contents", JSONArray().put(
                    JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))
                )
            )
            .put("generationConfig", JSONObject().put("temperature", 0.6).put("maxOutputTokens", 400))
        val con = url.openConnection() as HttpURLConnection
        try {
            con.requestMethod = "POST"
            con.connectTimeout = 10_000
            con.readTimeout = 25_000
            con.doOutput = true
            con.setRequestProperty("Content-Type", "application/json")
            con.setRequestProperty("x-goog-api-key", Prefs.apiKey)
            con.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = con.responseCode
            if (code == 429 || code >= 500) throw Busy()
            if (code != 200) {
                Log.w("FRPRescate", "Gemini $code: " + (con.errorStream?.bufferedReader()?.readText() ?: ""))
                return null
            }
            val json = JSONObject(con.inputStream.bufferedReader().readText())
            val parts = json.optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: return null
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("thought")) sb.append(p.optString("text"))
            }
            return sb.toString().trim().ifEmpty { null }
        } catch (e: Busy) {
            throw e
        } catch (e: java.io.IOException) {
            throw Busy() // sin internet o tiempo agotado: lo tratamos como saturado
        } finally {
            con.disconnect()
        }
    }

    /** Pregunta a la IA con reintentos y modelo de respaldo. null = no supo o no se pudo. */
    fun askAi(userText: String): String? {
        if (Prefs.apiKey.isBlank()) return null
        val prompt = Prefs.aiPrompt + "\n\nSi no tienes la información para responder, responde exactamente: NO_SE"
        val tries = listOf(Prefs.model1 to 0L, Prefs.model1 to 3_000L, Prefs.model1 to 6_000L, Prefs.model2 to 2_000L)
        for ((model, wait) in tries) {
            if (model.isBlank()) continue
            if (wait > 0) Thread.sleep(wait)
            try {
                val out = gemini(model, prompt, userText) ?: return null
                return if (out.contains("NO_SE")) null else out
            } catch (e: Busy) {
                continue
            }
        }
        return null
    }

    /** Decide qué responder. Lo usa también el botón "Probar". */
    fun decide(pkg: String, chat: String, text: String, useQuota: Boolean): Answer? {
        matchRule(text)?.let { return Answer(it.reply, "REGLA") }
        if (Prefs.aiOn && Prefs.apiKey.isNotBlank()) {
            if (!useQuota || Prefs.takeAiQuota()) {
                val history = if (chat.isEmpty()) "" else Store.recentText(pkg, chat, 8).joinToString("\n") {
                    (if (it.sender == chat) "Cliente" else it.sender) + ": " + it.body
                }
                val q = if (history.isBlank()) text else "Conversación reciente:\n$history\n\nResponde al último mensaje del cliente: $text"
                askAi(q)?.let { return Answer(it, "IA") }
            }
            return Answer(Prefs.fallbackMsg, "RESPALDO")
        }
        return null
    }

    // ───────── Disparo desde la notificación ─────────

    private fun inHours(): Boolean {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val s = Prefs.startH
        val e = Prefs.endH
        return if (s <= e) h in s until e else (h >= s || h < e)
    }

    private fun replyAction(n: Notification): Notification.Action? {
        val all = ArrayList<Notification.Action>()
        n.actions?.let { all.addAll(it) }
        try {
            all.addAll(Notification.WearableExtender(n).actions)
        } catch (_: Exception) {
        }
        return all.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
    }

    fun onIncoming(ctx: Context, n: Notification, pkg: String, chat: String, sender: String, text: String, isGroup: Boolean) {
        if (!Prefs.autoOn || pkg != Prefs.autoPkg || isGroup) return
        if (text.isBlank() || kindOf(text) != K_TEXT) return
        // Nunca responder a nuestras propias respuestas (evita bucles)
        if (text.trim() == lastSent["$pkg|$chat"]?.trim() || text.trim() == Prefs.fallbackMsg.trim()) return
        if (rules().any { it.reply.trim() == text.trim() }) return
        if (Prefs.autoHours && !inHours()) return
        if (Prefs.autoSkipOn) {
            val skip = Prefs.autoSkip.lines().map { norm(it).trim() }.filter { it.isNotEmpty() }
            val c = norm(chat)
            if (skip.any { c.contains(it) }) return
        }
        val key = "$pkg|$chat"
        val now = System.currentTimeMillis()
        val cool = if (Prefs.autoCooldown) 10 * 60_000L else 60_000L
        if (now - Prefs.lastReply(key) < cool) return
        val action = replyAction(n) ?: return
        Prefs.setLastReply(key, now) // se marca ya para no responder dos veces al mismo mensaje

        val app = ctx.applicationContext
        handler.post {
            try {
                val started = System.currentTimeMillis()
                val ans = decide(pkg, chat, text, useQuota = true) ?: return@post
                if (ans.text.isBlank()) return@post
                // Pausa humana: mínimo 4 segundos desde que llegó el mensaje
                val wait = 4_000 - (System.currentTimeMillis() - started)
                if (wait > 0) Thread.sleep(wait)
                lastSent[key] = ans.text
                send(app, action, ans.text)
                Store.logReply(pkg, chat, text, ans.text, ans.src)
                Store.bump()
                if (ans.src == "RESPALDO" && Prefs.autoNotify) {
                    Store.notify(app, "tienda", "$chat necesita respuesta", "«$text» — la IA no pudo responder, contéstale tú.")
                }
            } catch (e: Exception) {
                Log.e("FRPRescate", "Error en respuesta automática", e)
            }
        }
    }

    private fun send(ctx: Context, action: Notification.Action, text: String) {
        val inputs = action.remoteInputs ?: return
        val intent = Intent()
        val bundle = Bundle()
        for (ri in inputs) bundle.putCharSequence(ri.resultKey, text)
        RemoteInput.addResultsToIntent(inputs, intent, bundle)
        action.actionIntent.send(ctx, 0, intent)
    }
}
