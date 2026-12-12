package com.voyagersquare.rkfilm.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.SystemClock
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.TimeUnit

enum class FlashMode { OFF, AUTO, ON }

/** Ručne postavke; null = automatski. */
data class ManualSettings(
    val evIndex: Int = 0,
    val exposureNs: Long? = null,
    val iso: Int? = null,
    val whiteBalance: WhiteBalance = WhiteBalance.AUTO,
    val focusDiopters: Float? = null,
) {
    val manualExposure: Boolean get() = exposureNs != null || iso != null
}

enum class WhiteBalance(val label: String, val awbMode: Int) {
    AUTO("Auto", CameraMetadata.CONTROL_AWB_MODE_AUTO),
    INCANDESCENT("2800K", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("4000K", CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT),
    DAYLIGHT("5500K", CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY("6500K", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    SHADE("7500K", CameraMetadata.CONTROL_AWB_MODE_SHADE),
}

/** Mogućnosti trenutno odabrane kamere. */
data class CameraCaps(
    val manualSensor: Boolean = false,
    val exposureRangeNs: LongRange = 100_000L..1_000_000_000L,
    val isoRange: IntRange = 50..3200,
    val minFocusDiopters: Float = 0f,
    val evRange: IntRange = 0..0,
    val evStep: Float = 1f / 3f,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
    val awbModes: Set<Int> = setOf(CameraMetadata.CONTROL_AWB_MODE_AUTO),
    val hasFlash: Boolean = false,
)

@OptIn(ExperimentalCamera2Interop::class)
class CameraController(private val context: Context) {

    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private var provider: ProcessCameraProvider? = null
    private var owner: LifecycleOwner? = null
    private var surfaceProvider: Preview.SurfaceProvider? = null

    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    var camera: Camera? = null
        private set

    var lensFacing by mutableStateOf(CameraSelector.LENS_FACING_BACK)
        private set
    var caps by mutableStateOf(CameraCaps())
        private set
    var manual by mutableStateOf(ManualSettings())
        private set
    var flash by mutableStateOf(FlashMode.OFF)
        private set
    var zoom by mutableStateOf(1f)
        private set

    /** Zadnje vrijednosti koje je izmjerila automatika (prikaz "1/100 S Ⓐ"). */
    var liveExposureNs by mutableStateOf(10_000_000L)
        private set
    var liveIso by mutableStateOf(100)
        private set
    @Volatile private var lastExposureNs = 10_000_000L
    @Volatile private var lastIso = 100
    @Volatile private var lastUiUpdate = 0L

    private var targetRotation = android.view.Surface.ROTATION_0

    fun start(owner: LifecycleOwner, surfaceProvider: Preview.SurfaceProvider) {
        this.owner = owner
        this.surfaceProvider = surfaceProvider
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            provider = future.get()
            bind()
        }, mainExecutor)
    }

    /** GL kontekst je stvoren iznova: ponovno spoji pregled. */
    fun reattachPreview() {
        preview?.setSurfaceProvider(mainExecutor, surfaceProvider)
    }

    fun switchCamera() {
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
        else CameraSelector.LENS_FACING_BACK
        manual = ManualSettings()
        zoom = 1f
        bind()
    }

    @SuppressLint("RestrictedApi")
    private fun bind() {
        val p = provider ?: return
        val o = owner ?: return
        camera?.cameraInfo?.zoomState?.removeObservers(o)
        p.unbindAll()

        val aspect = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val previewBuilder = Preview.Builder().setResolutionSelector(
            ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspect)
                .setResolutionStrategy(ResolutionStrategy(Size(1440, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build()
        )
        Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastExposureNs = it }
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
                val now = SystemClock.elapsedRealtime()
                if (now - lastUiUpdate > 250) {
                    lastUiUpdate = now
                    val e = lastExposureNs
                    val i = lastIso
                    mainExecutor.execute { liveExposureNs = e; liveIso = i }
                }
            }
        })
        val pv = previewBuilder.build()
        pv.setSurfaceProvider(mainExecutor, surfaceProvider)

        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setJpegQuality(97)
            .setTargetRotation(targetRotation)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(aspect)
                    .setResolutionStrategy(ResolutionStrategy(Size(4000, 3000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build()
            )
            .build()
        ic.flashMode = flash.toCameraX()

        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val cam = try {
            p.bindToLifecycle(o, selector, pv, ic)
        } catch (t: Throwable) {
            // npr. nema prednje kamere – vrati se na stražnju
            if (lensFacing != CameraSelector.LENS_FACING_BACK) {
                lensFacing = CameraSelector.LENS_FACING_BACK
                p.bindToLifecycle(o, CameraSelector.DEFAULT_BACK_CAMERA, pv, ic)
            } else throw t
        }
        preview = pv
        imageCapture = ic
        camera = cam
        readCaps(cam)
        cam.cameraInfo.zoomState.observe(o) { z ->
            zoom = z.zoomRatio
            caps = caps.copy(minZoom = z.minZoomRatio, maxZoom = z.maxZoomRatio)
        }
        applyManual()
    }

    private fun readCaps(cam: Camera) {
        val info = Camera2CameraInfo.from(cam.cameraInfo)
        val capabilities = info.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val manualSensor = capabilities.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
        val exp = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val iso = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val minFocus = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val awb = info.getCameraCharacteristic(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toSet()
            ?: setOf(CameraMetadata.CONTROL_AWB_MODE_AUTO)
        val es = cam.cameraInfo.exposureState
        caps = CameraCaps(
            manualSensor = manualSensor && exp != null && iso != null,
            exposureRangeNs = exp?.let { it.lower..it.upper } ?: caps.exposureRangeNs,
            isoRange = iso?.let { it.lower..it.upper } ?: caps.isoRange,
            minFocusDiopters = if (manualSensor) minFocus else 0f,
            evRange = if (es.isExposureCompensationSupported) es.exposureCompensationRange.lower..es.exposureCompensationRange.upper else 0..0,
            evStep = es.exposureCompensationStep.toFloat().takeIf { it > 0f } ?: (1f / 3f),
            minZoom = cam.cameraInfo.zoomState.value?.minZoomRatio ?: 1f,
            maxZoom = cam.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f,
            awbModes = awb,
            hasFlash = cam.cameraInfo.hasFlashUnit(),
        )
    }

    fun updateManual(transform: (ManualSettings) -> ManualSettings) {
        manual = transform(manual)
        applyManual()
    }

    fun resetManual() {
        manual = ManualSettings()
        applyManual()
    }

    private fun applyManual() {
        val cam = camera ?: return
        val m = manual
        val c = caps
        if (c.evRange.last > c.evRange.first) {
            cam.cameraControl.setExposureCompensationIndex(if (m.manualExposure) 0 else m.evIndex.coerceIn(c.evRange))
        }
        val b = CaptureRequestOptions.Builder()
        if (c.manualSensor && m.manualExposure) {
            val exposure = (m.exposureNs ?: lastExposureNs).coerceIn(c.exposureRangeNs)
            val iso = (m.iso ?: lastIso).coerceIn(c.isoRange)
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, iso)
            b.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(exposure, 33_333_333L))
        }
        if (m.whiteBalance != WhiteBalance.AUTO && m.whiteBalance.awbMode in c.awbModes) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, m.whiteBalance.awbMode)
        }
        if (m.focusDiopters != null && c.minFocusDiopters > 0f) {
            b.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, m.focusDiopters.coerceIn(0f, c.minFocusDiopters))
        }
        Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(b.build())
    }

    fun setZoom(ratio: Float) {
        camera?.cameraControl?.setZoomRatio(ratio.coerceIn(caps.minZoom, caps.maxZoom))
    }

    fun cycleFlash() {
        flash = when (flash) {
            FlashMode.OFF -> FlashMode.AUTO
            FlashMode.AUTO -> FlashMode.ON
            FlashMode.ON -> FlashMode.OFF
        }
        imageCapture?.flashMode = flash.toCameraX()
    }

    fun focusAt(point: MeteringPoint) {
        if (manual.focusDiopters != null) return
        val action = FocusMeteringAction.Builder(point).setAutoCancelDuration(4, TimeUnit.SECONDS).build()
        camera?.cameraControl?.startFocusAndMetering(action)
    }

    fun setTargetRotation(rotation: Int) {
        if (rotation == targetRotation) return
        targetRotation = rotation
        imageCapture?.targetRotation = rotation
    }

    fun takePicture(onJpeg: (ByteArray) -> Unit, onError: (Throwable) -> Unit) {
        val ic = imageCapture ?: return onError(IllegalStateException("Kamera nije spremna"))
        ic.takePicture(mainExecutor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bytes = try {
                    val buf = image.planes[0].buffer
                    ByteArray(buf.remaining()).also { buf.get(it) }
                } finally {
                    image.close()
                }
                onJpeg(bytes)
            }

            override fun onError(exception: ImageCaptureException) = onError(exception)
        })
    }

    private fun FlashMode.toCameraX() = when (this) {
        FlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
        FlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
    }
}
