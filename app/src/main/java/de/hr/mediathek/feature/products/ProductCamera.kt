package de.hr.mediathek.feature.products

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.ColorDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewGroup
import android.view.WindowManager
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.RotationProvider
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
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
import java.util.concurrent.TimeUnit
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

/** Hält die aktuell gebundenen CameraX-Objekte für Gesten und Auslöser (außerhalb von Compose-State). */
private class CameraHolder {
    var camera: Camera? = null
    var capture: ImageCapture? = null
}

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
        // Dialogfenster exakt bildschirmgroß machen: sonst wird es unter die Statusleiste geschoben,
        // behält aber die volle Höhe – der Auslöser rutscht dann unten aus dem Bild.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.let { w ->
                WindowCompat.setDecorFitsSystemWindows(w, false)
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                w.attributes = w.attributes.apply {
                    fitInsetsTypes = 0
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                w.setBackgroundDrawable(ColorDrawable(android.graphics.Color.BLACK))
            }
        }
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

private val RailBg = Color(0xE614111F)
private val Accent = Color(0xFFF7C6D9)
private val AccentDark = Color(0xFF3B2A4A)
private val Muted = Color(0xFFCFC6E0)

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
    val holder = remember { CameraHolder() }

    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var kind by remember { mutableStateOf(initialKind) }
    var lenses by remember { mutableStateOf<List<LensOption>>(emptyList()) }
    var lensId by remember { mutableStateOf<String?>(null) }
    var bindKey by remember { mutableIntStateOf(0) }
    var pendingZoom by remember { mutableStateOf<Float?>(null) }
    var lensMenu by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf<ZoomState?>(null) }
    var torchOn by remember { mutableStateOf(false) }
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
        provider = cameraProvider(context)
        lenses = provider?.let { loadLenses(context, it) }.orEmpty()
        if (lensId == null) lensId = lenses.firstOrNull()?.id
        if (lenses.isEmpty()) message = "Keine Kamera gefunden."
    }

    // Binden (und Neu-Binden): bei Kamerawechsel und wenn ein Objektivwechsel erzwungen werden muss.
    LaunchedEffect(provider, previewView, lensId, bindKey) {
        val p = provider ?: return@LaunchedEffect
        val pv = previewView ?: return@LaunchedEffect
        val lens = lenses.firstOrNull { it.id == lensId } ?: return@LaunchedEffect
        try {
            p.unbindAll()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(flashMode)
                .build()
            capture.targetRotation = pv.display?.rotation ?: capture.targetRotation
            val cam = p.bindToLifecycle(lifecycleOwner, lens.selector, preview, capture)
            holder.camera = cam
            holder.capture = capture
            camera = cam
            // Rückfall, falls das Gerät beim Neu-Binden nicht sichtbar schließt/öffnet
            val pz = pendingZoom
            if (pz != null) {
                delay(1200)
                if (pendingZoom == pz) {
                    cam.cameraControl.setZoomRatio(pz)
                    pendingZoom = null
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            holder.camera = null
            holder.capture = null
            camera = null
            message = "Diese Kamera lässt sich gerade nicht öffnen."
        }
    }

    // Zoom-, Licht- und Kamerazustand beobachten; ausstehenden Zoom setzen, sobald die Kamera neu offen ist.
    DisposableEffect(camera, lifecycleOwner) {
        val cam = camera
        if (cam == null) {
            onDispose { }
        } else {
            var reopened = false
            val zoomObs = Observer<ZoomState> { zoom = it }
            val torchObs = Observer<Int> { torchOn = it == TorchState.ON }
            val stateObs = Observer<CameraState> { st ->
                if (st.type != CameraState.Type.OPEN) {
                    reopened = true
                } else if (reopened) {
                    pendingZoom?.let { z ->
                        scope.launch {
                            delay(150)
                            cam.cameraControl.setZoomRatio(z)
                            pendingZoom = null
                        }
                    }
                }
            }
            cam.cameraInfo.zoomState.observe(lifecycleOwner, zoomObs)
            cam.cameraInfo.torchState.observe(lifecycleOwner, torchObs)
            cam.cameraInfo.cameraState.observe(lifecycleOwner, stateObs)
            onDispose {
                cam.cameraInfo.zoomState.removeObserver(zoomObs)
                cam.cameraInfo.torchState.removeObserver(torchObs)
                cam.cameraInfo.cameraState.removeObserver(stateObs)
            }
        }
    }

    // Fotos richtig herum speichern, egal wie das Gerät gehalten wird
    DisposableEffect(Unit) {
        val rotation = RotationProvider(context)
        val listener = RotationProvider.Listener { r -> holder.capture?.targetRotation = r }
        rotation.addListener(ContextCompat.getMainExecutor(context), listener)
        onDispose {
            rotation.removeListener(listener)
            provider?.unbindAll()
        }
    }

    LaunchedEffect(message) {
        if (message != null) {
            delay(3500)
            message = null
        }
    }
    LaunchedEffect(review) { runCatching { focus.requestFocus() } }

    /**
     * Zoomstufe wählen. Viele Geräte schalten bei < 1× aufs Ultraweitwinkel, aber beim Zurückzoomen
     * nicht wieder aufs Hauptobjektiv (es wird nur digital vergrößert). Darum wird beim Verlassen
     * von < 1× und beim Herauszoomen die Kamera neu gestartet: sie beginnt dann sicher beim
     * Hauptobjektiv und wechselt beim Hineinzoomen selbst auf das Tele.
     */
    fun selectZoom(target: Float) {
        val cam = camera ?: return
        val current = zoom?.zoomRatio ?: 1f
        val leaveUltraWide = current < 0.95f && target >= 0.95f
        val zoomOut = target >= 0.95f && target < current - 0.05f
        if (leaveUltraWide || zoomOut) {
            pendingZoom = target
            bindKey++
        } else {
            cam.cameraControl.setZoomRatio(target)
        }
    }

    fun capture() {
        val cap = holder.capture
        if (capturing || review != null || saving || cap == null) return
        capturing = true
        val file = File(tempDir, "aufnahme-${System.currentTimeMillis()}.jpg")
        scope.launch {
            flash.snapTo(0.8f)
            flash.animateTo(0f, tween(250))
        }
        cap.takePicture(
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
        // ── Bedienleiste links (kompakt, Auslöser immer sichtbar unten) ──────
        Column(
            Modifier.width(128.dp).fillMaxHeight().background(RailBg).padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                RailIcon(Icons.Filled.Close, "Kamera schließen", enabled = !saving, onClick = ::close)
                Spacer(Modifier.weight(1f))
                if (savedCount > 0) Text("$savedCount ✓", color = Color(0xFFB8F2D8), style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (review == null) {
                    RailLabel("Motiv")
                    for (k in listOf(PhotoKind.PACKAGE, PhotoKind.DETAIL, PhotoKind.WORN_DRY, PhotoKind.WORN_WET)) {
                        RailChip(PhotoSlots.label(k), selected = kind == k, modifier = Modifier.fillMaxWidth()) { kind = k }
                    }

                    if (lenses.size > 1) {
                        RailLabel("Kamera (${lenses.size})")
                        Box {
                            val current = lenses.firstOrNull { it.id == lensId }
                            RailChip(current?.label ?: "…", selected = false, modifier = Modifier.fillMaxWidth(), icon = Icons.Filled.Cameraswitch) { lensMenu = true }
                            DropdownMenu(expanded = lensMenu, onDismissRequest = { lensMenu = false }) {
                                for (l in lenses) {
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text((if (l.id == lensId) "● " else "") + l.label, fontWeight = FontWeight.SemiBold)
                                                if (l.detail.isNotEmpty()) Text(l.detail, style = MaterialTheme.typography.bodySmall)
                                            }
                                        },
                                        onClick = {
                                            lensMenu = false
                                            if (l.id != lensId) {
                                                pendingZoom = null
                                                lensId = l.id
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    val z = zoom
                    val steps = zoomSteps(z)
                    if (steps.size > 1 && z != null) {
                        val shown = pendingZoom ?: z.zoomRatio
                        RailLabel(if (steps.none { abs(shown - it) < 0.05f }) "Zoom ${zoomText(shown)}" else "Zoom")
                        for (pair in steps.chunked(2)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (s in pair) {
                                    RailChip(zoomText(s), selected = abs(shown - s) < 0.05f, modifier = Modifier.weight(1f)) { selectZoom(s) }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }

                    if (camera?.cameraInfo?.hasFlashUnit() == true) {
                        RailLabel("Licht")
                        Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                            RailIcon(
                                when (flashMode) {
                                    ImageCapture.FLASH_MODE_AUTO -> Icons.Filled.FlashAuto
                                    ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn
                                    else -> Icons.Filled.FlashOff
                                },
                                "Blitz",
                                selected = flashMode != ImageCapture.FLASH_MODE_OFF,
                            ) {
                                flashMode = when (flashMode) {
                                    ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_AUTO
                                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                                    else -> ImageCapture.FLASH_MODE_OFF
                                }
                                holder.capture?.flashMode = flashMode
                            }
                            RailIcon(
                                if (torchOn) Icons.Filled.FlashlightOn else Icons.Filled.FlashlightOff,
                                "Lampe",
                                selected = torchOn,
                            ) { camera?.cameraControl?.enableTorch(!torchOn) }
                        }
                    }
                } else {
                    RailLabel("Foto prüfen")
                    Text(PhotoSlots.targetLabel(kind, photos), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                }
            }

            // Auslöser bzw. Behalten/Nochmal – feste Position unten, nie wegscrollbar
            Spacer(Modifier.height(6.dp))
            if (review == null) {
                Box(
                    Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .border(4.dp, Color.White, CircleShape)
                        .padding(7.dp)
                        .clip(CircleShape)
                        .background(if (capturing) Color(0xFF8C82A8) else Accent)
                        .clickable(enabled = !capturing && camera != null, onClick = ::capture),
                    contentAlignment = Alignment.Center,
                ) {
                    if (capturing) CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 3.dp)
                }
            } else {
                Row(horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RailIcon(Icons.Filled.Replay, "Nochmal", enabled = !saving, onClick = ::discard)
                    Box(
                        Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Accent)
                            .clickable(enabled = !saving, onClick = ::keep),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (saving) {
                            CircularProgressIndicator(Modifier.size(24.dp), color = AccentDark, strokeWidth = 3.dp)
                        } else {
                            Icon(Icons.Filled.Check, "Behalten", tint = AccentDark, modifier = Modifier.size(36.dp))
                        }
                    }
                }
            }
        }

        // ── Sucher bzw. Vorschau der Aufnahme ─────────────────────────────
        Box(Modifier.weight(1f).fillMaxHeight()) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        // TextureView: verträgt sich mit dem Dialog-Fenster
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FIT_CENTER
                        val scale = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                            override fun onScale(d: ScaleGestureDetector): Boolean {
                                val cam = holder.camera ?: return true
                                val cur = cam.cameraInfo.zoomState.value?.zoomRatio ?: 1f
                                cam.cameraControl.setZoomRatio(cur * d.scaleFactor)
                                return true
                            }
                        })
                        val tap = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
                            override fun onSingleTapUp(e: MotionEvent): Boolean {
                                val cam = holder.camera ?: return false
                                val point = meteringPointFactory.createPoint(e.x, e.y)
                                cam.cameraControl.startFocusAndMetering(
                                    FocusMeteringAction.Builder(point).setAutoCancelDuration(3, TimeUnit.SECONDS).build(),
                                )
                                return true
                            }
                        })
                        setOnTouchListener { _, ev ->
                            scale.onTouchEvent(ev)
                            if (!scale.isInProgress) tap.onTouchEvent(ev)
                            true
                        }
                        previewView = this
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            val file = review
            if (file != null) {
                val bmp by produceState<ImageBitmap?>(null, file) {
                    value = withContext(Dispatchers.IO) { ProductPhotoStore.decodeOriented(2048) { file.inputStream() }?.asImageBitmap() }
                }
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    val b = bmp
                    if (b != null) {
                        Image(b, "Aufnahme", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    } else {
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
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
        color = Muted,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    )
}

/** Flacher, einzeiliger Schalter für die schmale Leiste (bricht auch bei großer Systemschrift nicht um). */
@Composable
private fun RailChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) Accent else Color.Transparent)
            .border(1.dp, if (selected) Accent else Muted.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) Icon(icon, null, tint = if (selected) AccentDark else Color.White, modifier = Modifier.size(16.dp).padding(end = 2.dp))
        Text(
            text,
            color = if (selected) AccentDark else Color.White,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RailIcon(
    icon: ImageVector,
    description: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (selected) Accent else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = if (selected) AccentDark else if (enabled) Color.White else Muted, modifier = Modifier.size(24.dp))
    }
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
    if (abs(v - Math.round(v)) < 0.05f) "${Math.round(v)}×" else String.format(Locale.GERMANY, "%.1f×", v)

private suspend fun cameraProvider(context: Context): ProcessCameraProvider? = suspendCancellableCoroutine { cont ->
    val future = ProcessCameraProvider.getInstance(context)
    future.addListener({ cont.resume(runCatching { future.get() }.getOrNull()) }, ContextCompat.getMainExecutor(context))
}

/** Alle Kameras, die das Gerät für Apps freigibt, mit verständlichem Namen und Brennweite. */
@androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
private fun loadLenses(context: Context, provider: ProcessCameraProvider): List<LensOption> {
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
