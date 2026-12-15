package com.frp.rescate

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat

object C {
    val Bg = Color(0xFF0A0B0E)
    val Surf = Color(0xFF15171C)
    val Card = Color(0xFF121419)
    val Line = Color(0xFF23262D)
    val Txt = Color(0xFFF2F3F5)
    val Mut = Color(0xFF9AA0AA)
    val Acc = Color(0xFFFF3D5A)
    val AccSoft = Color(0x29FF3D5A)
    val Ok = Color(0xFF2EE59D)
    val avatars = listOf(
        Color(0xFFFF8FA3), Color(0xFFC6F432), Color(0xFF7FD8FF), Color(0xFFFFC46B),
        Color(0xFFB9A6FF), Color(0xFF6BF0C0)
    )
}

fun avatarColor(s: String) = C.avatars[(s.hashCode() and 0x7fffffff) % C.avatars.size]
fun initials(s: String): String {
    val parts = s.trim().split(Regex("\\s+")).filter { it.isNotEmpty() && it[0].isLetterOrDigit() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> (parts[0].take(1) + parts[1].take(1)).uppercase()
    }
}

fun isListenerOn(ctx: Context): Boolean =
    NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

fun openWhatsApp(ctx: Context, pkg: String) {
    val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return
    ctx.startActivity(i)
}

// ───────────────────────── Raíz ─────────────────────────

@Composable
fun RescateApp() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openChat by remember { mutableStateOf<Pair<String, String>?>(null) }
    var viewer by remember { mutableStateOf<ViewItem?>(null) }
    val ver by Store.version.collectAsState()

    BackHandler(enabled = openChat != null && viewer == null) { openChat = null }

    CompositionLocalProvider(LocalViewer provides { viewer = it }) {
        Box(Modifier.fillMaxSize().background(C.Bg)) {
            val oc = openChat
            if (oc != null) {
                ChatScreen(oc.first, oc.second, ver) { openChat = null }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        when (tab) {
                            0 -> ChatsScreen(ver, onOpen = { openChat = it }, onBorrados = { tab = 1 })
                            1 -> BorradosScreen(ver) { openChat = it }
                            2 -> EstadosScreen(ver)
                            3 -> StickersScreen()
                            else -> TiendaScreen(ver)
                        }
                    }
                    BottomBar(tab) { tab = it }
                }
            }
            viewer?.let { v -> Viewer(v) { viewer = null } }
        }
    }
}

