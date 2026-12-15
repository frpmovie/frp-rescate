package com.frp.rescate

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.UriMatcher
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

const val STICKER_AUTH = "com.frp.rescate.stickercontentprovider"

data class Pack(val id: String, val name: String, val files: List<String>, val ver: Int)

// ───────────────────────── Almacenamiento de packs ─────────────────────────

object Packs {
    fun dir(ctx: Context, id: String) = File(ctx.filesDir, "stickers/$id").apply { mkdirs() }

    fun all(): List<Pack> = try {
        val arr = JSONArray(Prefs.packsJson)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val f = o.getJSONArray("files")
            Pack(o.getString("id"), o.getString("name"), (0 until f.length()).map { f.getString(it) }, o.optInt("ver", 1))
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun save(list: List<Pack>) {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(JSONObject().put("id", p.id).put("name", p.name).put("files", JSONArray(p.files)).put("ver", p.ver))
        }
        Prefs.packsJson = arr.toString()
    }

    fun create(name: String): Pack {
        val p = Pack("frp_" + System.currentTimeMillis(), name.ifBlank { "Mis stickers" }.take(120), emptyList(), 1)
        save(all() + p)
        return p
    }

    fun get(id: String) = all().firstOrNull { it.id == id }

    fun addSticker(ctx: Context, id: String, webp: ByteArray): Boolean {
        val p = get(id) ?: return false
        if (p.files.size >= 30) return false
        val name = "s_${System.currentTimeMillis()}.webp"
        File(dir(ctx, id), name).writeBytes(webp)
        val np = p.copy(files = p.files + name, ver = p.ver + 1)
        save(all().map { if (it.id == id) np else it })
        makeTray(ctx, np)
        return true
    }

    fun removeSticker(ctx: Context, id: String, file: String) {
        val p = get(id) ?: return
        File(dir(ctx, id), file).delete()
        val np = p.copy(files = p.files - file, ver = p.ver + 1)
        save(all().map { if (it.id == id) np else it })
        makeTray(ctx, np)
    }

    fun deletePack(ctx: Context, id: String) {
        dir(ctx, id).deleteRecursively()
        save(all().filter { it.id != id })
    }

    /** Ícono de la bandeja: 96×96 PNG, sacado del primer sticker. */
    private fun makeTray(ctx: Context, p: Pack) {
        val first = p.files.firstOrNull() ?: return
        val bmp = BitmapFactory.decodeFile(File(dir(ctx, p.id), first).absolutePath) ?: return
        val tray = Bitmap.createScaledBitmap(bmp, 96, 96, true)
        File(dir(ctx, p.id), "tray.png").outputStream().use { tray.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun addToWhatsApp(ctx: Context, p: Pack, pkg: String) {
        val i = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").apply {
            putExtra("sticker_pack_id", p.id)
            putExtra("sticker_pack_authority", STICKER_AUTH)
            putExtra("sticker_pack_name", p.name)
            setPackage(pkg)
        }
        try {
            ctx.startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(ctx, "No se encontró ${appName(pkg)}", Toast.LENGTH_SHORT).show()
        }
    }
}

// ───────────────────────── Proveedor que lee WhatsApp ─────────────────────────

class StickerProvider : ContentProvider() {
    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(STICKER_AUTH, "metadata", 1)
        addURI(STICKER_AUTH, "metadata/*", 2)
        addURI(STICKER_AUTH, "stickers/*", 3)
        addURI(STICKER_AUTH, "stickers_asset/*/*", 4)
    }

    override fun onCreate(): Boolean {
        context?.let { Store.init(it) }
        return true
    }

    private val packCols = arrayOf(
        "sticker_pack_identifier", "sticker_pack_name", "sticker_pack_publisher", "sticker_pack_icon",
        "android_play_store_link", "ios_app_download_link", "sticker_pack_publisher_email",
        "sticker_pack_publisher_website", "sticker_pack_privacy_policy_website",
        "sticker_pack_license_agreement_website", "image_data_version", "whatsapp_will_not_cache_stickers",
        "animated_sticker_pack"
    )

