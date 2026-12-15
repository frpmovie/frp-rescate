package com.frp.rescate

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun TiendaScreen(ver: Int) {
    var sub by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp)) {
            Chips(listOf("Respuestas", "Llamadas"), sub) { sub = it }
        }
        Box(Modifier.weight(1f)) {
            if (sub == 0) RespuestasScreen(ver) else LlamadasScreen(ver)
        }
    }
}

@Composable
fun Field(value: String, hint: String, minHeight: Int = 0, secret: Boolean = false, onChange: (String) -> Unit) {
    Box(
        Modifier.fillMaxWidth().heightIn(min = minHeight.dp).clip(RoundedCornerShape(12.dp)).background(C.Bg)
            .border(1.dp, C.Line, RoundedCornerShape(12.dp)).padding(12.dp)
    ) {
        if (value.isEmpty()) Text(hint, color = C.Mut, fontSize = 13.sp, lineHeight = 18.sp)
        BasicTextField(
            value = value, onValueChange = onChange,
            singleLine = minHeight == 0,
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = TextStyle(color = C.Txt, fontSize = 14.sp, lineHeight = 20.sp),
            cursorBrush = SolidColor(C.Acc),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
fun SectionTitle(text: String, extra: String = "", extraColor: Color = C.Ok) {
    Row {
        Text(text, color = C.Mut, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        if (extra.isNotEmpty()) Text(" $extra", color = extraColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun RespuestasScreen(ver: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(Prefs.autoOn) }
    var app by remember { mutableStateOf(Prefs.autoPkg) }
    val rules = remember { mutableStateListOf<Rule>().apply { addAll(AutoReply.rules()) } }
    var aiOn by remember { mutableStateOf(Prefs.aiOn) }
    var key by remember { mutableStateOf(Prefs.apiKey) }
    var prompt by remember { mutableStateOf(Prefs.aiPrompt) }
    var fallback by remember { mutableStateOf(Prefs.fallbackMsg) }
    var m1 by remember { mutableStateOf(Prefs.model1) }
    var m2 by remember { mutableStateOf(Prefs.model2) }
    var advanced by remember { mutableStateOf(false) }
    var hours by remember { mutableStateOf(Prefs.autoHours) }
    var skipOn by remember { mutableStateOf(Prefs.autoSkipOn) }
    var skip by remember { mutableStateOf(Prefs.autoSkip) }
    var cool by remember { mutableStateOf(Prefs.autoCooldown) }
    var notify by remember { mutableStateOf(Prefs.autoNotify) }
    var testQ by remember { mutableStateOf("") }
    var testA by remember { mutableStateOf<Answer?>(null) }
    var testing by remember { mutableStateOf(false) }
    val log = remember(ver) { Store.repliesToday() }
    val aiUsed = remember(ver) { Prefs.aiUsedToday() }
    val listenerOn = remember(ver) { isListenerOn(ctx) }

    fun saveRules() = AutoReply.saveRules(rules.toList())

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Kicker("Tu tienda atiende sola")
                BigTitle("Respuestas automáticas")
            }
        }
        if (!listenerOn) item { PermsCard(ver) }
        // Tarjeta principal
        item {
            val fg = if (on) C.Bg else C.Txt
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(if (on) C.Acc else C.Surf)
                    .clickable { on = !on; Prefs.autoOn = on }.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (on) "Respondiendo solo" else "Respuestas apagadas", color = fg, fontSize = 19.sp, fontWeight = FontWeight.Black)
                        Text(
                            if (on) "En ${appName(app)} · espera 4 s antes de responder" else "Toca para activarlas",
                            color = fg.copy(alpha = 0.85f), fontSize = 13.sp
                        )
                    }
                    Box(
                        Modifier.width(56.dp).height(32.dp).clip(CircleShape).background(C.Bg).padding(4.dp),
                        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
                    ) { Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) C.Acc else C.Mut)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        log.size to "Hoy",
                        log.count { it.src == "REGLA" } to "Por reglas",
                        log.count { it.src == "IA" } to "Por IA"
                    ).forEach { (n, l) ->
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Color(0x290A0B0E)).padding(10.dp)
                        ) {
                            Text("$n", color = fg, fontSize = 22.sp, fontWeight = FontWeight.Black)
                            Text(l, color = fg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(WB to "WhatsApp Business", WA to "WhatsApp").forEach { (pkg, name) ->
                    val sel = app == pkg
                    Box(
                        Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(C.Surf)
                            .border(2.dp, if (sel) C.Acc else C.Line, RoundedCornerShape(14.dp))
                            .clickable { app = pkg; Prefs.autoPkg = pkg }.padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) { Text(name, color = if (sel) C.Acc else C.Txt, fontWeight = FontWeight.SemiBold, fontSize = 13.sp) }
                }
            }
        }

        // 1 · Reglas
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle("1 · Reglas rápidas", "(no gastan IA)") }
                ActionButton("+ Regla", filled = false) { rules.add(Rule("", "")); saveRules() }
            }
        }
        itemsIndexed(rules) { i, r ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surf)
                    .border(1.dp, C.Line, RoundedCornerShape(16.dp)).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SI DICE (separa con comas)", color = C.Mut, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text("Quitar", color = C.Acc, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { rules.removeAt(i); saveRules() }.padding(6.dp))
                }
                Field(r.keys, "precio, cuánto, vale") { rules[i] = r.copy(keys = it); saveRules() }
                Text("RESPONDE", color = C.Mut, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                Field(r.reply, "Escribe la respuesta…", minHeight = 64) { rules[i] = r.copy(reply = it); saveRules() }
            }
        }

        // 2 · IA
        item { SectionTitle("2 · IA para lo demás") }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surf)
                    .border(1.dp, C.Line, RoundedCornerShape(16.dp))
            ) {
                OptionRow(
                    "Responder con Gemini",
                    if (key.isBlank()) "Falta la llave de la API" else "$aiUsed de ${Prefs.aiLimit} usos hoy",
                    aiOn
                ) { aiOn = !aiOn; Prefs.aiOn = aiOn }
                Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Llave de la API (aistudio.google.com)", color = C.Mut, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Field(key, "Pega tu llave aquí", secret = true) { key = it; Prefs.apiKey = it }
                    Text("Lo que la IA sabe de tu tienda", color = C.Mut, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Field(prompt, "Productos, precios, pagos, horario…", minHeight = 120) { prompt = it; Prefs.aiPrompt = it }
                    Text("Si Gemini está saturado o no sabe, manda esto:", color = C.Mut, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Field(fallback, "¡Hola! Ya te atiendo en un momento", minHeight = 48) { fallback = it; Prefs.fallbackMsg = it }
                    Text(
                        if (advanced) "Ocultar opciones avanzadas" else "Opciones avanzadas (modelos)",
                        color = C.Acc, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { advanced = !advanced }.padding(vertical = 4.dp)
                    )
                    if (advanced) {
                        Text("Modelo principal", color = C.Mut, fontSize = 12.sp)
                        Field(m1, "gemini-3.5-flash-lite") { m1 = it; Prefs.model1 = it }
                        Text("Modelo de respaldo", color = C.Mut, fontSize = 12.sp)
                        Field(m2, "gemini-2.5-flash-lite") { m2 = it; Prefs.model2 = it }
                    }
                }
            }
        }

        // Probar
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Card)
                    .border(1.dp, Color(0xFF1F2229), RoundedCornerShape(16.dp)).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Probar sin enviar nada", color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Field(testQ, "Escribe como si fueras un cliente…") { testQ = it }
                ActionButton(if (testing) "Pensando…" else "Ver qué respondería", filled = true, modifier = Modifier.fillMaxWidth()) {
                    if (testing || testQ.isBlank()) return@ActionButton
                    testing = true
                    scope.launch {
                        testA = withContext(Dispatchers.IO) { AutoReply.decide(app, "", testQ, useQuota = false) }
                        testing = false
                        if (testA == null) Toast.makeText(ctx, "Ninguna regla aplica y la IA está apagada", Toast.LENGTH_SHORT).show()
                    }
                }
                testA?.let { a ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                        SrcTag(a.src)
                        Text(a.text, color = C.Txt, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
            }
        }

        // 3 · Controles
        item { SectionTitle("3 · Controles") }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surf)
                    .border(1.dp, C.Line, RoundedCornerShape(16.dp))
            ) {
                OptionRow("Solo en horario de tienda", "De ${fmtHour(Prefs.startH)} a ${fmtHour(Prefs.endH)} (se cambia en Llamadas)", hours) {
                    hours = !hours; Prefs.autoHours = hours
                }
                Divider()
                OptionRow("No responder a mis contactos", "Familia y amigos de la lista", skipOn) {
                    skipOn = !skipOn; Prefs.autoSkipOn = skipOn
                }
                if (skipOn) {
                    Box(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                        Field(skip, "Un nombre por línea, como sale en WhatsApp", minHeight = 70) { skip = it; Prefs.autoSkip = it }
                    }
                }
                Divider()
                OptionRow("Una respuesta por cliente cada 10 min", "Para que no parezca bot ni spam", cool) {
                    cool = !cool; Prefs.autoCooldown = cool
                }
                Divider()
                OptionRow("Avisarme lo que la IA no supo", "Te llega una notificación para responder tú", notify) {
                    notify = !notify; Prefs.autoNotify = notify
                }
            }
        }
        item {
            Text(
                "Nunca responde en grupos ni a fotos o audios. Solo funciona con mensajes que te lleguen como notificación.",
                color = C.Mut, fontSize = 12.sp, lineHeight = 17.sp
            )
        }

        // Historial
        item { SectionTitle("Respuestas de hoy · ${log.size}", "") }
        if (log.isEmpty()) item { Text("Ninguna por ahora.", color = C.Mut, fontSize = 14.sp) }
        items(log) { l ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                SrcTag(l.src)
                Column(Modifier.weight(1f)) {
                    Text("${l.who} · «${l.q}»", color = C.Txt, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("→ ${l.a}", color = C.Mut, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(fmtTime(l.ts), color = C.Mut, fontSize = 11.sp)
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1F2229)))
}

@Composable
fun SrcTag(src: String) {
    val bg = when (src) {
        "REGLA" -> C.Ok
        "IA" -> Color(0xFFB9A6FF)
        else -> Color(0xFFFFB020)
    }
    Text(
        src, color = C.Bg, fontSize = 10.sp, fontWeight = FontWeight.Black,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(bg).padding(horizontal = 7.dp, vertical = 3.dp)
    )
}