@Composable
fun BottomBar(tab: Int, onTab: (Int) -> Unit) {
    val items = listOf(
        Triple("Chats", Icons.Default.Home, 0),
        Triple("Borrados", Icons.Default.Delete, 1),
        Triple("Estados", Icons.Default.PlayArrow, 2),
        Triple("Stickers", Icons.Default.Face, 3),
        Triple("Tienda", Icons.Default.ShoppingCart, 4)
    )
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1C1F25)))
        Row(
            Modifier.fillMaxWidth().background(C.Bg).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            items.forEach { (label, icon, i) ->
                val sel = tab == i
                val col = if (sel) C.Acc else C.Mut
                Column(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable { onTab(i) }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(icon, contentDescription = label, tint = col, modifier = Modifier.size(24.dp))
                    Text(label, color = col, fontSize = 11.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

// ───────────────────────── Piezas comunes ─────────────────────────

@Composable
fun Kicker(text: String) {
    Text(
        text.uppercase(), color = C.Acc, fontSize = 12.sp, fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp
    )
}

@Composable
fun BigTitle(text: String) {
    Text(text, color = C.Txt, fontSize = 32.sp, fontWeight = FontWeight.Black, letterSpacing = (-1).sp, lineHeight = 34.sp)
}

@Composable
fun Chips(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, l ->
            val sel = i == selected
            Box(
                Modifier.clip(CircleShape)
                    .background(if (sel) C.Txt else Color.Transparent)
                    .border(1.dp, if (sel) C.Txt else C.Line, CircleShape)
                    .clickable { onPick(i) }
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Text(l, color = if (sel) C.Bg else C.Txt, fontSize = 14.sp, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable
fun Avatar(name: String, size: Int = 50) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(avatarColor(name)),
        contentAlignment = Alignment.Center
    ) {
        Text(initials(name), color = C.Bg, fontWeight = FontWeight.Black, fontSize = (size / 3).sp)
    }
}

@Composable
fun Empty(title: String, sub: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 17.sp)
        Spacer(Modifier.height(6.dp))
        Text(sub, color = C.Mut, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
fun rememberMediaPicker(onDone: () -> Unit): (String) -> Unit {
    val ctx = LocalContext.current
    var target by remember { mutableStateOf(WA) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                Prefs.setMedia(target, uri.toString())
                if (!Uri.decode(uri.toString()).endsWith("/Media")) {
                    Toast.makeText(ctx, "Ojo: debes elegir la carpeta llamada \"Media\"", Toast.LENGTH_LONG).show()
                }
                onDone()
            } catch (e: Exception) {
                Toast.makeText(ctx, "No se pudo guardar el permiso", Toast.LENGTH_SHORT).show()
            }
        }
    }
    return { pkg ->
        target = pkg
        try {
            launcher.launch(mediaInitialUri(pkg))
        } catch (e: Exception) {
            Toast.makeText(ctx, "No se pudo abrir el selector de carpetas", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
fun PermRow(title: String, desc: String, ok: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(enabled = !ok) { onClick() }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(if (ok) C.Ok else C.Line),
            contentAlignment = Alignment.Center
        ) { Text(if (ok) "✓" else "!", color = C.Bg, fontWeight = FontWeight.Black, fontSize = 13.sp) }
        Column(Modifier.weight(1f)) {
            Text(title, color = C.Txt, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Text(desc, color = C.Mut, fontSize = 12.sp, lineHeight = 16.sp)
        }
        if (!ok) Text("Activar", color = C.Acc, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

/** Lista de permisos; se esconde sola cuando todo está activo. */
@Composable
fun PermsCard(ver: Int) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val notif = remember(ver, tick) { isListenerOn(ctx) }
    val usage = remember(ver, tick) { hasUsageAccess(ctx) }
    val waInstalled = remember { ctx.packageManager.getLaunchIntentForPackage(WA) != null }
    val wbInstalled = remember { ctx.packageManager.getLaunchIntentForPackage(WB) != null }
    val mWa = remember(ver, tick) { hasMediaAccess(ctx, WA) }
    val mWb = remember(ver, tick) { hasMediaAccess(ctx, WB) }
    val pick = rememberMediaPicker { tick++ }
    val allOk = notif && usage && (mWa || !waInstalled) && (mWb || !wbInstalled)
    if (allOk) return

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.Surf)
            .border(1.dp, if (notif) C.Line else C.Acc, RoundedCornerShape(20.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text("Activa los permisos", color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 16.sp)
        Spacer(Modifier.height(4.dp))
        PermRow("Acceso a notificaciones", "Obligatorio: atrapa mensajes y rechaza llamadas", notif) {
            ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        PermRow("Acceso a uso de apps", "Detecta cuando borran el único mensaje del chat", usage) {
            ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        if (waInstalled) PermRow("Carpeta Media de WhatsApp", "Rescata audios y fotos borradas, y ve los estados", mWa) { pick(WA) }
        if (wbInstalled) PermRow("Carpeta Media de Business", "Lo mismo para WhatsApp Business", mWb) { pick(WB) }
        if (!notif) {
            Text(
                "Si Android dice \"ajuste restringido\": Ajustes › Apps › FRP Rescate › ⋮ › Permitir ajustes restringidos.",
                color = C.Mut, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Composable
fun ActionButton(label: String, filled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.clip(RoundedCornerShape(14.dp))
            .background(if (filled) C.Acc else C.Surf)
            .border(1.dp, if (filled) C.Acc else C.Line, RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = if (filled) C.Bg else C.Txt, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

// ───────────────────────── Chats ─────────────────────────

@Composable
fun ChatsScreen(ver: Int, onOpen: (Pair<String, String>) -> Unit, onBorrados: () -> Unit) {
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val listenerOn = remember(ver) { isListenerOn(ctx) }
    val chats = remember(ver, q) { Store.chats(q) }
    val today = remember(ver) { Store.deletedToday() }
    val shown = chats.filter {
        when (filter) {
            1 -> it.dels > 0
            2 -> it.pkg == WB
            else -> true
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(C.Acc),
                    contentAlignment = Alignment.Center
                ) { Text("R", color = C.Bg, fontWeight = FontWeight.Black, fontSize = 22.sp) }
                Column {
                    Text("FRP Rescate", color = C.Txt, fontWeight = FontWeight.Black, fontSize = 22.sp, letterSpacing = (-0.5).sp)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (listenerOn) C.Ok else C.Acc))
                        Text(
                            if (listenerOn) "Escuchando WhatsApp" else "Sin permiso de notificaciones",
                            color = C.Mut, fontSize = 12.sp
                        )
                    }
                }
            }
        }
        item { PermsCard(ver) }
        item {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(C.Acc)
                    .clickable { onBorrados() }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("ATRAPADOS HOY", color = C.Bg, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("$today", color = C.Bg, fontSize = 44.sp, fontWeight = FontWeight.Black, lineHeight = 46.sp)
                        Text(
                            if (today == 1) " borrado" else " borrados", color = C.Bg, fontSize = 18.sp,
                            fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp)
                        )
                    }
                }
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(C.Bg),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.KeyboardArrowRight, null, tint = C.Acc) }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(C.Surf)
                    .border(1.dp, C.Line, RoundedCornerShape(14.dp)).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Search, null, tint = C.Mut, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f)) {
                    if (q.isEmpty()) Text("Buscar en mensajes rescatados", color = C.Mut, fontSize = 15.sp)
                    BasicTextField(
                        value = q, onValueChange = { q = it }, singleLine = true,
                        textStyle = TextStyle(color = C.Txt, fontSize = 15.sp),
                        cursorBrush = SolidColor(C.Acc),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        item { Chips(listOf("Todos", "Con borrados", "Business"), filter) { filter = it } }
        if (shown.isEmpty()) {
            item {
                Empty(
                    "Todavía no hay mensajes",
                    "Cuando te lleguen mensajes de WhatsApp aparecerán aquí. Si alguien borra uno, lo verás marcado en rojo."
                )
            }
        }
        items(shown, key = { it.pkg + "|" + it.chat }) { c -> ChatRow(c) { onOpen(c.pkg to c.chat) } }
    }
}

@Composable
fun ChatRow(c: ChatSum, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onClick() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Avatar(c.chat)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    c.chat, color = C.Txt, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                )
                if (c.pkg == WB) {
                    Text(
                        "B", color = C.Bg, fontSize = 10.sp, fontWeight = FontWeight.Black,
                        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(4.dp)).background(C.Ok)
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                Text(fmtTime(c.ts), color = C.Mut, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    c.last, color = C.Mut, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (c.dels > 0) {
                    Row(
                        Modifier.padding(start = 8.dp).clip(CircleShape).background(C.AccSoft)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Delete, null, tint = C.Acc, modifier = Modifier.size(12.dp))
                        Text(" ${c.dels}", color = C.Acc, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

// ───────────────────────── Chat ─────────────────────────

fun Modifier.dashedBorder(color: Color, radius: Float) = this.drawBehind {
    drawRoundRect(
        color = color,
        style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))),
        cornerRadius = CornerRadius(radius)
    )
}

@Composable
fun ChatScreen(pkg: String, chat: String, ver: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var onlyDel by remember { mutableStateOf(false) }
    val all = remember(ver, pkg, chat) { Store.messages(pkg, chat) }
    val medias = remember(ver, pkg, chat) { Store.mediaForChat(pkg, chat) }
    val msgs = if (onlyDel) all.filter { it.del > 0 } else all
    val dels = all.count { it.del > 0 }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 16.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable { onBack() },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.ArrowBack, "Volver", tint = C.Txt) }
            Avatar(chat, 42)
            Column(Modifier.weight(1f)) {
                Text(chat, color = C.Txt, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (dels == 0) appName(pkg) else "$dels ${if (dels == 1) "mensaje borrado rescatado" else "mensajes borrados rescatados"}",
                    color = if (dels == 0) C.Mut else C.Acc, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                )
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1C1F25)))

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (msgs.isEmpty()) item { Empty("Nada por aquí", if (onlyDel) "Nadie ha borrado mensajes en este chat." else "Aún no hay mensajes guardados.") }
            items(msgs, key = { it.id }) { m -> Bubble(m, showSender = m.sender != chat, media = medias[m.id]) }
        }

        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1C1F25)))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ActionButton("Abrir en ${appName(pkg)}", filled = false, modifier = Modifier.weight(1f)) { openWhatsApp(ctx, pkg) }
            ActionButton(if (onlyDel) "Ver todo" else "Solo borrados", filled = true) { onlyDel = !onlyDel }
        }
    }
}