    private fun packRow(c: MatrixCursor, p: Pack) {
        c.addRow(arrayOf<Any>(p.id, p.name, "FRP Rescate", "tray.png", "", "", "", "", "", "", p.ver.toString(), 0, 0))
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? {
        val ctx = context ?: return null
        Store.init(ctx)
        return when (matcher.match(uri)) {
            1 -> MatrixCursor(packCols).also { c -> Packs.all().filter { it.files.size >= 3 }.forEach { packRow(c, it) } }
            2 -> MatrixCursor(packCols).also { c -> Packs.get(uri.lastPathSegment ?: "")?.let { packRow(c, it) } }
            3 -> MatrixCursor(arrayOf("sticker_file_name", "sticker_emoji", "sticker_accessibility_text")).also { c ->
                Packs.get(uri.lastPathSegment ?: "")?.files?.forEach { c.addRow(arrayOf<Any>(it, "😀", "Sticker")) }
            }
            else -> null
        }
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        val ctx = context ?: return null
        if (matcher.match(uri) != 4) return null
        val seg = uri.pathSegments
        val id = seg[seg.size - 2]
        val name = seg[seg.size - 1]
        if (name.contains("/") || name.contains("..") || id.contains("..")) return null
        val f = File(Packs.dir(ctx, id), name)
        if (!f.exists()) return null
        return AssetFileDescriptor(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun getType(uri: Uri): String? = when (matcher.match(uri)) {
        1 -> "vnd.android.cursor.dir/vnd.$STICKER_AUTH.metadata"
        2 -> "vnd.android.cursor.item/vnd.$STICKER_AUTH.metadata"
        3 -> "vnd.android.cursor.dir/vnd.$STICKER_AUTH.stickers"
        4 -> if (uri.lastPathSegment?.endsWith(".png") == true) "image/png" else "image/webp"
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

// ───────────────────────── Fabricar el sticker ─────────────────────────

data class StickerOpts(val removeBg: Boolean, val border: Boolean, val round: Boolean, val text: String)

fun decodeScaled(ctx: Context, uri: Uri, max: Int = 1024): Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
    var s = 1
    while (o.outWidth / (s * 2) >= max || o.outHeight / (s * 2) >= max) s *= 2
    val o2 = BitmapFactory.Options().apply { inSampleSize = s }
    return ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o2) }
}

/** Quita el fondo con ML Kit (en el celular, sin internet una vez bajado el modelo). */
suspend fun removeBackground(src: Bitmap): Bitmap? = suspendCancellableCoroutine { cont ->
    try {
        val seg = SubjectSegmentation.getClient(SubjectSegmenterOptions.Builder().enableForegroundBitmap().build())
        seg.process(InputImage.fromBitmap(src, 0))
            .addOnSuccessListener { r -> if (cont.isActive) cont.resume(r.foregroundBitmap) }
            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
    } catch (e: Exception) {
        if (cont.isActive) cont.resume(null)
    }
}

/** Recorta al contenido visible (para fotos sin fondo). */
fun trimAlpha(b: Bitmap): Bitmap {
    val w = b.width
    val h = b.height
    val px = IntArray(w * h)
    b.getPixels(px, 0, w, 0, 0, w, h)
    var l = w; var t = h; var r = -1; var bo = -1
    for (y in 0 until h) for (x in 0 until w) {
        if ((px[y * w + x] ushr 24) > 20) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > bo) bo = y
        }
    }
    if (r < 0) return b
    return Bitmap.createBitmap(b, l, t, r - l + 1, bo - t + 1)
}

fun composeSticker(subject: Bitmap, cutout: Boolean, o: StickerOpts): Bitmap {
    val out = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val margin = if (o.border) 28f else 12f
    val textSpace = if (o.text.isNotBlank()) 0.18f else 0f
    val box = RectF(margin, margin, 512 - margin, 512 - margin - 512 * textSpace * 0.6f)

    // Encajar la imagen (cuadrado recortado si tiene fondo, completa si es recorte)
    val img = if (cutout) subject else {
        val s = min(subject.width, subject.height)
        Bitmap.createBitmap(subject, (subject.width - s) / 2, (subject.height - s) / 2, s, s)
    }
    val scale = min(box.width() / img.width, box.height() / img.height)
    val dw = img.width * scale
    val dh = img.height * scale
    val dst = RectF(box.centerX() - dw / 2, box.centerY() - dh / 2, box.centerX() + dw / 2, box.centerY() + dh / 2)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    if (cutout) {
        if (o.border) {
            // Silueta blanca alrededor del recorte
            val white = Paint(paint).apply { colorFilter = PorterDuffColorFilter(AColor.WHITE, PorterDuff.Mode.SRC_IN) }
            val rad = 12f
            for (i in 0 until 24) {
                val a = Math.PI * 2 * i / 24
                val off = RectF(dst).apply { offset((cos(a) * rad).toFloat(), (sin(a) * rad).toFloat()) }
                c.drawBitmap(img, null, off, white)
            }
        }
        c.drawBitmap(img, null, dst, paint)
    } else {
        val radius = if (o.round) dst.width() * 0.18f else 0f
        if (o.border) {
            val b = RectF(dst).apply { inset(-12f, -12f) }
            c.drawRoundRect(b, radius + 12f, radius + 12f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AColor.WHITE })
        }
        c.save()
        c.clipPath(Path().apply { addRoundRect(dst, radius, radius, Path.Direction.CW) })
        c.drawBitmap(img, null, dst, paint)
        c.restore()
    }

    if (o.text.isNotBlank()) {
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = 64f
        }
        while (tp.measureText(o.text) > 480 && tp.textSize > 26f) tp.textSize -= 2f
        val y = 512f - 30f
        tp.style = Paint.Style.STROKE; tp.strokeWidth = tp.textSize / 6f; tp.color = AColor.BLACK
        tp.strokeJoin = Paint.Join.ROUND
        c.drawText(o.text, 256f, y, tp)
        tp.style = Paint.Style.FILL; tp.color = AColor.WHITE
        c.drawText(o.text, 256f, y, tp)
    }
    return out
}

