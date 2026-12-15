package com.frp.rescate

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SFile(val uri: Uri, val name: String, val video: Boolean, val modified: Long)

private fun listStatuses(ctx: Context, pkg: String): List<SFile> {
    val tree = Uri.parse(Prefs.media(pkg) ?: return emptyList())
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val statusDir = listChildren(ctx, tree, rootId).firstOrNull { it.isDir && it.name == ".Statuses" } ?: return emptyList()
    return listChildren(ctx, tree, statusDir.docId).mapNotNull { f ->
        val l = f.name.lowercase()
        val video = l.endsWith(".mp4") || l.endsWith(".3gp") || l.endsWith(".mkv")
        val image = l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp")
        if (f.isDir || (!video && !image)) null else SFile(docUri(tree, f.docId), f.name, video, f.modified)
    }.sortedByDescending { it.modified }
}

@Composable
fun EstadosScreen(ver: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var which by rememberSaveable { mutableIntStateOf(0) }
    val pkg = if (which == 1) WB else WA
    var confirmAll by remember { mutableStateOf(false) }
    val deleted = remember(ver) { Store.stDeleted() }
    var tick by remember { mutableIntStateOf(0) }
    val access = remember(pkg, tick, ver) { hasMediaAccess(ctx, pkg) }
    val pick = rememberMediaPicker { tick++ }

    val files by produceState<List<SFile>?>(null, pkg, access, tick) {
        value = null
        value = if (access) withContext(Dispatchers.IO) { listStatuses(ctx, pkg) } else emptyList()
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(span = { GridItemSpan(2) }) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Kicker("Míralos y guárdalos")
                    BigTitle("Estados")
                }
                if (which != 2 && access && !files.isNullOrEmpty()) {
                    ActionButton("↓ Todos", filled = false) { confirmAll = true }
                }
            }
        }
        item(span = { GridItemSpan(2) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Chips(listOf("WhatsApp", "Business", "Borrados · ${deleted.size}"), which) { which = it }
                }
                if (access) {
                    Box(
                        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(C.Surf)
                            .border(1.dp, C.Line, RoundedCornerShape(12.dp)).clickable { tick++ },
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.Refresh, "Actualizar", tint = C.Txt, modifier = Modifier.size(20.dp)) }
                }
            }
        }

        val list = files
        if (which == 2) {
            item(span = { GridItemSpan(2) }) {
                Text(
                    "La app guarda una copia de cada estado que ves. Si desaparece antes de 24 h, lo borró quien lo subió. " +
                        "WhatsApp no dice de quién es cada estado, así que no se sabe quién lo borró.",
                    color = C.Mut, fontSize = 12.sp, lineHeight = 17.sp
                )
            }
            if (deleted.isEmpty()) {
                item(span = { GridItemSpan(2) }) {
                    Empty("Nadie ha borrado estados", "Mira estados en WhatsApp como siempre; si alguno se borra, aparece aquí.")
                }
            } else {
                items(deleted, key = { "d" + it.id }) { d -> DeletedStatusTile(d) }
            }
        } else if (!access) {
            item(span = { GridItemSpan(2) }) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.Surf)
                        .border(1.dp, C.Line, RoundedCornerShape(20.dp)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Dale acceso a la carpeta Media de ${appName(pkg)}", color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Se abrirá la carpeta \"Media\". Toca \"Usar esta carpeta\" y luego \"Permitir\". " +
                            "Con ese mismo permiso la app también rescata los audios y fotos que borren.",
                        color = C.Mut, fontSize = 13.sp, lineHeight = 18.sp
                    )
                    ActionButton("Dar acceso a la carpeta", filled = true, modifier = Modifier.fillMaxWidth()) { pick(pkg) }
                }
            }
        } else if (list == null) {
            item(span = { GridItemSpan(2) }) { Empty("Cargando estados…", "") }
        } else if (list.isEmpty()) {
            item(span = { GridItemSpan(2) }) {
                Empty("No hay estados", "Abre WhatsApp, mira los estados que quieras y vuelve aquí. Toca ↻ para actualizar.")
            }
        } else {
            items(list, key = { it.uri.toString() }) { f -> StatusTile(f, appName(pkg)) }
        }
    }

    if (confirmAll) {
        val list = files ?: emptyList()
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            containerColor = C.Surf,
            title = { Text("¿Guardar ${list.size} estados?", color = C.Txt) },
            text = { Text("Todos van a quedar en tu galería, en el álbum «FRP Rescate». Para guardar solo algunos, toca ↓ en cada uno.", color = C.Mut) },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            list.count { saveToGallery(ctx, it.uri, it.name, if (it.video) K_VID else K_IMG) }
                        }
                        Toast.makeText(ctx, "$ok estados guardados en tu galería", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Guardar todos", color = C.Acc) }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancelar", color = C.Mut) } }
        )
    }
}

