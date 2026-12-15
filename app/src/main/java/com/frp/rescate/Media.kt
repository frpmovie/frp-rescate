package com.frp.rescate

import android.app.AppOpsManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

// ───────────────────────── Permisos ─────────────────────────

fun hasUsageAccess(ctx: Context): Boolean {
    val ops = ctx.getSystemService(AppOpsManager::class.java)
    val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
    return mode == AppOpsManager.MODE_ALLOWED
}

fun hasMediaAccess(ctx: Context, pkg: String): Boolean {
    val uri = Prefs.media(pkg) ?: return false
    return ctx.contentResolver.persistedUriPermissions.any { it.uri.toString() == uri && it.isReadPermission }
}

fun mediaDocId(pkg: String) =
    if (pkg == WB) "primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media"
    else "primary:Android/media/com.whatsapp/WhatsApp/Media"

fun mediaInitialUri(pkg: String): Uri =
    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", mediaDocId(pkg))

// ───────────────────────── Lectura de carpetas (SAF) ─────────────────────────

data class DocItem(val docId: String, val name: String, val isDir: Boolean, val modified: Long)

fun listChildren(ctx: Context, tree: Uri, docId: String): List<DocItem> {
    val out = ArrayList<DocItem>()
    val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
    val proj = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )
    try {
        ctx.contentResolver.query(uri, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out.add(
                    DocItem(
                        c.getString(0), c.getString(1) ?: "",
                        c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, c.getLong(3)
                    )
                )
            }
        }
    } catch (e: Exception) {
        Log.w("FRPRescate", "No se pudo listar $docId", e)
    }
    return out
}

fun docUri(tree: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)

// ───────────────────────── Rescate de audios / fotos / videos ─────────────────────────

object Grabber {
    private val thread = HandlerThread("frp-grabber").apply { start() }
    private val handler = Handler(thread.looper)
    private val token = Any()

    /** Revisa la carpeta de WhatsApp varias veces (los archivos tardan unos segundos en bajar). */
    fun schedule(ctx: Context) {
        val app = ctx.applicationContext
        handler.removeCallbacksAndMessages(token)
        for (d in longArrayOf(2_500, 7_000, 15_000, 35_000, 70_000)) {
            handler.postAtTime({ scanAll(app) }, token, android.os.SystemClock.uptimeMillis() + d)
        }
    }

    private var lastTick = 0L

