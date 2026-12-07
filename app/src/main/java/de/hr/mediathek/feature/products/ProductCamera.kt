package de.hr.mediathek.feature.products

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.TorchState
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.hr.mediathek.data.db.PhotoKind
import de.hr.mediathek.data.db.ProductPhotoEntity
import de.hr.mediathek.data.product.PhotoSlots
import de.hr.mediathek.data.product.ProductPhotoStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.sqrt

/** Eine Kamera des Geräts, wie sie CameraX meldet (Rück-, Front-, Ultraweit-, Tele- oder USB-Kamera). */
private data class LensOption(
    val id: String,
    val selector: CameraSelector,
    val label: String,
    val detail: String,
    val order: Int,
)

/**
 * Vollbild-Kamera für Produktfotos. Bleibt nach jedem Foto offen (Serienaufnahme):
 * Verpackung → Produktfotos, Trocken → Nass → Trocken … Bedienleiste links (Bedienung mit links).
 *
 * [onSave] übernimmt die Temp-Datei; der Rückruf meldet, ob das Speichern im Arbeitsordner geklappt hat.
 */
@Composable
fun ProductCameraDialog(
    initialKind: PhotoKind,
    photos: List<ProductPhotoEntity>,
    onSave: (PhotoKind, File, (Boolean) -> Unit) -> Unit,
    onClose: () -> Unit,
) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
            CameraPermissionGate(onClose) {
                ProductCamera(initialKind, photos, onSave, onClose)
            }
        }
    }
}

