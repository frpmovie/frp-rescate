package com.frp.rescate

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SFile(val uri: Uri, val name: String, val video: Boolean, val modified: Long)

private fun statusesDocId(pkg: String) =
    if (pkg == WB) "primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media/.Statuses"
    else "primary:Android/media/com.whatsapp/WhatsApp/Media/.Statuses"

private fun hasTreeAccess(ctx: Context, uri: String?): Boolean {
    if (uri == null) return false
    return ctx.contentResolver.persistedUriPermissions.any { it.uri.toString() == uri && it.isReadPermission }
}

private fun listStatuses(ctx: Context, tree: String): List<SFile> {
    val root = DocumentFile.fromTreeUri(ctx, Uri.parse(tree)) ?: return emptyList()
    return root.listFiles().mapNotNull { f ->
        val name = f.name ?: return@mapNotNull null
        val l = name.lowercase()
        val video = l.endsWith(".mp4") || l.endsWith(".3gp") || l.endsWith(".mkv")
        val image = l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp")
        if (!f.isFile || (!video && !image)) null else SFile(f.uri, name, video, f.lastModified())
    }.sortedByDescending { it.modified }
}

private fun loadThumb(ctx: Context, f: SFile): ImageBitmap? = try {
    if (f.video) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, f.uri)
            r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 360, 640)?.asImageBitmap()
        } finally {
            r.release()
        }
    } else {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(f.uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (opts.outWidth / (sample * 2) >= 360 && opts.outHeight / (sample * 2) >= 360) sample *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 }
        ctx.contentResolver.openInputStream(f.uri)?.use { BitmapFactory.decodeStream(it, null, o2) }?.asImageBitmap()
    }
} catch (e: Exception) {
    null
}

private fun saveToGallery(ctx: Context, f: SFile): Boolean = try {
    val l = f.name.lowercase()
    val mime = when {
        f.video -> "video/mp4"
        l.endsWith(".png") -> "image/png"
        l.endsWith(".webp") -> "image/webp"
        else -> "image/jpeg"
    }
    val cv = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "FRP_" + f.name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(
            MediaStore.MediaColumns.RELATIVE_PATH,
            (if (f.video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/FRP Rescate"
        )
    }
    val col = if (f.video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val out = ctx.contentResolver.insert(col, cv)
    if (out == null) false else {
        ctx.contentResolver.openOutputStream(out)?.use { o ->
            ctx.contentResolver.openInputStream(f.uri)?.use { it.copyTo(o) }
        }
        true
    }
} catch (e: Exception) {
    false
}

@Composable
fun EstadosScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var which by rememberSaveable { mutableIntStateOf(0) }
    val pkg = if (which == 0) WA else WB
    var tick by remember { mutableIntStateOf(0) }
    var tree by remember(pkg, tick) { mutableStateOf(Prefs.tree(pkg)) }
    val access = remember(tree, tick) { hasTreeAccess(ctx, tree) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                Prefs.setTree(pkg, uri.toString())
                tree = uri.toString()
                tick++
            } catch (e: Exception) {
                Toast.makeText(ctx, "No se pudo guardar el permiso", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val files by produceState<List<SFile>?>(null, tree, access, tick) {
        val t = tree
        value = if (access && t != null) withContext(Dispatchers.IO) { listStatuses(ctx, t) } else emptyList()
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
                    Kicker("Guárdalos antes de 24 h")
                    BigTitle("Estados")
                }
                if (access && !files.isNullOrEmpty()) {
                    ActionButton("↓ Todos", filled = true) {
                        val list = files ?: emptyList()
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { list.count { saveToGallery(ctx, it) } }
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

        if (!access) {
            item(span = { GridItemSpan(2) }) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.Surf)
                        .border(1.dp, C.Line, RoundedCornerShape(20.dp)).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Dale acceso a los estados de ${appName(pkg)}", color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Se abrirá la carpeta .Statuses. Solo toca \"Usar esta carpeta\" y luego \"Permitir\". " +
                            "Primero mira los estados en WhatsApp para que aparezcan aquí.",
                        color = C.Mut, fontSize = 13.sp, lineHeight = 18.sp
                    )
                    ActionButton("Dar acceso a la carpeta", filled = true, modifier = Modifier.fillMaxWidth()) {
                        val initial = DocumentsContract.buildDocumentUri(
                            "com.android.externalstorage.documents", statusesDocId(pkg)
                        )
                        try {
                            picker.launch(initial)
                        } catch (e: Exception) {
                            Toast.makeText(ctx, "No se pudo abrir el selector de carpetas", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        } else if (files == null) {
            item(span = { GridItemSpan(2) }) { Empty("Cargando estados…", "") }
        } else if (files!!.isEmpty()) {
            item(span = { GridItemSpan(2) }) {
                Empty("No hay estados", "Abre WhatsApp, mira los estados que quieras guardar y vuelve aquí.")
            }
        } else {
            items(files!!, key = { it.uri.toString() }) { f -> StatusTile(f) }
        }
    }
}

@Composable
fun StatusTile(f: SFile) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val bmp by produceState<ImageBitmap?>(null, f.uri) {
        value = withContext(Dispatchers.IO) { loadThumb(ctx, f) }
    }
    Box(
        Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(18.dp)).background(C.Surf)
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
                        val ok = withContext(Dispatchers.IO) { saveToGallery(ctx, f) }
                        Toast.makeText(ctx, if (ok) "Guardado en tu galería" else "No se pudo guardar", Toast.LENGTH_SHORT).show()
                    }
                },
                contentAlignment = Alignment.Center
            ) { Text("↓", color = C.Acc, fontSize = 22.sp, fontWeight = FontWeight.Black) }
        }
    }
}