    /** Revisión liviana (estados) como máximo cada 3 minutos. */
    fun tick(ctx: Context) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastTick < 180_000) return
        lastTick = now
        val app = ctx.applicationContext
        handler.post { scanStatuses(app) }
    }

    /** Revisión inmediata de estados (al abrir la app). */
    fun statusesNow(ctx: Context, done: () -> Unit = {}) {
        val app = ctx.applicationContext
        lastTick = android.os.SystemClock.uptimeMillis()
        handler.post { scanStatuses(app); done() }
    }

    private fun scanStatuses(ctx: Context) {
        try {
            var gone = 0
            for (pkg in listOf(WA, WB)) {
                if (!hasMediaAccess(ctx, pkg)) continue
                val tree = Uri.parse(Prefs.media(pkg) ?: continue)
                val rootId = DocumentsContract.getTreeDocumentId(tree)
                val dir = listChildren(ctx, tree, rootId).firstOrNull { it.isDir && it.name == ".Statuses" } ?: continue
                val files = listChildren(ctx, tree, dir.docId).filter { f ->
                    val l = f.name.lowercase()
                    !f.isDir && (l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp") || l.endsWith(".mp4"))
                }
                val out = File(Store.filesDir, "estados/$pkg").apply { mkdirs() }
                for (f in files) {
                    if (Store.stKnown(pkg, f.name)) continue
                    if (System.currentTimeMillis() - f.modified > 24L * 3600_000) continue
                    val dest = File(out, f.name)
                    try {
                        ctx.contentResolver.openInputStream(docUri(tree, f.docId))?.use { inp ->
                            dest.outputStream().use { inp.copyTo(it) }
                        }
                        if (dest.length() > 0) Store.stAdd(pkg, f.name, dest.absolutePath, f.name.lowercase().endsWith(".mp4"), f.modified)
                    } catch (e: Exception) {
                        dest.delete()
                    }
                }
                // Si la carpeta salió vacía por un error de lectura, no marcar nada como borrado
                if (files.isNotEmpty()) gone += Store.stSync(pkg, files.map { it.name }.toSet())
            }
            if (gone > 0) {
                Store.notify(ctx, "borrados", "Borraron $gone ${if (gone == 1) "estado" else "estados"}", "Míralos en Estados › Borrados")
            }
            Store.bump()
        } catch (e: Exception) {
            Log.e("FRPRescate", "Error revisando estados", e)
        }
    }

    private fun scanAll(ctx: Context) {
        try {
            scanStatuses(ctx)
            var found = false
            for (pkg in listOf(WA, WB)) if (hasMediaAccess(ctx, pkg)) found = scanPkg(ctx, pkg) || found
            Store.relinkOrphans()
            Store.cleanupMedia()
            if (found) Store.bump()
        } catch (e: Exception) {
            Log.e("FRPRescate", "Error rescatando multimedia", e)
        }
    }

    private fun kindForFolder(name: String): Int? {
        val l = name.lowercase()
        return when {
            l.contains("voice notes") -> K_AUD
            l.contains("audio") -> K_AUD
            l.contains("images") -> K_IMG
            l.contains("video") -> K_VID
            else -> null
        }
    }

    private fun scanPkg(ctx: Context, pkg: String): Boolean {
        val tree = Uri.parse(Prefs.media(pkg) ?: return false)
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val since = System.currentTimeMillis() - 4 * 60_000
        var found = false
        val dir = File(Store.filesDir, "rescate/$pkg").apply { mkdirs() }

        for (folder in listChildren(ctx, tree, rootId)) {
            if (!folder.isDir || folder.name.startsWith(".")) continue
            val kind = kindForFolder(folder.name) ?: continue
            val kids = listChildren(ctx, tree, folder.docId)
            // Las notas de voz van en subcarpetas por semana: revisar las 2 más nuevas
            val files = ArrayList<DocItem>()
            files.addAll(kids.filter { !it.isDir })
            if (kind == K_AUD) {
                kids.filter { it.isDir && it.name.firstOrNull()?.isDigit() == true }
                    .sortedByDescending { it.name }.take(2)
                    .forEach { sub -> files.addAll(listChildren(ctx, tree, sub.docId).filter { !it.isDir }) }
            }
            for (f in files) {
                if (f.modified < since || f.name.startsWith(".")) continue
                if (Store.mediaKnown(pkg, f.name)) continue
                val dest = File(dir, f.name)
                try {
                    ctx.contentResolver.openInputStream(docUri(tree, f.docId))?.use { inp ->
                        dest.outputStream().use { inp.copyTo(it) }
                    }
                    if (dest.length() > 0) {
                        Store.addMedia(pkg, f.name, kind, dest.absolutePath, f.modified)
                        found = true
                    }
                } catch (e: Exception) {
                    dest.delete()
                }
            }
        }
        return found
    }
}

// ───────────────────────── Miniaturas y guardar en galería ─────────────────────────

fun loadThumb(ctx: Context, uri: Uri, video: Boolean, max: Int = 360): ImageBitmap? = try {
    if (video) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, uri)
            r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, max, max * 16 / 9)?.asImageBitmap()
        } finally {
            r.release()
        }
    } else {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (opts.outWidth / (sample * 2) >= max && opts.outHeight / (sample * 2) >= max) sample *= 2
        val o2 = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }?.asImageBitmap()
    }
} catch (e: Exception) {
    null
}

fun saveToGallery(ctx: Context, uri: Uri, name: String, kind: Int): Boolean = try {
    val l = name.lowercase()
    val mime = when {
        kind == K_VID -> "video/mp4"
        kind == K_AUD -> "audio/ogg"
        l.endsWith(".png") -> "image/png"
        l.endsWith(".webp") -> "image/webp"
        else -> "image/jpeg"
    }
    val folder = when (kind) {
        K_VID -> Environment.DIRECTORY_MOVIES
        K_AUD -> Environment.DIRECTORY_MUSIC
        else -> Environment.DIRECTORY_PICTURES
    } + "/FRP Rescate"
    val cv = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "FRP_$name")
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
    }
    val col = when (kind) {
        K_VID -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        K_AUD -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }
    val out = ctx.contentResolver.insert(col, cv)
    if (out == null) false else {
        ctx.contentResolver.openOutputStream(out)?.use { o ->
            ctx.contentResolver.openInputStream(uri)?.use { it.copyTo(o) }
        }
        true
    }
} catch (e: Exception) {
    false
}

