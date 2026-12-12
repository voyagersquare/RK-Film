package com.voyagersquare.rkfilm.ui

import android.content.Intent
import android.opengl.GLSurfaceView
import android.provider.MediaStore
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.voyagersquare.rkfilm.camera.CameraController
import com.voyagersquare.rkfilm.camera.ManualSettings
import com.voyagersquare.rkfilm.camera.WhiteBalance
import com.voyagersquare.rkfilm.core.FilmType
import com.voyagersquare.rkfilm.gl.FilmPreviewRenderer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class ProParam { EV, S, ISO, WB, AF }

@Composable
fun CameraScreen(shutterEvents: SharedFlow<Unit>, vm: CameraViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val glView = remember {
        GLSurfaceView(context).apply {
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
        }
    }
    val renderer = remember {
        FilmPreviewRenderer(glView).also {
            glView.setRenderer(it)
            glView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
        }
    }
    val controller = remember { CameraController(context) }

    LaunchedEffect(Unit) {
        renderer.onContextRecreated = { controller.reattachPreview() }
        controller.start(lifecycleOwner, renderer.surfaceProvider)
    }

    val film = vm.film
    LaunchedEffect(film, vm.grainStrength) {
        film?.let { renderer.setFilm(vm.effectiveProfile(it), it.lut, 1f) }
    }

    // Orijentacija uređaja (aktivnost je uvijek uspravna) -> rotacija fotografije
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                controller.setTargetRotation(rotation)
            }
        }
        listener.enable()
        onDispose { listener.disable() }
    }

    val flashOverlay = remember { Animatable(0f) }
    val shoot: () -> Unit = {
        scope.launch {
            flashOverlay.snapTo(0.85f)
            flashOverlay.animateTo(0f, tween(220))
        }
        controller.takePicture(
            onJpeg = { vm.developCapture(it) },
            onError = { Toast.makeText(context, "Snimanje nije uspjelo: ${it.message}", Toast.LENGTH_SHORT).show() },
        )
    }
    LaunchedEffect(Unit) { shutterEvents.collect { shoot() } }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            vm.developImport(uri)
            Toast.makeText(context, "Razvijam uvezenu fotografiju…", Toast.LENGTH_SHORT).show()
        }
    }
    val openImport = { importLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    var openParam by remember { mutableStateOf<ProParam?>(null) }
    var showSettings by remember { mutableStateOf(false) }
    var focusPoint by remember { mutableStateOf<Offset?>(null) }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
    ) {
        // ---------------------------------------------------------------- gornja traka
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.clickable { controller.cycleFlash() }.padding(6.dp)) {
                FlashIcon(controller.flash, color = if (controller.caps.hasFlash) Color.White else Color.Gray)
            }
            Spacer(Modifier.width(18.dp))
            Box(Modifier.clickable { vm.toggleGrid() }.padding(6.dp)) { GridIcon(vm.showGrid) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Box(Modifier.clickable { showSettings = !showSettings; openParam = null }.padding(8.dp)) {
                    ChevronIcon(up = showSettings)
                }
            }
            Text(
                vm.format.label, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable { vm.toggleFormat() }.padding(horizontal = 6.dp, vertical = 8.dp),
            )
            Spacer(Modifier.width(16.dp))
            film?.let {
                Text(if (it.profile.type == FilmType.BW) "C/B" else "BOJA", color = Color.White, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(22.dp))
                Text("${it.profile.iso}", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        // ---------------------------------------------------------------- pregled (2:3 ili 3:4 uspravno)
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(1f / vm.format.ratio)) {
            val density = LocalDensity.current
            AndroidView(
                factory = { glView },
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTapGestures { pos ->
                            openParam = null
                            showSettings = false
                            val cam = controller.camera ?: return@detectTapGestures
                            val display = ContextCompat.getDisplayOrDefault(context)
                            val factory = DisplayOrientedMeteringPointFactory(display, cam.cameraInfo,
                                size.width.toFloat(), size.height.toFloat())
                            controller.focusAt(factory.createPoint(pos.x, pos.y))
                            focusPoint = pos
                        }
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoomChange, _ ->
                            if (abs(zoomChange - 1f) > 0.001f) controller.zoomTo(controller.zoom * zoomChange)
                        }
                    },
            )
            if (vm.showGrid) GridOverlay()
            focusPoint?.let { p ->
                LaunchedEffect(p) { delay(1200); focusPoint = null }
                val r = with(density) { 34.dp.toPx() }
                Box(
                    Modifier
                        .offset { IntOffset((p.x - r).roundToInt(), (p.y - r).roundToInt()) }
                        .size(68.dp)
                        .border(1.5.dp, Orange, CircleShape)
                )
            }

            // naziv filma (kratko pri promjeni)
            FilmNameBadge(film?.name ?: "", Modifier.align(Alignment.TopCenter).padding(top = 12.dp))

            if (vm.developing > 0) {
                Row(
                    Modifier.align(Alignment.TopStart).padding(12.dp)
                        .background(Color(0x99000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(Modifier.size(14.dp), color = Orange, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(if (vm.developing > 1) "Razvijam (${vm.developing})" else "Razvijam…", color = Color.White, fontSize = 13.sp)
                }
            }

            // donji dio pregleda: zum + pro postavke
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000))))
            ) {
                openParam?.let { ValuePicker(it, controller) }
                ZoomRow(controller, onImport = openImport)
                ProRow(controller, openParam) { p -> openParam = if (openParam == p) null else p; showSettings = false }
            }

            SettingsOverlay(showSettings, vm, onImport = { showSettings = false; openImport() })

            Box(Modifier.fillMaxSize().alpha(flashOverlay.value).background(Color.Black))
        }

        Spacer(Modifier.weight(1f))

        // ---------------------------------------------------------------- odabir filma
        FilmStrip(vm)

        // ---------------------------------------------------------------- okidač
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val last = vm.lastPhoto
            Box(
                Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).clickable {
                    val intent = if (last != null) {
                        Intent(Intent.ACTION_VIEW).setDataAndType(last.uri, "image/jpeg")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } else {
                        Intent(Intent.ACTION_VIEW, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                    }
                    runCatching { context.startActivity(intent) }
                },
                contentAlignment = Alignment.Center,
            ) {
                if (last != null) {
                    Image(last.thumbnail.asImageBitmap(), null, contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().border(1.5.dp, Color.White, RoundedCornerShape(10.dp)))
                } else {
                    GalleryIcon()
                }
            }
            ShutterButton(onClick = shoot)
            Box(Modifier.size(52.dp).clip(CircleShape).clickable { controller.switchCamera() }, contentAlignment = Alignment.Center) {
                SwitchCameraIcon()
            }
        }
    }
}

