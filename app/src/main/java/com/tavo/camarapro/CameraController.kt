package com.tavo.camarapro

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.StreamConfigurationMap
import android.hardware.camera2.params.TonemapCurve
import android.media.MediaCodec
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.util.Range
import android.util.Rational
import android.util.Size
import android.view.Surface
import java.io.File
import java.io.FileDescriptor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.min
import kotlin.math.roundToInt

enum class WbMode { AUTO, LOCKED, KELVIN }

/** Valores manuales elegidos en la rueda. */
class ManualState {
    var aeManual = false
    var iso = 400
    var exposureNs = 1_000_000_000L / 60
    var evSteps = 0
    var afManual = false
    var focusDiopters = 0f
    var wbMode = WbMode.AUTO
    var kelvin = 5600
}

/** Lo que la cámara dice que sabe hacer. */
class CamInfo(val id: String, val chars: CameraCharacteristics) {
    val front = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
    val sensorOrientation: Int = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
    val map: StreamConfigurationMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
    val isoRange: Range<Int> = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(100, 3200)
    val exposureRange: Range<Long> =
        chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: Range(100_000L, 100_000_000L)
    val evRange: Range<Int> = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
    val evStep: Rational = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP) ?: Rational(1, 6)
    val minFocus: Float = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    val maxCurvePoints: Int = chars.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 0
    val edgeModes: IntArray = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
    val nrModes: IntArray =
        chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
    val stabModes: IntArray =
        chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
    val tonemapModes: IntArray = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
    val fpsRanges: Array<Range<Int>> =
        chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
    private val caps: IntArray = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
    val manualSensor = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
    val manualPost = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)
    val hardwareLevel: Int = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL) ?: -1
    val calib = ColorCalib(chars)
    val satKey: CaptureRequest.Key<Int>? =
        if (chars.availableCaptureRequestKeys.any { it.name == SAT_KEY }) {
            CaptureRequest.Key(SAT_KEY, Int::class.javaObjectType)
        } else null

    fun supportsSize(s: Size): Boolean =
        map.getOutputSizes(MediaRecorder::class.java)?.contains(s) == true

    fun supportsFps(s: Size, fps: Int): Boolean {
        if (fpsRanges.none { it.lower == fps && it.upper == fps }) return false
        val d = try {
            map.getOutputMinFrameDuration(MediaRecorder::class.java, s)
        } catch (e: Exception) {
            0L
        }
        return d == 0L || d <= 1_000_000_000L / fps + 100_000L
    }

    companion object {
        const val SAT_KEY = "org.codeaurora.qcamera3.saturation.use_saturation"
        val UHD = Size(3840, 2160)
        val FHD = Size(1920, 1080)
    }
}