@Composable
fun MediaView(media: Media, title: String) {
    val ctx = LocalContext.current
    val open = LocalViewer.current
    val uri = remember(media.path) { Uri.fromFile(File(media.path)) }
    val name = remember(media.path) { File(media.path).name }
    if (media.kind == K_AUD) {
        AudioBar(uri)
        return
    }
    val bmp by produceState<ImageBitmap?>(null, media.path) {
        value = withContext(Dispatchers.IO) { loadThumb(ctx, uri, media.kind == K_VID) }
    }
    Box(
        Modifier.size(width = 220.dp, height = 160.dp).clip(RoundedCornerShape(12.dp)).background(C.Line)
            .clickable { open(ViewItem(uri, media.kind, title, name)) },
        contentAlignment = Alignment.Center
    ) {
        bmp?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (media.kind == K_VID) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Color(0x8C0A0B0E)),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.PlayArrow, "Video", tint = C.Txt) }
        }
    }
}

@Composable
fun Bubble(m: Msg, showSender: Boolean, media: Media?) {
    val deleted = m.del > 0
    val shape = RoundedCornerShape(topStart = 4.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 18.dp)
    val base = Modifier.fillMaxWidth(0.84f).clip(shape)
    val mod = if (deleted) base.background(Color(0x1AFF3D5A)).dashedBorder(C.Acc, 40f) else base.background(C.Surf)
    Column(mod.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (deleted) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Delete, null, tint = C.Acc, modifier = Modifier.size(13.dp))
                Text(
                    if (m.del == 2) " PROBABLEMENTE BORRADO" else " BORRADO · RESCATADO",
                    color = C.Acc, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp
                )
            }
        }
        if (showSender) Text(m.sender, color = avatarColor(m.sender), fontSize = 13.sp, fontWeight = FontWeight.Bold)
        if (media != null) MediaView(media, m.chat)
        Text(m.body, color = if (media != null) C.Mut else C.Txt, fontSize = if (media != null) 13.sp else 15.sp, lineHeight = 21.sp)
        Text(
            if (deleted) "Enviado ${fmtTime(m.ts)} · borrado ${fmtTime(m.deletedAt)}" else fmtTime(m.ts),
            color = C.Mut, fontSize = 11.sp, modifier = Modifier.align(Alignment.End)
        )
    }
}