// ───────────────────────── Visor a pantalla completa ─────────────────────────

data class ViewItem(val uri: Uri, val kind: Int, val title: String, val name: String)

val LocalViewer = staticCompositionLocalOf<(ViewItem) -> Unit> { {} }

@Composable
fun Viewer(item: ViewItem, onClose: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler { onClose() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when (item.kind) {
            K_VID -> AndroidView(
                factory = { c ->
                    VideoView(c).apply {
                        val mc = MediaController(c)
                        mc.setAnchorView(this)
                        setMediaController(mc)
                        setVideoURI(item.uri)
                        setOnPreparedListener { mp -> mp.isLooping = true; start() }
                    }
                },
                onRelease = { it.stopPlayback() },
                modifier = Modifier.align(Alignment.Center).fillMaxWidth()
            )
            K_AUD -> Box(Modifier.align(Alignment.Center).padding(24.dp)) { AudioBar(item.uri) }
            else -> {
                val bmp by produceState<ImageBitmap?>(null, item.uri) {
                    value = withContext(Dispatchers.IO) { loadThumb(ctx, item.uri, false, 1600) }
                }
                bmp?.let {
                    Image(it, item.title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(16.dp).align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(Color(0x99000000)).clickable { onClose() },
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Close, "Cerrar", tint = C.Txt) }
            Text(item.title, color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Box(
                Modifier.clip(RoundedCornerShape(14.dp)).background(C.Acc).clickable {
                    val ok = saveToGallery(ctx, item.uri, item.name, item.kind)
                    android.widget.Toast.makeText(
                        ctx, if (ok) "Guardado en tu galería" else "No se pudo guardar", android.widget.Toast.LENGTH_SHORT
                    ).show()
                }.padding(horizontal = 16.dp, vertical = 11.dp)
            ) { Text("↓ Guardar", color = C.Bg, fontWeight = FontWeight.Bold, fontSize = 14.sp) }
        }
    }
}

// ───────────────────────── Reproductor de audio ─────────────────────────

fun fmtDur(ms: Int): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun AudioBar(uri: Uri, tint: Color = C.Acc) {
    val ctx = LocalContext.current
    var playing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var duration by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    val player = remember(uri) { MediaPlayer() }
    LaunchedEffect(player) {
        try {
            withContext(Dispatchers.IO) {
                player.setDataSource(ctx, uri)
                player.prepare()
            }
            duration = player.duration
            ready = true
        } catch (e: Exception) {
            failed = true
        }
    }
    DisposableEffect(player) {
        player.setOnCompletionListener { playing = false; progress = 0f; it.seekTo(0) }
        onDispose { player.release() }
    }
    LaunchedEffect(playing) {
        while (playing) {
            if (duration > 0) progress = player.currentPosition.toFloat() / duration
            delay(150)
        }
    }
    Row(
        Modifier.width(260.dp).clip(RoundedCornerShape(22.dp)).background(C.Surf).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(tint).clickable(enabled = ready) {
                if (playing) {
                    player.pause(); playing = false
                } else {
                    player.start(); playing = true
                }
            },
            contentAlignment = Alignment.Center
        ) {
            if (playing) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.width(4.dp).height(14.dp).background(C.Bg))
                    Box(Modifier.width(4.dp).height(14.dp).background(C.Bg))
                }
            } else {
                Icon(Icons.Default.PlayArrow, "Reproducir", tint = C.Bg)
            }
        }
        Box(Modifier.weight(1f).height(4.dp).clip(CircleShape).background(C.Line)) {
            Box(Modifier.fillMaxWidth(progress).height(4.dp).background(tint))
        }
        Text(
            if (failed) "Error" else fmtDur(if (playing) (progress * duration).toInt() else duration),
            color = C.Mut, fontSize = 12.sp
        )
    }
}
