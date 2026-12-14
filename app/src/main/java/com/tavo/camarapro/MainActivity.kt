package com.tavo.camarapro

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.OrientationEventListener
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : Activity(), CameraController.Listener {

    private enum class Param(val title: String, val short: String) {
        ISO("ISO", "ISO"),
        SHUTTER("Velocidad", "VEL."),
        EV("Exposición (EV)", "EV"),
        FOCUS("Enfoque", "FOCO"),
        WB("Balance de blancos", "BB")
    }

    private lateinit var settings: AppSettings
    private lateinit var camera: CameraController

    private lateinit var texture: AutoFitTextureView
    private lateinit var overlay: OverlayView
    private lateinit var topBar: LinearLayout
    private lateinit var histogram: HistogramView
    private lateinit var timerBox: LinearLayout
    private lateinit var timer: TextView
    private lateinit var freeSpace: TextView
    private lateinit var audioMeter: AudioMeterView
    private lateinit var errorText: TextView
    private lateinit var pillFormat: TextView
    private lateinit var pillCodec: TextView
    private lateinit var pillProfile: TextView
    private lateinit var btnSettings: ImageButton
    private lateinit var btnStab: ImageButton
    private lateinit var bottomPanel: LinearLayout
    private lateinit var dialPanel: LinearLayout
    private lateinit var dialTitle: TextView
    private lateinit var dialValue: TextView
    private lateinit var dialHint: TextView
    private lateinit var btnLock: ImageButton
    private lateinit var btnAuto: TextView
    private lateinit var btnDone: TextView
    private lateinit var ruler: RulerView
    private lateinit var btnGallery: ImageView
    private lateinit var btnRecord: RecordButton
    private lateinit var btnFlip: ImageButton
    private lateinit var settingsScroll: ScrollView
    private lateinit var settingsContent: LinearLayout

    private val chipBoxes = LinkedHashMap<Param, LinearLayout>()
    private val chipLabels = HashMap<Param, TextView>()
    private val chipValues = HashMap<Param, TextView>()

    private val ui = Handler(Looper.getMainLooper())
    private var resumed = false
    private var openParam: Param? = null
    private var liveIso = 0
    private var liveExp = 0L
    private var liveFocus = 0f

    private var isoValues = listOf(100, 200, 400, 800)
    private var shutterDens = listOf(30, 60, 120)
    private var evValues = listOf(0)
    private var focusValues = listOf(0f)
    private val wbValues = (23..100).map { it * 100 }

    private var lastVideo: Uri? = null
    private var recordStart = 0L
    private var orientationListener: OrientationEventListener? = null
    private val sampleW = 72
    private val sampleH = 128
    private val sampleBitmap: Bitmap = Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(sampleW * sampleH)
    private var freeTick = 0

    // ---------------------------------------------------------------- ciclo de vida

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        setContentView(R.layout.activity_main)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.statusBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        settings = AppSettings(this)
        camera = CameraController(this, settings, this)

        texture = findViewById(R.id.texture)
        overlay = findViewById(R.id.overlay)
        topBar = findViewById(R.id.topBar)
        histogram = findViewById(R.id.histogram)
        timerBox = findViewById(R.id.timerBox)
        timer = findViewById(R.id.timer)
        freeSpace = findViewById(R.id.freeSpace)
        audioMeter = findViewById(R.id.audioMeter)
        errorText = findViewById(R.id.errorText)
        pillFormat = findViewById(R.id.pillFormat)
        pillCodec = findViewById(R.id.pillCodec)
        pillProfile = findViewById(R.id.pillProfile)
        btnSettings = findViewById(R.id.btnSettings)
        btnStab = findViewById(R.id.btnStab)
        bottomPanel = findViewById(R.id.bottomPanel)
        dialPanel = findViewById(R.id.dialPanel)
        dialTitle = findViewById(R.id.dialTitle)
        dialValue = findViewById(R.id.dialValue)
        dialHint = findViewById(R.id.dialHint)
        btnLock = findViewById(R.id.btnLock)
        btnAuto = findViewById(R.id.btnAuto)
        btnDone = findViewById(R.id.btnDone)
        ruler = findViewById(R.id.ruler)
        btnGallery = findViewById(R.id.btnGallery)
        btnRecord = findViewById(R.id.btnRecord)
        btnFlip = findViewById(R.id.btnFlip)
        settingsScroll = findViewById(R.id.settingsScroll)
        settingsContent = findViewById(R.id.settingsContent)

        styleViews()
        buildChips()
        wireListeners()
        applyInsets()

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                if (o == OrientationEventListener.ORIENTATION_UNKNOWN) return
                camera.deviceRotation = ((o + 45) / 90 * 90) % 360
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                handleBack()
            }
        }

        refreshPills()
        refreshOverlays()
        loadLastVideo()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        orientationListener?.enable()
        if (texture.isAvailable) tryStart()
        ui.post(tick)
    }

    override fun onPause() {
        resumed = false
        ui.removeCallbacks(tick)
        orientationListener?.disable()
        camera.stop()
        updateRecordingUi(false)
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        when {
            settingsScroll.visibility == View.VISIBLE -> closeSettings()
            openParam != null -> closeDial()
            else -> finish()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPerms()) {
            tryStart()
        } else {
            showError("Necesito permiso de cámara y micrófono para grabar. Puedes darlo en Ajustes del teléfono > Apps > Cámara Pro.")
        }
    }

    private fun hasPerms(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun tryStart() {
        if (!resumed) return
        if (!hasPerms()) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO), 7)
            return
        }
        val st = texture.surfaceTexture ?: return
        camera.start(st)
    }

    // ---------------------------------------------------------------- vista

    private fun styleViews() {
        val pill = 0x73000000
        btnSettings.background = oval(pill)
        btnStab.background = oval(pill)
        pillFormat.background = rounded(pill, dpf(16f))
        pillCodec.background = rounded(pill, dpf(16f))
        pillProfile.background = rounded(pill, dpf(16f))
        histogram.background = rounded(pill, dpf(10f))
        timerBox.background = rounded(pill, dpf(10f))
        bottomPanel.background = rounded(0xE00A0A0B.toInt(), 0f)
        btnLock.background = oval(0x14FFFFFF)
        btnDone.background = rounded(ACCENT, dpf(22f))
        btnGallery.background = rounded(0xFF2A3846.toInt(), dpf(12f), dp(2f), 0x59FFFFFF)
        btnGallery.clipToOutline = true
        btnFlip.background = oval(0x1FFFFFFF)
        errorText.background = rounded(0xE6B91C1C.toInt(), dpf(12f))
    }

    private fun applyInsets() {
        findViewById<View>(R.id.root).setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            topBar.setPadding(dp(12f), bars.top + dp(12f), dp(12f), 0)
            bottomPanel.setPadding(dp(16f), dp(14f), dp(16f), bars.bottom + dp(18f))
            settingsScroll.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
    }

    private fun buildChips() {
        val row = findViewById<LinearLayout>(R.id.chips)
        for (p in Param.values()) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(8f), 0, dp(8f))
                isClickable = true
                isFocusable = true
                contentDescription = p.title
                setOnClickListener { if (openParam == p) closeDial() else openDial(p) }
            }
            val label = TextView(this).apply {
                textSize = 11f
                setTextColor(MUTED)
                letterSpacing = 0.04f
                gravity = Gravity.CENTER
                text = p.short
            }
            val value = TextView(this).apply {
                textSize = 15f
                setTextColor(TEXT)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                text = "—"
                maxLines = 1
            }
            box.addView(label)
            box.addView(value)
            val lp = LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                marginStart = dp(3f)
                marginEnd = dp(3f)
            }
            row.addView(box, lp)
            chipBoxes[p] = box
            chipLabels[p] = label
            chipValues[p] = value
        }
        paintChipBackgrounds()
    }

    private fun wireListeners() {
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                tryStart()
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }

        btnSettings.setOnClickListener { openSettings() }
        pillFormat.setOnClickListener { openSettings() }
        pillCodec.setOnClickListener { openSettings() }
        pillProfile.setOnClickListener { openSettings() }

        btnStab.setOnClickListener {
            settings.stabilization = !settings.stabilization
            camera.applyRepeating()
            refreshPills()
            toast(if (settings.stabilization) "Estabilización activada" else "Estabilización apagada")
        }

        btnRecord.setOnClickListener {
            if (camera.isRecording) {
                camera.stopRecording()
            } else if (camera.startRecording()) {
                recordStart = SystemClock.elapsedRealtime()
                updateRecordingUi(true)
            }
        }

        btnGallery.setOnClickListener {
            val uri = lastVideo
            if (uri == null) {
                toast("Aún no hay videos")
            } else {
                try {
                    startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    )
                } catch (e: Exception) {
                    toast("No encontré una app para ver el video")
                }
            }
        }

        btnFlip.setOnClickListener {
            if (camera.isRecording) {
                toast("Detén la grabación para cambiar de cámara")
                return@setOnClickListener
            }
            closeDial()
            camera.stop()
            camera.useFront = !camera.useFront
            camera.manual.afManual = false
            tryStart()
        }

        errorText.setOnClickListener { errorText.visibility = View.GONE }

        btnDone.setOnClickListener { closeDial() }
        ruler.onChange = { i -> onRulerChange(i) }

        btnAuto.setOnClickListener {
            val p = openParam ?: return@setOnClickListener
            val m = camera.manual
            when (p) {
                Param.ISO, Param.SHUTTER -> {
                    if (m.aeManual) {
                        m.aeManual = false
                    } else {
                        seedExposure()
                        m.aeManual = true
                    }
                    camera.applyRepeating()
                }
                Param.FOCUS -> {
                    if (m.afManual) {
                        m.afManual = false
                    } else {
                        m.afManual = true
                        m.focusDiopters = liveFocus
                    }
                    camera.applyRepeating()
                }
                Param.WB -> {
                    if (m.wbMode != WbMode.AUTO) {
                        m.wbMode = WbMode.AUTO
                        camera.applyRepeating()
                    } else {
                        camera.setWbKelvin(m.kelvin)
                    }
                }
                Param.EV -> {}
            }
            openDial(p)
        }

        btnLock.setOnClickListener {
            val p = openParam ?: return@setOnClickListener
            val m = camera.manual
            when (p) {
                Param.ISO, Param.SHUTTER -> {
                    seedExposure()
                    m.aeManual = true
                    camera.applyRepeating()
                }
                Param.FOCUS -> {
                    m.afManual = true
                    m.focusDiopters = liveFocus
                    camera.applyRepeating()
                }
                Param.WB -> {
                    if (!camera.lockWhiteBalance()) toast("Espera un momento a que la cámara mida el color")
                }
                Param.EV -> {}
            }
            openDial(p)
        }
    }

    // ---------------------------------------------------------------- cámara -> pantalla

    override fun onCameraReady(info: CamInfo) {
        errorText.visibility = View.GONE
        computeValueLists(info)
        refreshChips()
        refreshPills()
        refreshFree()
        openParam?.let { openDial(it) }
        if (settingsScroll.visibility == View.VISIBLE) buildSettings()
    }

    override fun onLiveValues(iso: Int, exposureNs: Long, focusDiopters: Float) {
        liveIso = iso
        liveExp = exposureNs
        liveFocus = focusDiopters
        refreshChips()
        val p = openParam ?: return
        if (isAuto(p)) {
            ruler.setIndexSilently(rulerIndexFor(p))
            dialValue.text = chipValues[p]?.text
        }
    }

    override fun onCameraError(message: String) {
        showError(message)
    }

    override fun onRecordingStopped(uri: Uri?) {
        updateRecordingUi(false)
        if (uri != null) {
            lastVideo = uri
            loadThumb(uri)
            toast("Video guardado en Películas/CamaraPro")
        } else {
            toast("La grabación fue muy corta y no se guardó")
        }
    }

    private fun computeValueLists(info: CamInfo) {
        val isoAll = listOf(
            50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600,
            2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800
        )
        val lo = info.isoRange.lower
        val hi = info.isoRange.upper
        isoValues = isoAll.filter { it in lo..hi }.ifEmpty { listOf(lo, hi) }
        computeShutter(info)
        val step = info.evStep.toDouble()
        val perThird = if (step > 0) max(1, (1.0 / 3 / step).roundToInt()) else 1
        evValues = (info.evRange.lower..info.evRange.upper).filter { it % perThird == 0 }.ifEmpty { listOf(0) }
        focusValues = if (info.minFocus > 0f) (0..50).map { info.minFocus * it / 50f } else listOf(0f)
    }

    private fun computeShutter(info: CamInfo) {
        val frame = 1_000_000_000L / camera.effectiveFps()
        val dens = listOf(
            24, 25, 30, 40, 48, 50, 60, 80, 100, 120, 125, 160, 200, 250, 320, 400, 500,
            640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000
        )
        val lo = info.exposureRange.lower
        val hi = info.exposureRange.upper
        shutterDens = dens.filter {
            val ns = 1_000_000_000L / it
            ns <= frame && ns >= lo && ns <= hi
        }.ifEmpty { listOf(60) }
    }

    private fun isAuto(p: Param): Boolean {
        val m = camera.manual
        return when (p) {
            Param.ISO, Param.SHUTTER -> !m.aeManual
            Param.EV -> false
            Param.FOCUS -> !m.afManual
            Param.WB -> m.wbMode == WbMode.AUTO
        }
    }

    private fun refreshChips() {
        val info = camera.info ?: return
        val m = camera.manual
        setChip(
            Param.ISO,
            if (m.aeManual) "${m.iso}" else if (liveIso > 0) "$liveIso" else "—",
            manual = m.aeManual, auto = !m.aeManual
        )
        setChip(
            Param.SHUTTER,
            if (m.aeManual) shutterLabel(m.exposureNs) else if (liveExp > 0) shutterLabel(liveExp) else "—",
            manual = m.aeManual, auto = !m.aeManual
        )
        setChip(
            Param.EV,
            if (m.aeManual) "—" else evLabel(m.evSteps, info),
            manual = !m.aeManual && m.evSteps != 0, auto = false
        )
        setChip(
            Param.FOCUS,
            when {
                info.minFocus <= 0f -> "Fijo"
                m.afManual -> focusLabel(m.focusDiopters)
                else -> "Auto"
            },
            manual = m.afManual, auto = !m.afManual && info.minFocus > 0f
        )
        setChip(
            Param.WB,
            when (m.wbMode) {
                WbMode.AUTO -> "Auto"
                WbMode.LOCKED -> "Fijo"
                WbMode.KELVIN -> "${m.kelvin}K"
            },
            manual = m.wbMode != WbMode.AUTO, auto = m.wbMode == WbMode.AUTO
        )
    }

    private fun setChip(p: Param, value: String, manual: Boolean, auto: Boolean) {
        chipLabels[p]?.text = if (auto) "${p.short} · A" else p.short
        chipValues[p]?.text = value
        chipValues[p]?.setTextColor(if (manual) ACCENT else TEXT)
    }

    private fun paintChipBackgrounds() {
        for ((p, box) in chipBoxes) {
            box.background = if (p == openParam) {
                rounded(0x1FFFFFFF, dpf(12f), dp(1f), ACCENT)
            } else {
                rounded(0x12FFFFFF, dpf(12f), dp(1f), 0x1AFFFFFF)
            }
        }
    }

    private fun shutterLabel(ns: Long): String {
        if (ns <= 0) return "—"
        if (ns >= 1_000_000_000L) return String.format(Locale.US, "%.1fs", ns / 1e9)
        return "1/${(1e9 / ns).roundToInt()}"
    }

    private fun evLabel(steps: Int, info: CamInfo): String {
        val v = steps * info.evStep.toDouble()
        return if (abs(v) < 0.05) "0.0" else String.format(Locale.US, "%+.1f", v)
    }

    private fun focusLabel(d: Float): String {
        if (d <= 0.001f) return "∞"
        val m = 1f / d
        return if (m >= 1f) String.format(Locale.US, "%.1f m", m) else "${(m * 100).roundToInt()} cm"
    }

    private fun nearestIndex(values: List<Double>, v: Double): Int {
        var best = 0
        var bestD = Double.MAX_VALUE
        for (i in values.indices) {
            val d = abs(values[i] - v)
            if (d < bestD) {
                bestD = d
                best = i
            }
        }
        return best
    }

    private fun rulerIndexFor(p: Param): Int {
        val m = camera.manual
        return when (p) {
            Param.ISO -> nearestIndex(
                isoValues.map { it.toDouble() },
                (if (m.aeManual || liveIso <= 0) m.iso else liveIso).toDouble()
            )
            Param.SHUTTER -> nearestIndex(
                shutterDens.map { 1e9 / it },
                (if (m.aeManual || liveExp <= 0) m.exposureNs else liveExp).toDouble()
            )
            Param.EV -> nearestIndex(evValues.map { it.toDouble() }, m.evSteps.toDouble())
            Param.FOCUS -> nearestIndex(
                focusValues.map { it.toDouble() },
                (if (m.afManual) m.focusDiopters else liveFocus).toDouble()
            )
            Param.WB -> nearestIndex(wbValues.map { it.toDouble() }, m.kelvin.toDouble())
        }
    }

    // ---------------------------------------------------------------- rueda

    private fun openDial(p: Param) {
        val info = camera.info ?: return
        openParam = p
        dialPanel.visibility = View.VISIBLE
        dialTitle.text = p.title
        val labels = when (p) {
            Param.ISO -> isoValues.map { "$it" }
            Param.SHUTTER -> shutterDens.map { "1/$it" }
            Param.EV -> evValues.map { evLabel(it, info) }
            Param.FOCUS -> focusValues.map { focusLabel(it) }
            Param.WB -> wbValues.map { "${it}K" }
        }
        val every = when (p) {
            Param.FOCUS, Param.WB -> 10
            else -> 3
        }
        ruler.setData(labels, rulerIndexFor(p), every)
        refreshChips()
        paintChipBackgrounds()
        refreshDialHeader()
    }

    private fun closeDial() {
        openParam = null
        dialPanel.visibility = View.GONE
        paintChipBackgrounds()
    }

    private fun refreshDialHeader() {
        val p = openParam ?: return
        val info = camera.info ?: return
        val m = camera.manual
        val auto = isAuto(p)
        val canAuto = p != Param.EV && !(p == Param.FOCUS && info.minFocus <= 0f)
        btnAuto.visibility = if (canAuto) View.VISIBLE else View.GONE
        btnAuto.background = if (auto) rounded(ACCENT, dpf(22f)) else rounded(0x14FFFFFF, dpf(22f))
        btnAuto.setTextColor(if (auto) BG else SOFT)
        btnLock.visibility = if (canAuto && auto) View.VISIBLE else View.GONE
        ruler.rulerEnabled = !(p == Param.EV && m.aeManual) && !(p == Param.FOCUS && info.minFocus <= 0f)
        dialValue.text = chipValues[p]?.text
        dialValue.setTextColor(if (auto || (p == Param.EV && m.evSteps == 0)) TEXT else ACCENT)
        dialHint.text = when {
            p == Param.EV && m.aeManual -> "El EV solo aplica con ISO y velocidad en automático"
            p == Param.FOCUS && info.minFocus <= 0f -> "Esta cámara tiene enfoque fijo"
            p == Param.WB && m.wbMode == WbMode.LOCKED -> "Balance fijado · desliza para elegir Kelvin"
            auto -> "Automático · desliza para fijar un valor o toca el candado"
            else -> "Desliza para ajustar · vibra en cada paso"
        }
    }

    private fun onRulerChange(i: Int) {
        val p = openParam ?: return
        val m = camera.manual
        when (p) {
            Param.ISO -> {
                if (!m.aeManual) seedExposure()
                m.iso = isoValues[i]
                m.aeManual = true
                camera.applyRepeating()
            }
            Param.SHUTTER -> {
                if (!m.aeManual) seedExposure()
                m.exposureNs = 1_000_000_000L / shutterDens[i]
                m.aeManual = true
                camera.applyRepeating()
            }
            Param.EV -> {
                if (m.aeManual) return
                m.evSteps = evValues[i]
                camera.applyRepeating()
            }
            Param.FOCUS -> {
                m.afManual = true
                m.focusDiopters = focusValues[i]
                camera.applyRepeating()
            }
            Param.WB -> camera.setWbKelvin(wbValues[i])
        }
        refreshChips()
        refreshDialHeader()
    }

    /** Al pasar a manual, arranca desde lo que la cámara estaba usando. */
    private fun seedExposure() {
        val m = camera.manual
        if (liveIso > 0) m.iso = isoValues[nearestIndex(isoValues.map { it.toDouble() }, liveIso.toDouble())]
        if (liveExp > 0) {
            m.exposureNs = 1_000_000_000L / shutterDens[nearestIndex(shutterDens.map { 1e9 / it }, liveExp.toDouble())]
        }
    }

    // ---------------------------------------------------------------- barra superior y medidores

    private fun refreshPills() {
        val size = camera.videoSize()
        val res = if (size == CamInfo.UHD) "4K" else "1080p"
        pillFormat.text = "$res · ${camera.effectiveFps()}"
        pillCodec.text = "${if (settings.hevc) "HEVC" else "H.264"} · ${settings.bitrateMbps} Mbps"
        pillProfile.text = settings.profile.label
        btnStab.imageTintList = ColorStateList.valueOf(if (settings.stabilization) ACCENT else TEXT)
    }

    private fun refreshOverlays() {
        overlay.grid = settings.grid
        histogram.visibility = if (settings.histogram) View.VISIBLE else View.INVISIBLE
        if (!settings.zebras) overlay.setZebra(null, 0, 0)
    }

    private fun refreshFree() {
        try {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            val bytesPerSec = (settings.bitrateMbps * 1_000_000L + 256_000L) / 8
            val mins = stat.availableBytes / bytesPerSec / 60
            freeSpace.text = if (mins >= 60) "${mins / 60} h ${mins % 60} min libres" else "$mins min libres"
        } catch (e: Exception) {
            freeSpace.text = ""
        }
    }

    private fun updateRecordingUi(rec: Boolean) {
        btnRecord.recording = rec
        audioMeter.visibility = if (rec && settings.audioMeter) View.VISIBLE else View.GONE
        timer.setTextColor(if (rec) REC else TEXT)
        if (!rec) {
            timer.text = "00:00:00"
            refreshFree()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            sampleFrame()
            if (camera.isRecording) {
                val s = (SystemClock.elapsedRealtime() - recordStart) / 1000
                timer.text = String.format(Locale.US, "%02d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                val amp = camera.amplitude()
                audioMeter.level =
                    if (amp <= 0) 0f else ((20 * log10(amp / 32767.0) + 50) / 50).toFloat().coerceIn(0f, 1f)
                freeTick++
                if (freeTick % 25 == 0) refreshFree()
            }
            ui.postDelayed(this, 200)
        }
    }

    private fun sampleFrame() {
        if (!texture.isAvailable || (!settings.histogram && !settings.zebras)) return
        try {
            texture.getBitmap(sampleBitmap)
        } catch (e: Exception) {
            return
        }
        sampleBitmap.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        val bins = IntArray(64)
        val hot = if (settings.zebras) BooleanArray(pixels.size) else null
        for (i in pixels.indices) {
            val c = pixels[i]
            val y = (((c shr 16) and 0xFF) * 54 + ((c shr 8) and 0xFF) * 183 + (c and 0xFF) * 19) shr 8
            bins[(y shr 2).coerceIn(0, 63)]++
            if (hot != null && y >= 242) hot[i] = true
        }
        if (settings.histogram) histogram.setBins(bins)
        overlay.setZebra(hot, sampleW, sampleH)
    }

    // ---------------------------------------------------------------- ajustes

    private fun openSettings() {
        buildSettings()
        settingsScroll.visibility = View.VISIBLE
        settingsScroll.scrollTo(0, 0)
    }

    private fun closeSettings() {
        settingsScroll.visibility = View.GONE
    }

    private fun changeFormat(block: () -> Unit) {
        if (camera.isRecording) {
            toast("Detén la grabación para cambiar el formato")
            buildSettings()
            return
        }
        block()
        camera.rebuildSession()
        refreshPills()
        refreshFree()
        buildSettings()
    }

    private fun changeImage(block: () -> Unit) {
        block()
        camera.applyRepeating()
        refreshPills()
    }

    private fun buildSettings() {
        val c = settingsContent
        c.removeAllViews()
        val info = camera.info

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
        }
        val back = ImageButton(this).apply {
            setImageResource(R.drawable.ic_back)
            background = null
            contentDescription = "Volver a la cámara"
            setOnClickListener { closeSettings() }
        }
        header.addView(back, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        header.addView(TextView(this).apply {
            text = "Ajustes de video"
            textSize = 19f
            setTextColor(TEXT)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(6f), 0, 0, 0)
        })
        c.addView(header)

        // Formato
        section("FORMATO")
        val formato = card()
        val uhdOk = info?.supportsSize(CamInfo.UHD) ?: true
        addRow(formato, segRow(
            "Resolución", listOf("4K", "1080p"), if (settings.uhd && uhdOk) 0 else 1,
            enabled = listOf(uhdOk, true)
        ) { i -> changeFormat { settings.uhd = i == 0 } })
        val size = camera.videoSize()
        val fpsOpts = listOf(24, 30, 60)
        addRow(formato, segRow(
            "Cuadros por seg.", fpsOpts.map { "$it" },
            fpsOpts.indexOf(camera.effectiveFps()).coerceAtLeast(0),
            enabled = fpsOpts.map { info?.supportsFps(size, it) ?: true },
            sub = if (info != null && !info.supportsFps(size, 60)) "60 solo en 1080p" else null
        ) { i -> changeFormat { settings.fps = fpsOpts[i] } })
        addRow(formato, segRow("Códec", listOf("HEVC", "H.264"), if (settings.hevc) 0 else 1) { i ->
            changeFormat { settings.hevc = i == 0 }
        })
        addRow(formato, sliderRow(
            "Bitrate", 20, 150, settings.bitrateMbps, { "$it Mbps" },
            "Más bitrate = más detalle y archivos más pesados"
        ) { v ->
            settings.bitrateMbps = v
            refreshPills()
            refreshFree()
        })
        c.addView(formato)

        // Imagen
        section("IMAGEN")
        val imagen = card()
        val curveOk = info?.manualPost ?: true
        addRow(imagen, segRow(
            "Perfil de color", Profile.values().map { it.label }, settings.profile.ordinal,
            enabled = Profile.values().map { it == Profile.ESTANDAR || curveOk },
            sub = "Natural: contraste suave, sin exagerar. Plano: para corregir color después. Estándar: el de la cámara.",
            stacked = true
        ) { i -> changeImage { settings.profile = Profile.values()[i] } })
        val satSub = when {
            info == null -> null
            info.satKey != null -> "100% = sin cambios"
            else -> "Se aplica con el balance de blancos fijo (candado) o en Kelvin"
        }
        addRow(imagen, sliderRow("Saturación", 0, 150, settings.saturation, { "$it%" }, satSub) { v ->
            changeImage { settings.saturation = v }
        })
        val levels = Level.values()
        addRow(imagen, segRow(
            "Nitidez", levels.map { it.label }, settings.sharpness.ordinal,
            enabled = levels.map { true }
        ) { i -> changeImage { settings.sharpness = levels[i] } })
        addRow(imagen, segRow(
            "Reducción de ruido", levels.map { it.label }, settings.noise.ordinal
        ) { i -> changeImage { settings.noise = levels[i] } })
        c.addView(imagen)

        // Ayudas
        section("AYUDAS EN PANTALLA")
        val ayudas = card()
        addRow(ayudas, switchRow("Histograma", null, settings.histogram) {
            settings.histogram = it
            refreshOverlays()
        })
        addRow(ayudas, switchRow("Zebras", "Marca zonas quemadas", settings.zebras) {
            settings.zebras = it
            refreshOverlays()
        })
        addRow(ayudas, switchRow("Cuadrícula", null, settings.grid) {
            settings.grid = it
            refreshOverlays()
        })
        addRow(ayudas, switchRow("Nivel de audio", "Se muestra mientras grabas", settings.audioMeter) {
            settings.audioMeter = it
            updateRecordingUi(camera.isRecording)
        })
        c.addView(ayudas)

        // Estabilización
        section("ESTABILIZACIÓN")
        val estab = card()
        addRow(estab, switchRow("Estabilización de video", "Recorta un poco el encuadre", settings.stabilization) {
            changeImage { settings.stabilization = it }
        })
        c.addView(estab)

        // Diagnóstico
        section("DIAGNÓSTICO")
        val diag = card()
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (e: Exception) {
            "?"
        }
        val diagText = if (info == null) {
            "La cámara aún no está lista."
        } else {
            val level = when (info.hardwareLevel) {
                3 -> "LEVEL_3"
                1 -> "FULL"
                0 -> "LIMITED"
                2 -> "LEGACY"
                4 -> "EXTERNAL"
                else -> "${info.hardwareLevel}"
            }
            "Cámara ${if (info.front) "frontal" else "trasera"} (ID ${info.id}) · $level\n" +
                "Control manual del sensor: ${yes(info.manualSensor)}\n" +
                "Curva de tono: ${yes(info.manualPost)} (${info.maxCurvePoints} puntos)\n" +
                "Calibración de color para Kelvin: ${yes(info.calib.ok)}\n" +
                "Saturación del sistema: ${yes(info.satKey != null)}\n" +
                "ISO ${info.isoRange.lower}–${info.isoRange.upper}\n" +
                "Versión $version"
        }
        addRow(diag, TextView(this).apply {
            text = diagText
            textSize = 12f
            setTextColor(MUTED)
            setLineSpacing(0f, 1.3f)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        })
        c.addView(diag)
    }

    private fun yes(b: Boolean) = if (b) "sí" else "no"

    private fun section(title: String) {
        settingsContent.addView(TextView(this).apply {
            text = title
            textSize = 12f
            setTextColor(MUTED)
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.06f
            setPadding(dp(28f), dp(20f), dp(28f), dp(8f))
        })
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(CARD, dpf(16f))
        layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply {
            marginStart = dp(12f)
            marginEnd = dp(12f)
        }
    }

    private fun addRow(card: LinearLayout, row: View) {
        if (card.childCount > 0) {
            card.addView(View(this).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(MATCH, dp(1f)))
        }
        card.addView(row)
    }

    private fun segRow(
        label: String,
        options: List<String>,
        selected: Int,
        enabled: List<Boolean> = options.map { true },
        sub: String? = null,
        stacked: Boolean = false,
        onPick: (Int) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = if (stacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (stacked) Gravity.NO_GRAVITY else Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(TEXT)
        })
        if (sub != null) {
            texts.addView(TextView(this).apply {
                text = sub
                textSize = 12f
                setTextColor(MUTED)
            })
        }
        row.addView(
            texts,
            if (stacked) LinearLayout.LayoutParams(MATCH, WRAP) else LinearLayout.LayoutParams(0, WRAP, 1f)
        )
        val seg = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(LINE, dpf(10f))
            setPadding(dp(3f), dp(3f), dp(3f), dp(3f))
        }
        val buttons = ArrayList<TextView>()
        val paint: (Int) -> Unit = { sel ->
            buttons.forEachIndexed { i, b ->
                val on = i == sel
                b.background = if (on) rounded(ACCENT, dpf(8f)) else null
                b.setTextColor(if (on) BG else if (enabled[i]) SOFT else 0x55D4D4D8)
            }
        }
        options.forEachIndexed { i, o ->
            val b = TextView(this).apply {
                text = o
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                setPadding(dp(10f), 0, dp(10f), 0)
                setOnClickListener {
                    if (enabled[i]) {
                        paint(i)
                        onPick(i)
                    } else {
                        toast("No disponible con esta configuración")
                    }
                }
            }
            buttons.add(b)
            seg.addView(
                b,
                if (stacked) LinearLayout.LayoutParams(0, dp(36f), 1f) else LinearLayout.LayoutParams(WRAP, dp(36f))
            )
        }
        paint(selected)
        val segLp = if (stacked) {
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10f) }
        } else {
            LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = dp(12f) }
        }
        row.addView(seg, segLp)
        return row
    }

    private fun sliderRow(
        label: String,
        min: Int,
        max: Int,
        value: Int,
        fmt: (Int) -> String,
        sub: String?,
        onChange: (Int) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(TEXT)
        }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val v = TextView(this).apply {
            text = fmt(value)
            textSize = 14f
            setTextColor(ACCENT)
            typeface = Typeface.DEFAULT_BOLD
        }
        top.addView(v)
        row.addView(top)
        val bar = SeekBar(this)
        bar.min = min
        bar.max = max
        bar.progress = value
        bar.progressTintList = ColorStateList.valueOf(ACCENT)
        bar.thumbTintList = ColorStateList.valueOf(ACCENT)
        bar.contentDescription = label
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                v.text = fmt(p)
                if (fromUser) onChange(p)
            }

            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        row.addView(bar, LinearLayout.LayoutParams(MATCH, dp(36f)))
        if (sub != null) {
            row.addView(TextView(this).apply {
                text = sub
                textSize = 12f
                setTextColor(MUTED)
            })
        }
        return row
    }

    private fun switchRow(label: String, sub: String?, on: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f), dp(8f), dp(10f), dp(8f))
            minimumHeight = dp(56f)
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(TEXT)
        })
        if (sub != null) {
            texts.addView(TextView(this).apply {
                text = sub
                textSize = 12f
                setTextColor(MUTED)
            })
        }
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        val sw = Switch(this).apply {
            isChecked = on
            contentDescription = label
            thumbTintList = ColorStateList(states, intArrayOf(0xFFFFFFFF.toInt(), SOFT))
            trackTintList = ColorStateList(states, intArrayOf(ACCENT, 0xFF3F3F46.toInt()))
            setOnCheckedChangeListener { _, checked -> onChange(checked) }
        }
        row.addView(sw)
        return row
    }

    // ---------------------------------------------------------------- galería y avisos

    private fun loadThumb(uri: Uri) {
        Thread {
            val bmp = try {
                contentResolver.loadThumbnail(uri, Size(160, 160), null)
            } catch (e: Exception) {
                null
            }
            if (bmp != null) ui.post { btnGallery.setImageBitmap(bmp) }
        }.start()
    }

    private fun loadLastVideo() {
        Thread {
            try {
                val col = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                contentResolver.query(
                    col,
                    arrayOf(MediaStore.Video.Media._ID),
                    "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf("%CamaraPro%"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { cur ->
                    if (cur.moveToFirst()) {
                        val uri = ContentUris.withAppendedId(col, cur.getLong(0))
                        ui.post { lastVideo = uri }
                        loadThumb(uri)
                    }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    private fun showError(msg: String) {
        errorText.text = "$msg\n(Toca para cerrar)"
        errorText.visibility = View.VISIBLE
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