// ───────────────────────── Borrados ─────────────────────────

fun bucketOf(kind: Int) = when (kind) {
    K_AUD -> 2
    K_IMG, K_VID -> 1
    else -> 0
}

@Composable
fun BorradosScreen(ver: Int, onOpen: (Pair<String, String>) -> Unit) {
    val list = remember(ver) { Store.deletedList() }
    val medias = remember(ver) { Store.mediaForDeleted() }
    val counts = IntArray(3).also { arr -> list.forEach { arr[bucketOf(it.kind)]++ } }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Kicker("Lo que intentaron esconder")
                BigTitle("Últimos borrados")
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Textos", "Fotos/videos", "Audios").forEachIndexed { i, l ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(C.Surf)
                            .border(1.dp, C.Line, RoundedCornerShape(16.dp)).padding(12.dp)
                    ) {
                        Text("${counts[i]}", color = C.Txt, fontSize = 24.sp, fontWeight = FontWeight.Black)
                        Text(l, color = C.Mut, fontSize = 12.sp)
                    }
                }
            }
        }
        if (list.isEmpty()) {
            item { Empty("Nadie ha borrado nada… todavía", "Cuando alguien borre un mensaje que te llegó, aparecerá aquí al instante.") }
        }
        items(list, key = { it.id }) { m ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Card)
                    .border(1.dp, Color(0xFF1F2229), RoundedCornerShape(18.dp))
                    .clickable { onOpen(m.pkg to m.chat) }.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.width(4.dp).height(56.dp).clip(RoundedCornerShape(4.dp)).background(C.Acc))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row {
                        Text(
                            if (m.sender == m.chat) m.chat else "${m.chat} · ${m.sender}",
                            color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                        )
                        Text(fmtTime(m.deletedAt), color = C.Mut, fontSize = 11.sp)
                    }
                    medias[m.id]?.let { MediaView(it, m.chat) }
                    Text(m.body, color = C.Txt, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(
                        (if (m.del == 2) "Probable · " else "") + listOf("Texto", "Foto/video", "Audio")[bucketOf(m.kind)] + " · " + appName(m.pkg),
                        color = C.Acc, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(CircleShape).background(C.AccSoft).padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

// ───────────────────────── Llamadas ─────────────────────────

@Composable
fun Toggle(on: Boolean) {
    Box(
        Modifier.width(46.dp).height(28.dp).clip(CircleShape).background(if (on) C.Acc else Color(0xFF2A2E36)).padding(4.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
    ) { Box(Modifier.size(20.dp).clip(CircleShape).background(C.Txt)) }
}

@Composable
fun OptionRow(title: String, desc: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onClick() }.padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = C.Txt, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(desc, color = C.Mut, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(12.dp))
        Toggle(on)
    }
}

@Composable
fun Stepper(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = C.Mut, fontSize = 13.sp, modifier = Modifier.width(44.dp))
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(C.Bg).clickable { onChange((value + 23) % 24) },
            contentAlignment = Alignment.Center
        ) { Text("−", color = C.Txt, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
        Text(fmtHour(value), color = C.Txt, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(80.dp))
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(C.Bg).clickable { onChange((value + 1) % 24) },
            contentAlignment = Alignment.Center
        ) { Text("+", color = C.Txt, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun LlamadasScreen(ver: Int) {
    val ctx = LocalContext.current
    var on by remember { mutableStateOf(Prefs.blockOn) }
    var app by remember { mutableStateOf(Prefs.blockPkg) }
    var fav by remember { mutableStateOf(Prefs.allowFav) }
    var favs by remember { mutableStateOf(Prefs.favs) }
    var notif by remember { mutableStateOf(Prefs.notifyCall) }
    var hours by remember { mutableStateOf(Prefs.onlyHours) }
    var sh by remember { mutableIntStateOf(Prefs.startH) }
    var eh by remember { mutableIntStateOf(Prefs.endH) }
    val listenerOn = remember(ver) { isListenerOn(ctx) }
    val batteryOk = remember(ver) {
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }
    val calls = remember(ver) { Store.callsToday() }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Kicker("Solo mensajes, cero llamadas")
                BigTitle("Bloqueo de llamadas")
            }
        }
        if (!listenerOn) item { PermsCard(ver) }
        item {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(if (on) C.Acc else C.Surf)
                    .clickable { on = !on; Prefs.blockOn = on }.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fg = if (on) C.Bg else C.Txt
                Column(Modifier.weight(1f)) {
                    Text(if (on) "Rechazo automático activo" else "Rechazo apagado", color = fg, fontSize = 19.sp, fontWeight = FontWeight.Black)
                    Text(if (on) "Solo en ${appName(app)}" else "Toca para activarlo", color = fg.copy(alpha = 0.85f), fontSize = 13.sp)
                }
                Box(
                    Modifier.width(56.dp).height(32.dp).clip(CircleShape).background(C.Bg).padding(4.dp),
                    contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
                ) { Box(Modifier.size(24.dp).clip(CircleShape).background(if (on) C.Acc else C.Mut)) }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("¿En cuál WhatsApp rechazar?", color = C.Mut, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                listOf(
                    Triple(WA, "WhatsApp", "Tu número personal"),
                    Triple(WB, "WhatsApp Business", "El número de la tienda")
                ).forEach { (pkg, name, desc) ->
                    val sel = app == pkg
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surf)
                            .border(2.dp, if (sel) C.Acc else C.Line, RoundedCornerShape(16.dp))
                            .clickable { app = pkg; Prefs.blockPkg = pkg }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(if (pkg == WB) C.Ok else C.Mut),
                            contentAlignment = Alignment.Center
                        ) { Text(if (pkg == WB) "B" else "WA", color = C.Bg, fontWeight = FontWeight.Black, fontSize = 15.sp) }
                        Column(Modifier.weight(1f)) {
                            Text(name, color = C.Txt, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text(desc, color = C.Mut, fontSize = 12.sp)
                        }
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).border(2.dp, if (sel) C.Acc else C.Line, CircleShape),
                            contentAlignment = Alignment.Center
                        ) { if (sel) Box(Modifier.size(12.dp).clip(CircleShape).background(C.Acc)) }
                    }
                }
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.Surf)
                    .border(1.dp, C.Line, RoundedCornerShape(16.dp))
            ) {
                OptionRow("Dejar pasar favoritos", "Los nombres de tu lista sí pueden llamar", fav) {
                    fav = !fav; Prefs.allowFav = fav
                }
                if (fav) {
                    Box(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 12.dp)
                            .clip(RoundedCornerShape(12.dp)).background(C.Bg).padding(12.dp)
                    ) {
                        if (favs.isEmpty()) Text("Escribe un nombre por línea, como aparece en WhatsApp", color = C.Mut, fontSize = 13.sp)
                        BasicTextField(
                            value = favs, onValueChange = { favs = it; Prefs.favs = it },
                            textStyle = TextStyle(color = C.Txt, fontSize = 14.sp),
                            cursorBrush = SolidColor(C.Acc),
                            modifier = Modifier.fillMaxWidth().height(80.dp)
                        )
                    }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1F2229)))
                OptionRow("Avisarme cuando rechace", "Te llega una notificación con el nombre", notif) {
                    notif = !notif; Prefs.notifyCall = notif
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF1F2229)))
                OptionRow(
                    "Solo en horario de tienda",
                    if (hours) "De ${fmtHour(sh)} a ${fmtHour(eh)}" else "Si está apagado, rechaza siempre",
                    hours
                ) { hours = !hours; Prefs.onlyHours = hours }
                if (hours) {
                    Column(
                        Modifier.padding(horizontal = 14.dp).padding(bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Stepper("Desde", sh) { sh = it; Prefs.startH = it }
                        Stepper("Hasta", eh) { eh = it; Prefs.endH = it }
                    }
                }
            }
        }
        if (!batteryOk) {
            item {
                ActionButton("Evitar que Android cierre la app (batería)", filled = false, modifier = Modifier.fillMaxWidth()) {
                    try {
                        ctx.startActivity(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName))
                        )
                    } catch (_: Exception) {
                        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                }
            }
        }
        item {
            Text("Rechazadas hoy · ${calls.size}", color = C.Mut, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        if (calls.isEmpty()) {
            item { Text("Ninguna por ahora.", color = C.Mut, fontSize = 14.sp, fontStyle = FontStyle.Italic) }
        }
        items(calls) { c ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("✕", color = C.Acc, fontWeight = FontWeight.Bold)
                Text(c.caller, color = C.Txt, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${fmtTime(c.ts)} · ${if (c.pkg == WB) "Business" else "WhatsApp"}", color = C.Mut, fontSize = 12.sp)
            }
        }
    }
}