@Composable
fun DeletedStatusTile(d: StItem) {
    val ctx = LocalContext.current
    val open = LocalViewer.current
    val uri = remember(d.path) { Uri.fromFile(java.io.File(d.path)) }
    val kind = if (d.video) K_VID else K_IMG
    val bmp by produceState<ImageBitmap?>(null, d.path) {
        value = withContext(Dispatchers.IO) { loadThumb(ctx, uri, d.video) }
    }
    val mins = ((d.goneAt - d.modified) / 60_000).coerceAtLeast(1)
    val lasted = if (mins < 60) "$mins min" else "${mins / 60} h ${mins % 60} min"
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(C.Card)
            .border(1.5.dp, C.Acc, RoundedCornerShape(18.dp)).clickable {
                open(ViewItem(uri, kind, "Estado borrado · ${appName(d.pkg)}", d.name))
            }
    ) {
        Box(Modifier.fillMaxWidth().height(170.dp).background(C.Surf)) {
            bmp?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            if (d.video) {
                Box(
                    Modifier.align(Alignment.Center).size(42.dp).clip(CircleShape).background(Color(0x8C0A0B0E)),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.PlayArrow, "Video", tint = C.Txt) }
            }
        }
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text((if (d.video) "VIDEO" else "FOTO") + " BORRADO", color = C.Acc, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text("Subido ${fmtTime(d.modified)}", color = C.Txt, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text("Duró $lasted · ${if (d.pkg == WB) "Business" else "WhatsApp"}", color = C.Mut, fontSize = 11.sp)
        }
    }
}

@Composable
fun StatusTile(f: SFile, app: String) {
    val ctx = LocalContext.current
    val open = LocalViewer.current
    val scope = rememberCoroutineScope()
    val kind = if (f.video) K_VID else K_IMG
    val bmp by produceState<ImageBitmap?>(null, f.uri) {
        value = withContext(Dispatchers.IO) { loadThumb(ctx, f.uri, f.video) }
    }
    Box(
        Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(18.dp)).background(C.Surf)
            .clickable { open(ViewItem(f.uri, kind, "Estado · $app", f.name)) }
    ) {
        bmp?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (f.video) {
            Box(
                Modifier.align(Alignment.Center).size(46.dp).clip(CircleShape).background(Color(0x8C0A0B0E)),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.PlayArrow, "Video", tint = C.Txt) }
        }
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                fmtTime(f.modified), color = C.Bg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(CircleShape).background(Color(0xCCF2F3F5)).padding(horizontal = 8.dp, vertical = 3.dp)
            )
            Box(Modifier.weight(1f))
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(C.Bg).clickable {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { saveToGallery(ctx, f.uri, f.name, kind) }
                        Toast.makeText(ctx, if (ok) "Guardado en tu galería" else "No se pudo guardar", Toast.LENGTH_SHORT).show()
                    }
                },
                contentAlignment = Alignment.Center
            ) { Text("↓", color = C.Acc, fontSize = 22.sp, fontWeight = FontWeight.Black) }
        }
    }
}