@Composable
private fun CameraPermissionGate(onClose: () -> Unit, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        asked = true
    }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    if (granted) {
        content()
        return
    }
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("📷", style = MaterialTheme.typography.displaySmall)
        Text(
            if (asked) "Ohne Kamera-Berechtigung kann die App keine Fotos aufnehmen." else "Die App braucht die Kamera-Berechtigung.",
            color = Color.White, textAlign = TextAlign.Center,
        )
        Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("Kamera erlauben") }
        if (asked) {
            OutlinedButton(onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }) { Text("App-Einstellungen öffnen", color = Color.White) }
        }
        TextButton(onClick = onClose) { Text("Schließen", color = Color.White) }
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun ProductCamera(
    initialKind: PhotoKind,
    photos: List<ProductPhotoEntity>,
    onSave: (PhotoKind, File, (Boolean) -> Unit) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val tempDir = remember { File(context.cacheDir, "kamera").apply { mkdirs() } }

    val controller = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(CameraController.IMAGE_CAPTURE)
            imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            isPinchToZoomEnabled = true
            isTapToFocusEnabled = true
        }
    }
    DisposableEffect(lifecycleOwner) {
        controller.bindToLifecycle(lifecycleOwner)
        onDispose { controller.unbind() }
    }

    var kind by remember { mutableStateOf(initialKind) }
    var lenses by remember { mutableStateOf<List<LensOption>>(emptyList()) }
    var lensId by remember { mutableStateOf<String?>(null) }
    var lensMenu by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf<ZoomState?>(null) }
    var torchOn by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var capturing by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<File?>(null) }
    var saving by remember { mutableStateOf(false) }
    var savedCount by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf<String?>(null) }
    val flash = remember { Animatable(0f) }
    val focus = remember { FocusRequester() }

    // Alte Reste früherer Sitzungen wegräumen (älter als eine Stunde), dann alle Kameras ermitteln.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            val limit = System.currentTimeMillis() - 60 * 60 * 1000L
            tempDir.listFiles()?.filter { it.lastModified() < limit }?.forEach { it.delete() }
        }
        lenses = loadLenses(context)
        if (lensId == null) lensId = lenses.firstOrNull()?.id
    }
    LaunchedEffect(lensId, lenses) {
        val lens = lenses.firstOrNull { it.id == lensId } ?: return@LaunchedEffect
        try {
            controller.cameraSelector = lens.selector
            controller.imageCaptureFlashMode = flashMode
        } catch (e: Exception) {
            message = "Diese Kamera lässt sich gerade nicht öffnen."
        }
        torchOn = false
        // Blitz-Info steht erst nach dem Binden bereit
        delay(400)
        hasFlash = controller.cameraInfo?.hasFlashUnit() == true
    }
    DisposableEffect(controller, lifecycleOwner) {
        val zoomObs = Observer<ZoomState> { zoom = it }
        val torchObs = Observer<Int> { torchOn = it == TorchState.ON }
        controller.zoomState.observe(lifecycleOwner, zoomObs)
        controller.torchState.observe(lifecycleOwner, torchObs)
        onDispose {
            controller.zoomState.removeObserver(zoomObs)
            controller.torchState.removeObserver(torchObs)
        }
    }
    LaunchedEffect(message) {
        if (message != null) {
            delay(3500)
            message = null
        }
    }
    LaunchedEffect(review) { runCatching { focus.requestFocus() } }

    fun capture() {
        if (capturing || review != null || saving) return
        capturing = true
        val file = File(tempDir, "aufnahme-${System.currentTimeMillis()}.jpg")
        scope.launch {
            flash.snapTo(0.8f)
            flash.animateTo(0f, tween(250))
        }
        controller.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    capturing = false
                    review = file
                }

                override fun onError(exception: ImageCaptureException) {
                    capturing = false
                    file.delete()
                    message = "Aufnahme fehlgeschlagen: ${exception.message ?: "unbekannter Fehler"}"
                }
            },
        )
    }

    fun keep() {
        val file = review ?: return
        val k = kind
        saving = true
        onSave(k, file) { ok ->
            saving = false
            if (ok) {
                review = null
                savedCount++
                message = "✓ ${PhotoSlots.label(k)} gespeichert"
                kind = PhotoSlots.next(k)
            } else {
                message = "Nicht gespeichert – Arbeitsordner (SD-Karte) nicht erreichbar"
            }
        }
    }

    fun discard() {
        review?.delete()
        review = null
    }

    fun close() {
        if (saving) return
        review?.delete()
        onClose()
    }

    Row(
        Modifier
            .fillMaxSize()
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                // Lautstärketasten lösen aus wie bei der System-Kamera
                val code = e.key.nativeKeyCode
                if (code == AndroidKeyEvent.KEYCODE_VOLUME_UP || code == AndroidKeyEvent.KEYCODE_VOLUME_DOWN || code == AndroidKeyEvent.KEYCODE_CAMERA) {
                    if (e.type == KeyEventType.KeyDown) {
                        if (review != null) keep() else capture()
                    }
                    true
                } else {
                    false
                }
            },
    ) {
        // ── Bedienleiste links ─────────────────────────────────────────────
        Column(
            Modifier.width(132.dp).fillMaxHeight().background(Color(0xCC14111F)).padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TextButton(onClick = ::close, enabled = !saving) { Text("✕ Fertig", color = Color.White) }
            if (savedCount > 0) Text("$savedCount gespeichert", color = Color(0xFFB8F2D8), style = MaterialTheme.typography.labelSmall)
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (review == null) {
                    RailLabel("Motiv")
                    for (k in listOf(PhotoKind.PACKAGE, PhotoKind.DETAIL, PhotoKind.WORN_DRY, PhotoKind.WORN_WET)) {
                        FilterChip(
                            selected = kind == k, onClick = { kind = k },
                            label = { Text(PhotoSlots.label(k), color = Color.White) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    RailLabel("Kamera")
                    Box {
                        val current = lenses.firstOrNull { it.id == lensId }
                        OutlinedButton(onClick = { lensMenu = true }, enabled = lenses.size > 1, modifier = Modifier.fillMaxWidth()) {
                            Text(current?.label ?: "…", color = Color.White, textAlign = TextAlign.Center)
                        }
                        DropdownMenu(expanded = lensMenu, onDismissRequest = { lensMenu = false }) {
                            for (l in lenses) {
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text((if (l.id == lensId) "● " else "") + l.label, fontWeight = FontWeight.SemiBold)
                                            if (l.detail.isNotEmpty()) Text(l.detail, style = MaterialTheme.typography.bodySmall)
                                        }
                                    },
                                    onClick = { lensMenu = false; lensId = l.id },
                                )
                            }
                        }
                    }
                    if (lenses.size > 1) {
                        Text("${lenses.size} Kameras", color = Color(0xFFCFC6E0), style = MaterialTheme.typography.labelSmall)
                    }

                    val z = zoom
                    val steps = zoomSteps(z)
                    if (steps.size > 1 && z != null) {
                        RailLabel("Zoom")
                        for (s in steps) {
                            FilterChip(
                                selected = abs(z.zoomRatio - s) < 0.05f,
                                onClick = { controller.setZoomRatio(s) },
                                label = { Text(zoomText(s), color = Color.White) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(zoomText(z.zoomRatio), color = Color(0xFFCFC6E0), style = MaterialTheme.typography.labelSmall)
                    }

                    if (hasFlash) {
                        RailLabel("Licht")
                        OutlinedButton(onClick = {
                            flashMode = when (flashMode) {
                                ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                else -> ImageCapture.FLASH_MODE_OFF
                            }
                            controller.imageCaptureFlashMode = flashMode
                        }, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                when (flashMode) {
                                    ImageCapture.FLASH_MODE_AUTO -> "⚡ Auto"
                                    ImageCapture.FLASH_MODE_ON -> "⚡ An"
                                    else -> "⚡ Aus"
                                },
                                color = Color.White,
                            )
                        }
                        OutlinedButton(onClick = { controller.enableTorch(!torchOn) }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (torchOn) "💡 Lampe an" else "💡 Lampe aus", color = Color.White)
                        }
                    }
                } else {
                    RailLabel("Foto prüfen")
                    Text(PhotoSlots.targetLabel(kind, photos), color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = ::discard, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
                        Text("↺ Nochmal", color = Color.White)
                    }
                }
            }
            // Auslöser bzw. Übernehmen – immer sichtbar unten links
            if (review == null) {
                Box(
                    Modifier
                        .padding(top = 8.dp)
                        .size(76.dp)
                        .clip(CircleShape)
                        .border(4.dp, Color.White, CircleShape)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(if (capturing) Color(0xFF8C82A8) else Color(0xFFF7C6D9))
                        .clickable(enabled = !capturing && lenses.isNotEmpty(), onClick = ::capture),
                    contentAlignment = Alignment.Center,
                ) {
                    if (capturing) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 3.dp)
                }
            } else {
                Button(onClick = ::keep, enabled = !saving, modifier = Modifier.fillMaxWidth().height(64.dp).padding(top = 8.dp)) {
                    if (saving) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text("✓ Behalten")
                }
            }
        }

        // ── Sucher bzw. Vorschau der Aufnahme ─────────────────────────────
        Box(Modifier.weight(1f).fillMaxHeight()) {
            val file = review
            if (file == null) {
                AndroidView(
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            // TextureView: verträgt sich mit dem Dialog-Fenster
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FIT_CENTER
                            this.controller = controller
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                val bmp by produceState<ImageBitmap?>(null, file) {
                    value = withContext(Dispatchers.IO) { ProductPhotoStore.decodeOriented(2048) { file.inputStream() }?.asImageBitmap() }
                }
                val b = bmp
                if (b != null) {
                    Image(b, "Aufnahme", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
            }
            if (flash.value > 0f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash.value)))

            // Ziel oben links, damit klar ist, wohin das nächste Foto wandert
            Text(
                PhotoSlots.targetLabel(kind, photos),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xB314111F))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
            message?.let {
                Text(
                    it,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xE614111F))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun RailLabel(text: String) {
    Text(
        text,
        color = Color(0xFFCFC6E0),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    )
}

/** Feste Zoomstufen im Bereich der Kamera; eine Stufe unter 1× schaltet bei Mehrfach-Kameras aufs Ultraweitwinkel. */
private fun zoomSteps(z: ZoomState?): List<Float> {
    if (z == null) return emptyList()
    val min = z.minZoomRatio
    val max = z.maxZoomRatio
    val out = mutableListOf<Float>()
    if (min < 0.95f) out += min
    for (s in listOf(1f, 2f, 3f, 5f, 10f)) if (s >= min - 0.01f && s <= max + 0.01f) out += s
    return out.distinct()
}

private fun zoomText(v: Float): String =
    if (abs(v - v.toInt()) < 0.05f) "${v.toInt()}×" else String.format(Locale.GERMANY, "%.1f×", v)

private suspend fun cameraProvider(context: Context): ProcessCameraProvider? = suspendCancellableCoroutine { cont ->
    val future = ProcessCameraProvider.getInstance(context)
    future.addListener({ cont.resume(runCatching { future.get() }.getOrNull()) }, ContextCompat.getMainExecutor(context))
}

/** Alle Kameras, die das Gerät für Apps freigibt, mit verständlichem Namen und Brennweite. */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private suspend fun loadLenses(context: Context): List<LensOption> {
    val provider = cameraProvider(context) ?: return emptyList()
    val manager = context.getSystemService(CameraManager::class.java)
    val raw = provider.availableCameraInfos.mapNotNull { info: CameraInfo ->
        runCatching {
            val id = Camera2CameraInfo.from(info).cameraId
            val ch = manager?.getCameraCharacteristics(id)
            val focal = ch?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()
            val sensor = ch?.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val eq = if (focal != null && sensor != null && sensor.width > 0f) {
                focal * 43.27f / sqrt(sensor.width * sensor.width + sensor.height * sensor.height)
            } else {
                null
            }
            val caps = ch?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            val multi = caps?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true
            val physical = if (multi) runCatching { ch?.physicalCameraIds?.size ?: 0 }.getOrDefault(0) else 0
            val (name, order) = when (info.lensFacing) {
                CameraSelector.LENS_FACING_FRONT -> "Frontkamera" to 30
                CameraSelector.LENS_FACING_EXTERNAL -> "USB-Kamera" to 40
                else -> when {
                    eq == null -> "Rückkamera" to 10
                    eq < 20f -> "Ultraweit" to 11
                    eq <= 40f -> "Hauptkamera" to 10
                    else -> "Tele" to 12
                }
            }
            val detail = buildList {
                if (eq != null) add("≈ ${eq.toInt()} mm")
                if (physical > 1) add("$physical Objektive per Zoom")
            }.joinToString(" · ")
            LensOption(id, info.cameraSelector, name, detail, order * 1000 + (eq?.toInt() ?: 0))
        }.getOrNull()
    }.sortedBy { it.order }
    // Gleichnamige Kameras durchnummerieren („Frontkamera 2“)
    val seen = HashMap<String, Int>()
    return raw.map { l ->
        val n = (seen[l.label] ?: 0) + 1
        seen[l.label] = n
        if (raw.count { it.label == l.label } > 1 && n > 1) l.copy(label = "${l.label} $n") else l
    }
}