/** WebP de 512×512 que pese menos de 100 KB (requisito de WhatsApp). */
@Suppress("DEPRECATION")
fun toWebp(b: Bitmap): ByteArray {
    val fmt = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
    var q = 90
    while (true) {
        val bos = ByteArrayOutputStream()
        b.compress(fmt, q, bos)
        if (bos.size() < 100 * 1024 || q <= 20) return bos.toByteArray()
        q -= 10
    }
}

// ───────────────────────── Pantalla ─────────────────────────

@Composable
fun StickersScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var packs by remember { mutableStateOf(Packs.all()) }
    var current by remember { mutableStateOf(packs.firstOrNull()?.id) }
    var srcUri by remember { mutableStateOf<Uri?>(null) }
    var removeBg by remember { mutableStateOf(true) }
    var border by remember { mutableStateOf(true) }
    var round by remember { mutableStateOf(true) }
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var newPack by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<String?>(null) }
    var cache by remember { mutableStateOf<Pair<Uri, Bitmap?>?>(null) } // foto ya sin fondo

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { srcUri = uri; cache = null }
    }
    fun refresh() { packs = Packs.all() }

    // Re-dibujar la vista previa cuando cambia algo
    LaunchedEffect(srcUri, removeBg, border, round, text) {
        val uri = srcUri ?: return@LaunchedEffect
        busy = true
        preview = withContext(Dispatchers.Default) {
            val src = decodeScaled(ctx, uri) ?: return@withContext null
            var cut: Bitmap? = null
            if (removeBg) {
                cut = if (cache?.first == uri) cache?.second else removeBackground(src)?.let { trimAlpha(it) }
                    .also { cache = uri to it }
            }
            composeSticker(cut ?: src, cut != null, StickerOpts(removeBg, border, round, text))
        }
        if (removeBg && cache?.second == null) {
            Toast.makeText(ctx, "No se pudo quitar el fondo (la primera vez baja un modelo, intenta de nuevo en un momento)", Toast.LENGTH_LONG).show()
        }
        busy = false
    }

    val pack = packs.firstOrNull { it.id == current }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Kicker("Hechos por ti, sin anuncios")
                    BigTitle("Stickers")
                }
                ActionButton("+ Pack", filled = false) { newPack = true }
            }
        }
        // Editor
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(C.Surf)
                    .border(1.dp, C.Line, RoundedCornerShape(22.dp)).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    Modifier.size(220.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF1C1F25))
                        .clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    contentAlignment = Alignment.Center
                ) {
                    val p = preview
                    if (p != null && srcUri != null) {
                        Image(p.asImageBitmap(), "Vista previa", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    } else {
                        Text("Toca para elegir una foto", color = C.Mut, fontSize = 14.sp)
                    }
                    if (busy) {
                        Box(Modifier.fillMaxSize().background(Color(0x990A0B0E)), contentAlignment = Alignment.Center) {
                            Text("Procesando…", color = C.Txt, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ToolChip("✂", "Sin fondo", removeBg, Modifier.weight(1f)) { removeBg = !removeBg }
                    ToolChip("◯", "Borde", border, Modifier.weight(1f)) { border = !border }
                    ToolChip("▢", "Redondo", round, Modifier.weight(1f)) { round = !round }
                }
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Bg)
                        .border(1.dp, C.Line, RoundedCornerShape(12.dp)).padding(12.dp)
                ) {
                    if (text.isEmpty()) Text("Texto del sticker (opcional)", color = C.Mut, fontSize = 14.sp)
                    BasicTextField(
                        value = text, onValueChange = { text = it.take(40) }, singleLine = true,
                        textStyle = TextStyle(color = C.Txt, fontSize = 15.sp), cursorBrush = SolidColor(C.Acc),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    ActionButton("Otra foto", filled = false, modifier = Modifier.weight(1f)) {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    ActionButton("Agregar al pack", filled = true, modifier = Modifier.weight(1f)) {
                        val bmp = preview
                        when {
                            bmp == null || srcUri == null -> Toast.makeText(ctx, "Primero elige una foto", Toast.LENGTH_SHORT).show()
                            busy -> {}
                            else -> scope.launch {
                                val id = current ?: Packs.create("Mis stickers").id.also { current = it }
                                val ok = withContext(Dispatchers.IO) { Packs.addSticker(ctx, id, toWebp(bmp)) }
                                Toast.makeText(ctx, if (ok) "Agregado" else "El pack ya tiene 30 stickers", Toast.LENGTH_SHORT).show()
                                refresh()
                                srcUri = null; preview = null; text = ""
                            }
                        }
                    }
                }
            }
        }
        // Packs
        if (packs.isNotEmpty()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    packs.take(4).forEach { p ->
                        val sel = p.id == current
                        Text(
                            p.name, color = if (sel) C.Bg else C.Txt, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier.clip(RoundedCornerShape(999.dp)).background(if (sel) C.Txt else Color.Transparent)
                                .border(1.dp, if (sel) C.Txt else C.Line, RoundedCornerShape(999.dp))
                                .clickable { current = p.id }.padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }
        if (pack != null) {
            item {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(C.Card)
                        .border(1.dp, Color(0xFF1F2229), RoundedCornerShape(20.dp)).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Pack «${pack.name}»", color = C.Txt, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text("${pack.files.size} de 30", color = C.Mut, fontSize = 12.sp)
                    }
                    if (pack.files.isEmpty()) {
                        Text("Aún no tiene stickers. Necesita mínimo 3 para añadirlo a WhatsApp.", color = C.Mut, fontSize = 13.sp)
                    }
                    pack.files.chunked(5).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { f ->
                                val bmp by produceState<ImageBitmap?>(null, pack.id, f) {
                                    value = withContext(Dispatchers.IO) {
                                        BitmapFactory.decodeFile(File(Packs.dir(ctx, pack.id), f).absolutePath)?.asImageBitmap()
                                    }
                                }
                                Box(
                                    Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1C1F25))
                                        .clickable { toDelete = f }
                                ) { bmp?.let { Image(it, null, modifier = Modifier.fillMaxSize()) } }
                            }
                            repeat(5 - row.size) { Box(Modifier.weight(1f)) }
                        }
                    }
                    if (pack.files.isNotEmpty()) Text("Toca un sticker para quitarlo.", color = C.Mut, fontSize = 12.sp)
                    val ready = pack.files.size >= 3
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(WA, WB).forEach { pkg ->
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                                    .background(if (ready) C.Ok else C.Line)
                                    .clickable {
                                        if (ready) Packs.addToWhatsApp(ctx, pack, pkg)
                                        else Toast.makeText(ctx, "Agrega mínimo 3 stickers", Toast.LENGTH_SHORT).show()
                                    }.padding(vertical = 13.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    if (pkg == WA) "Añadir a WhatsApp" else "A Business",
                                    color = C.Bg, fontWeight = FontWeight.Bold, fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (newPack) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newPack = false },
            containerColor = C.Surf,
            title = { Text("Nuevo pack", color = C.Txt) },
            text = {
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(C.Bg).padding(12.dp)) {
                    if (name.isEmpty()) Text("Nombre del pack", color = C.Mut)
                    BasicTextField(
                        value = name, onValueChange = { name = it.take(60) }, singleLine = true,
                        textStyle = TextStyle(color = C.Txt, fontSize = 15.sp), cursorBrush = SolidColor(C.Acc),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { current = Packs.create(name).id; refresh(); newPack = false }) { Text("Crear", color = C.Acc) }
            },
            dismissButton = { TextButton(onClick = { newPack = false }) { Text("Cancelar", color = C.Mut) } }
        )
    }
    toDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            containerColor = C.Surf,
            title = { Text("¿Quitar este sticker?", color = C.Txt) },
            confirmButton = {
                TextButton(onClick = { current?.let { Packs.removeSticker(ctx, it, f) }; refresh(); toDelete = null }) {
                    Text("Quitar", color = C.Acc)
                }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancelar", color = C.Mut) } }
        )
    }
}

@Composable
fun ToolChip(icon: String, label: String, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(56.dp).clip(RoundedCornerShape(14.dp))
            .background(if (on) Color(0x1FFF3D5A) else C.Bg)
            .border(1.5.dp, if (on) C.Acc else C.Line, RoundedCornerShape(14.dp))
            .clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(icon, color = if (on) C.Acc else C.Txt, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Text(label, color = if (on) C.Acc else C.Txt, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