@SuppressLint("MissingPermission")
class CameraController(
    private val context: Context,
    private val settings: AppSettings,
    private val listener: Listener
) {
    interface Listener {
        fun onCameraReady(info: CamInfo)
        fun onLiveValues(iso: Int, exposureNs: Long, focusDiopters: Float)
        fun onCameraError(message: String)
        fun onRecordingStopped(uri: Uri?)
    }

    private val manager = context.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var recorderSurface: Surface? = null
    private var recorder: MediaRecorder? = null
    private var outputUri: Uri? = null
    private var outputFd: ParcelFileDescriptor? = null
    private var frameCount = 0

    var info: CamInfo? = null
        private set
    val manual = ManualState()
    var useFront = false
    var deviceRotation = 0

    @Volatile
    var isRecording = false
        private set

    @Volatile
    private var autoGains: RggbChannelVector? = null

    @Volatile
    private var autoCcm: DoubleArray? = null
    private var lockedGains: RggbChannelVector? = null
    private var lockedCcm: DoubleArray? = null

    fun start(tex: SurfaceTexture) {
        if (device != null || thread != null) return
        val t = HandlerThread("camara").also { it.start() }
        thread = t
        handler = Handler(t.looper)
        try {
            val id = pickCamera() ?: run {
                postError("No encontré la cámara")
                return
            }
            val inf = CamInfo(id, manager.getCameraCharacteristics(id))
            info = inf
            if (inf.minFocus <= 0f) manual.afManual = false
            val p = previewSize(inf)
            tex.setDefaultBufferSize(p.width, p.height)
            previewSurface = Surface(tex)
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    device = d
                    createSession()
                }

                override fun onDisconnected(d: CameraDevice) {
                    d.close()
                    device = null
                }

                override fun onError(d: CameraDevice, error: Int) {
                    d.close()
                    device = null
                    postError("La cámara reportó un error ($error). Cierra otras apps de cámara e intenta de nuevo.")
                }
            }, handler)
        } catch (e: Exception) {
            postError("No se pudo abrir la cámara: ${e.message}")
        }
    }

    fun stop() {
        if (isRecording) stopRecording()
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        try {
            device?.close()
        } catch (_: Exception) {
        }
        device = null
        recorderSurface?.release()
        recorderSurface = null
        previewSurface?.release()
        previewSurface = null
        thread?.quitSafely()
        thread = null
        handler = null
    }

    private fun pickCamera(): String? {
        val wanted = if (useFront) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        return manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == wanted
        } ?: manager.cameraIdList.firstOrNull()
    }

    private fun previewSize(inf: CamInfo): Size {
        val sizes = inf.map.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
        return sizes.firstOrNull { it.width == 1920 && it.height == 1080 }
            ?: sizes.filter { it.width * 9 == it.height * 16 && it.width <= 1920 }.maxByOrNull { it.width }
            ?: sizes.firstOrNull()
            ?: Size(1920, 1080)
    }

    fun videoSize(): Size {
        val inf = info ?: return CamInfo.FHD
        return if (settings.uhd && inf.supportsSize(CamInfo.UHD)) CamInfo.UHD else CamInfo.FHD
    }

    fun effectiveFps(): Int {
        val inf = info ?: return settings.fps
        val s = videoSize()
        if (inf.supportsFps(s, settings.fps)) return settings.fps
        return listOf(30, 24, 60).firstOrNull { inf.supportsFps(s, it) } ?: 30
    }

    /** Cambió la resolución o el códec: hay que rehacer la sesión. */
    fun rebuildSession() {
        handler?.post { createSession() }
    }

    private fun createSession() {
        val d = device ?: return
        val inf = info ?: return
        val ps = previewSurface ?: return
        try {
            try {
                session?.close()
            } catch (_: Exception) {
            }
            session = null
            recorderSurface?.release()
            recorderSurface = null

            val rs = MediaCodec.createPersistentInputSurface()
            val warm = File(context.cacheDir, "preparacion.mp4")
            buildRecorder(rs, null, warm, 0, false).apply {
                prepare()
                release()
            }
            warm.delete()
            recorderSurface = rs

            val exec = Executor { r ->
                handler?.post(r)
                Unit
            }
            val outputs = listOf(OutputConfiguration(ps), OutputConfiguration(rs))
            val cfg = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, outputs, exec,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        session = s
                        applyRepeating()
                        main.post { listener.onCameraReady(inf) }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        postError("La cámara no aceptó esta configuración. Prueba 1080p o menos cuadros por segundo.")
                    }
                }
            )
            d.createCaptureSession(cfg)
        } catch (e: Exception) {
            postError("No se pudo preparar la cámara: ${e.message}")
        }
    }

    private fun buildRecorder(
        surface: Surface,
        fd: FileDescriptor?,
        file: File?,
        hint: Int,
        audio: Boolean
    ): MediaRecorder {
        val size = videoSize()
        val r = MediaRecorder(context)
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        if (fd != null) r.setOutputFile(fd) else r.setOutputFile(file!!)
        r.setVideoEncodingBitRate(settings.bitrateMbps * 1_000_000)
        r.setVideoFrameRate(effectiveFps())
        r.setVideoSize(size.width, size.height)
        r.setVideoEncoder(if (settings.hevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
        if (audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(256_000)
            r.setAudioSamplingRate(48_000)
            r.setAudioChannels(2)
        }
        r.setInputSurface(surface)
        r.setOrientationHint(hint)
        return r
    }

    fun applyRepeating() {
        val s = session ?: return
        val d = device ?: return
        val inf = info ?: return
        val ps = previewSurface ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            b.addTarget(ps)
            if (isRecording) recorderSurface?.let { b.addTarget(it) }
            fill(b, inf)
            s.setRepeatingRequest(b.build(), captureCallback, handler)
        } catch (e: Exception) {
            postError("No se pudo aplicar el ajuste: ${e.message}")
        }
    }

    private fun fill(b: CaptureRequest.Builder, inf: CamInfo) {
        val fps = effectiveFps()
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO)

        // Exposición
        if (manual.aeManual && inf.manualSensor) {
            val frame = 1_000_000_000L / fps
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            b.set(CaptureRequest.SENSOR_FRAME_DURATION, frame)
            b.set(CaptureRequest.SENSOR_SENSITIVITY, manual.iso.coerceIn(inf.isoRange.lower, inf.isoRange.upper))
            val maxExp = min(inf.exposureRange.upper, frame).coerceAtLeast(inf.exposureRange.lower)
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, manual.exposureNs.coerceIn(inf.exposureRange.lower, maxExp))
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(fps, fps))
            b.set(
                CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                manual.evSteps.coerceIn(inf.evRange.lower, inf.evRange.upper)
            )
        }

        // Enfoque
        if (inf.minFocus > 0f) {
            if (manual.afManual) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, manual.focusDiopters.coerceIn(0f, inf.minFocus))
            } else {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            }
        }

        // Balance de blancos y saturación
        val sat = settings.saturation / 100.0
        var gains: RggbChannelVector? = null
        var ccmBase: DoubleArray? = null
        when (manual.wbMode) {
            WbMode.AUTO -> {}
            WbMode.LOCKED -> {
                gains = lockedGains
                ccmBase = lockedCcm
            }
            WbMode.KELVIN -> {
                val r = inf.calib.forKelvin(manual.kelvin)
                if (r != null) {
                    gains = RggbChannelVector(r.first[0], 1f, 1f, r.first[3])
                    ccmBase = r.second
                } else {
                    val base = lockedGains ?: autoGains
                    val c = lockedCcm ?: autoCcm
                    if (base != null && c != null) {
                        val k = ColorMath.heuristicScale(manual.kelvin)
                        gains = RggbChannelVector(
                            base.red * k[0].toFloat(), base.greenEven, base.greenOdd, base.blue * k[1].toFloat()
                        )
                        ccmBase = c
                    }
                }
            }
        }
        if (gains != null && ccmBase != null && inf.manualPost) {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
            b.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            b.set(CaptureRequest.COLOR_CORRECTION_GAINS, gains)
            b.set(
                CaptureRequest.COLOR_CORRECTION_TRANSFORM,
                ColorMath.toCst(ColorMath.mul(ColorMath.saturation(sat), ccmBase))
            )
            inf.satKey?.let { b.set(it, 5) }
        } else {
            b.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
            inf.satKey?.let { b.set(it, (sat * 5).roundToInt().coerceIn(0, 10)) }
        }

        // Curva de tono
        if (settings.profile != Profile.ESTANDAR && inf.manualPost && inf.maxCurvePoints >= 2 &&
            inf.tonemapModes.contains(CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
        ) {
            val c = ColorMath.curve(settings.profile, inf.maxCurvePoints)
            b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
            b.set(CaptureRequest.TONEMAP_CURVE, TonemapCurve(c, c, c))
        } else if (inf.tonemapModes.contains(CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)) {
            b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)
        }

        // Nitidez y ruido
        pickMode(
            settings.sharpness, inf.edgeModes,
            CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST, CameraMetadata.EDGE_MODE_HIGH_QUALITY
        )?.let { b.set(CaptureRequest.EDGE_MODE, it) }
        pickMode(
            settings.noise, inf.nrModes,
            CameraMetadata.NOISE_REDUCTION_MODE_OFF, CameraMetadata.NOISE_REDUCTION_MODE_FAST,
            CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
        )?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }

        // Estabilización
        val stab = if (settings.stabilization) {
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
        } else {
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        }
        if (inf.stabModes.contains(stab)) b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, stab)
    }

    private fun pickMode(level: Level, available: IntArray, off: Int, low: Int, high: Int): Int? {
        val want = when (level) {
            Level.OFF -> off
            Level.LOW -> low
            Level.HIGH -> high
        }
        return if (available.contains(want)) want else null
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            s: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            if (manual.wbMode == WbMode.AUTO) {
                result.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { autoGains = it }
                result.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)?.let { autoCcm = ColorMath.fromCst(it) }
            }
            frameCount++
            if (frameCount % 6 == 0) {
                val iso = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
                val exp = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
                val f = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
                main.post { listener.onLiveValues(iso, exp, f) }
            }
        }
    }

    /** Congela el balance de blancos automático actual. */
    fun lockWhiteBalance(): Boolean {
        val g = autoGains ?: return false
        val c = autoCcm ?: return false
        lockedGains = g
        lockedCcm = c
        manual.wbMode = WbMode.LOCKED
        applyRepeating()
        return true
    }

    fun setWbKelvin(k: Int) {
        if (manual.wbMode == WbMode.AUTO) {
            lockedGains = autoGains
            lockedCcm = autoCcm
        }
        manual.wbMode = WbMode.KELVIN
        manual.kelvin = k
        applyRepeating()
    }

    fun startRecording(): Boolean {
        if (isRecording || session == null) return false
        val inf = info ?: return false
        val rs = recorderSurface ?: return false
        val resolver = context.contentResolver
        return try {
            val name = "CamaraPro_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CamaraPro")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: throw IllegalStateException("no se pudo crear el archivo")
            outputUri = uri
            val pfd = resolver.openFileDescriptor(uri, "w")
                ?: throw IllegalStateException("no se pudo abrir el archivo")
            outputFd = pfd
            val hint = if (inf.front) {
                (inf.sensorOrientation - deviceRotation + 360) % 360
            } else {
                (inf.sensorOrientation + deviceRotation) % 360
            }
            val r = buildRecorder(rs, pfd.fileDescriptor, null, hint, true)
            r.prepare()
            recorder = r
            isRecording = true
            applyRepeating()
            r.start()
            true
        } catch (e: Exception) {
            Log.e(TAG, "startRecording", e)
            isRecording = false
            try {
                recorder?.release()
            } catch (_: Exception) {
            }
            recorder = null
            try {
                outputFd?.close()
            } catch (_: Exception) {
            }
            outputFd = null
            outputUri?.let {
                try {
                    resolver.delete(it, null, null)
                } catch (_: Exception) {
                }
            }
            outputUri = null
            applyRepeating()
            postError("No se pudo iniciar la grabación: ${e.message}")
            false
        }
    }

    fun stopRecording() {
        val r = recorder ?: return
        isRecording = false
        applyRepeating()
        var ok = true
        try {
            r.stop()
        } catch (e: RuntimeException) {
            ok = false
        }
        r.release()
        recorder = null
        try {
            outputFd?.close()
        } catch (_: Exception) {
        }
        outputFd = null
        val uri = outputUri
        outputUri = null
        val resolver = context.contentResolver
        if (uri != null) {
            try {
                if (ok) {
                    resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                } else {
                    resolver.delete(uri, null, null)
                }
            } catch (e: Exception) {
                Log.e(TAG, "finalizar archivo", e)
            }
        }
        val saved = if (ok) uri else null
        main.post { listener.onRecordingStopped(saved) }
    }

    fun amplitude(): Int = try {
        recorder?.maxAmplitude ?: 0
    } catch (e: Exception) {
        0
    }

    private fun postError(msg: String) {
        Log.e(TAG, msg)
        main.post { listener.onCameraError(msg) }
    }

    companion object {
        private const val TAG = "CamaraPro"
    }
}
