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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
    val pkg = if (which == 0) WA else WB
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
                if (access && !files.isNullOrEmpty()) {
                    ActionButton("↓ Todos", filled = true) {
                        val list = files ?: emptyList()
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                list.count { saveToGallery(ctx, it.uri, it.name, if (it.video) K_VID else K_IMG) }
                            }
                            Toast.makeText(ctx, "$ok estados guardados en tu galería", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }
        item(span = { GridItemSpan(2) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { Chips(listOf("WhatsApp", "Business"), which) { which = it } }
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
        if (!access) {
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