@Composable
private fun FilmNameBadge(name: String, modifier: Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(name) {
        if (name.isEmpty()) return@LaunchedEffect
        visible = true
        delay(1500)
        visible = false
    }
    AnimatedVisibility(visible, modifier = modifier, enter = fadeIn(), exit = fadeOut()) {
        Text(name, color = Color.White, fontSize = 15.sp,
            modifier = Modifier.background(Color(0x88000000), RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 6.dp))
    }
}

@Composable
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color(0x66FFFFFF)
        for (i in 1..2) {
            val x = size.width * i / 3f
            val y = size.height * i / 3f
            drawLine(c, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            drawLine(c, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
    }
}

// -------------------------------------------------------------------- zum

@Composable
private fun ZoomRow(controller: CameraController, onImport: () -> Unit) {
    val caps = controller.caps
    val stops = buildList {
        if (caps.minZoom < 0.95f) add(caps.minZoom)
        add(1f)
        if (caps.maxZoom >= 2f) add(2f)
        if (caps.maxZoom >= 5f) add(5f)
    }
    val current = controller.zoom
    val nearest = stops.minByOrNull { abs(it - current) } ?: 1f
    Row(
        Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(26.dp))
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            for (z in stops) {
                val active = abs(z - nearest) < 0.01f
                val label = if (active) formatZoom(current) + "×" else formatZoom(z)
                Text(
                    label,
                    color = if (active) Orange else Color.White,
                    fontSize = 16.sp,
                    modifier = Modifier.clickable { controller.zoomTo(z) }.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        Box(Modifier.clickable(onClick = onImport).padding(4.dp)) { ImportIcon() }
    }
}

private fun formatZoom(z: Float): String {
    val r = (z * 10f).roundToInt() / 10f
    return if (abs(r - r.roundToInt()) < 0.05f) r.roundToInt().toString() else r.toString()
}

// -------------------------------------------------------------------- pro postavke

@Composable
private fun ProRow(controller: CameraController, open: ProParam?, onOpen: (ProParam) -> Unit) {
    val m = controller.manual
    val caps = controller.caps
    Row(
        Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(48.dp).clickable { controller.resetManual() }, contentAlignment = Alignment.Center) { ResetIcon() }
        val ev = if (m.manualExposure) "--" else formatEv(m.evIndex * caps.evStep)
        ProItem(ev, "EV", auto = false, selected = open == ProParam.EV, enabled = caps.evRange.last > caps.evRange.first) { onOpen(ProParam.EV) }
        ProItem(formatExposure(m.exposureNs ?: controller.liveExposureNs), "S", auto = m.exposureNs == null,
            selected = open == ProParam.S, enabled = caps.manualSensor) { onOpen(ProParam.S) }
        ProItem("${m.iso ?: controller.liveIso}", "ISO", auto = m.iso == null,
            selected = open == ProParam.ISO, enabled = caps.manualSensor) { onOpen(ProParam.ISO) }
        ProItem(if (m.whiteBalance == WhiteBalance.AUTO) "Auto" else m.whiteBalance.label, "WB",
            auto = m.whiteBalance == WhiteBalance.AUTO, selected = open == ProParam.WB, enabled = true) { onOpen(ProParam.WB) }
        ProItem(m.focusDiopters?.let { formatFocus(it) } ?: "AF", if (m.focusDiopters == null) "F" else "MF",
            auto = m.focusDiopters == null, selected = open == ProParam.AF, enabled = caps.minFocusDiopters > 0f) { onOpen(ProParam.AF) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ProItem(
    value: String, label: String, auto: Boolean, selected: Boolean, enabled: Boolean, onClick: () -> Unit,
) {
    val color = when {
        !enabled -> Color.Gray
        selected -> Orange
        else -> Color.White
    }
    Column(
        Modifier.weight(1f).clickable(enabled = enabled, onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, color = color, fontSize = 17.sp, maxLines = 1)
        Text(if (auto) "$label Ⓐ" else label, color = color, fontSize = 12.sp, maxLines = 1)
    }
}

private val SHUTTER_STOPS = listOf(
    1.0 / 8000, 1.0 / 4000, 1.0 / 2000, 1.0 / 1000, 1.0 / 500, 1.0 / 250, 1.0 / 125, 1.0 / 60,
    1.0 / 30, 1.0 / 15, 1.0 / 8, 1.0 / 4, 1.0 / 2, 1.0, 2.0, 4.0, 8.0, 15.0, 30.0,
)
private val ISO_STOPS = listOf(50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000,
    2500, 3200, 4000, 5000, 6400, 12800)
private val FOCUS_METERS = listOf(Float.POSITIVE_INFINITY, 10f, 5f, 3f, 2f, 1.5f, 1f, 0.7f, 0.5f, 0.3f, 0.2f, 0.15f, 0.1f, 0.07f)

@Composable
private fun ValuePicker(param: ProParam, controller: CameraController) {
    val m = controller.manual
    val caps = controller.caps
    data class Opt(val label: String, val selected: Boolean, val apply: (ManualSettings) -> ManualSettings)

    val options: List<Opt> = when (param) {
        ProParam.EV -> caps.evRange.map { i ->
            Opt(formatEv(i * caps.evStep), m.evIndex == i && !m.manualExposure) { it.copy(evIndex = i, exposureNs = null, iso = null) }
        }
        ProParam.S -> listOf(Opt("A", m.exposureNs == null) { it.copy(exposureNs = null) }) +
            SHUTTER_STOPS.map { (it * 1e9).toLong() }.filter { it in caps.exposureRangeNs }.map { ns ->
                Opt(formatExposure(ns), m.exposureNs == ns) { it.copy(exposureNs = ns) }
            }
        ProParam.ISO -> listOf(Opt("A", m.iso == null) { it.copy(iso = null) }) +
            ISO_STOPS.filter { it in caps.isoRange }.map { iso -> Opt("$iso", m.iso == iso) { it.copy(iso = iso) } }
        ProParam.WB -> WhiteBalance.entries.filter { it.awbMode in caps.awbModes || it == WhiteBalance.AUTO }.map { wb ->
            Opt(if (wb == WhiteBalance.AUTO) "A" else wb.label, m.whiteBalance == wb) { it.copy(whiteBalance = wb) }
        }
        ProParam.AF -> listOf(Opt("A", m.focusDiopters == null) { it.copy(focusDiopters = null) }) +
            FOCUS_METERS.map { if (it.isInfinite()) 0f else 1f / it }.filter { it <= caps.minFocusDiopters }.map { d ->
                Opt(formatFocus(d), m.focusDiopters == d) { it.copy(focusDiopters = d) }
            }
    }
    val state = rememberLazyListState()
    LaunchedEffect(param) {
        val i = options.indexOfFirst { it.selected }
        if (i > 2) state.scrollToItem(i - 2)
    }
    LazyRow(
        state = state,
        modifier = Modifier.fillMaxWidth().height(44.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(options) { _, o ->
            Text(
                o.label,
                color = if (o.selected) Color.Black else Color.White,
                fontSize = 15.sp,
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .background(if (o.selected) Orange else Color(0x55000000), RoundedCornerShape(16.dp))
                    .clickable { controller.updateManual(o.apply) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

private fun formatEv(v: Float): String {
    val r = (v * 10f).roundToInt() / 10f
    return when {
        abs(r) < 0.05f -> "0.0"
        r > 0 -> "+$r"
        else -> "$r"
    }
}

private fun formatExposure(ns: Long): String {
    val s = ns / 1e9
    return if (s >= 0.5) {
        val v = (s * 10).roundToInt() / 10.0
        (if (v == v.toInt().toDouble()) v.toInt().toString() else v.toString()) + "\""
    } else {
        "1/${(1.0 / s).roundToInt()}"
    }
}

private fun formatFocus(diopters: Float): String {
    if (diopters <= 0.001f) return "∞"
    val m = 1f / diopters
    return if (m >= 1f) "${(m * 10).roundToInt() / 10f}m".replace(".0m", "m") else "${(m * 100).roundToInt()}cm"
}

// -------------------------------------------------------------------- filmovi

@Composable
private fun FilmStrip(vm: CameraViewModel) {
    val state = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxWidth().height(58.dp)) {
        val half = maxWidth / 2
        LaunchedEffect(vm.selected) {
            // centriraj odabrani film
            val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == vm.selected }
            if (info != null) {
                val center = state.layoutInfo.viewportEndOffset / 2
                state.animateScrollBy((info.offset + info.size / 2 - center).toFloat())
            } else {
                state.animateScrollToItem(vm.selected)
            }
        }
        Box(Modifier.align(Alignment.TopCenter).padding(top = 4.dp).width(24.dp).height(3.dp)
            .background(Color(0xCCFFFFFF), RoundedCornerShape(2.dp)))
        LazyRow(
            state = state,
            modifier = Modifier.fillMaxSize().padding(top = 10.dp),
            contentPadding = PaddingValues(horizontal = half - 50.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(vm.films) { i, f ->
                val selected = i == vm.selected
                Text(
                    f.name,
                    color = if (selected) Orange else Color.White,
                    fontSize = 19.sp,
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1,
                    modifier = Modifier.clickable { vm.select(i) }.padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

// -------------------------------------------------------------------- okidač i postavke

@Composable
private fun ShutterButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, label = "shutter")
    Box(
        Modifier.size(80.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().scale(scale).background(Color.White, CircleShape))
    }
}

@Composable
private fun SettingsOverlay(visible: Boolean, vm: CameraViewModel, onImport: () -> Unit) {
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
        SettingsPanel(vm, onImport)
    }
}

@Composable
private fun SettingsPanel(vm: CameraViewModel, onImport: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Color(0xE6000000)).padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        vm.film?.let {
            Text(it.name, color = Orange, fontSize = 18.sp, fontWeight = FontWeight.Medium)
            if (it.profile.description.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(it.profile.description, color = Color(0xFFCCCCCC), fontSize = 13.sp)
            }
            Spacer(Modifier.height(14.dp))
        }
        Text("Zrno: ${(vm.grainStrength * 100).roundToInt()} %", color = Color.White, fontSize = 15.sp)
        Slider(
            value = vm.grainStrength, onValueChange = { vm.updateGrainStrength(it) }, valueRange = 0f..2f,
            colors = SliderDefaults.colors(thumbColor = Orange, activeTrackColor = Orange),
        )
        SettingSwitch("Mreža (pravilo trećina)", vm.showGrid) { vm.toggleGrid() }
        SettingSwitch("Spremi i original (bez filma)", vm.saveOriginal) { vm.toggleSaveOriginal() }
        Spacer(Modifier.height(8.dp))
        Text(
            "Uvezi fotografiju iz galerije i primijeni film",
            color = Color.Black, fontSize = 15.sp,
            modifier = Modifier.fillMaxWidth().background(Orange, RoundedCornerShape(10.dp))
                .clickable(onClick = onImport).padding(12.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text("Tipke za glasnoću također okidaju.", color = Color(0xFF999999), fontSize = 12.sp)
    }
}

@Composable
private fun SettingSwitch(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = Orange))
    }
}
