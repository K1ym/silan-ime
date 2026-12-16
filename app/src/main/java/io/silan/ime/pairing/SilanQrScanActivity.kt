package io.silan.ime.pairing

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.Palette
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight Camera2 + ZXing-core (Apache-2.0, zero GMS) QR scanner for Silan pairing links,
 * with built-in fallback to paste a pairing URL or enter server host + pairing code manually.
 *
 * CAMERA permission is requested only when the user taps scan (`MODE_SCAN` or the in-page scan
 * button), never eagerly on startup or in manual paste mode.
 */
class SilanQrScanActivity : Activity() {

    private var palette: Palette? = null
    private var isDarkTheme: Boolean = false
    private var scanModeActive: Boolean = false
    private var manualCodeEntry: Boolean = false
    private var requestedCameraPermissionThisSession: Boolean = false
    private var deliveredResult: Boolean = false

    private var cameraSection: FrameLayout? = null
    private var textureView: TextureView? = null
    private var cameraPlaceholder: LinearLayout? = null
    private var cameraPlaceholderText: TextView? = null
    private var cameraActionButton: Button? = null
    private var scanStatusText: TextView? = null

    private var pasteModeTab: TextView? = null
    private var manualModeTab: TextView? = null
    private var pasteLinkGroup: LinearLayout? = null
    private var manualCodeGroup: LinearLayout? = null
    private var linkInput: EditText? = null
    private var hostInput: EditText? = null
    private var codeInput: EditText? = null
    private var fallbackErrorText: TextView? = null

    private val qrDecoder = SilanQrDecoder()
    private val decodingFrame = AtomicBoolean(false)
    private var lastDecodeMs: Long = 0L

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSize: Size = Size(960, 720)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = Palette.of(this)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        palette = p
        isDarkTheme = isDark
        applySystemBars(p, isDark)

        val initialMode = intent?.getStringExtra(EXTRA_INITIAL_MODE) ?: MODE_SCAN
        scanModeActive = initialMode == MODE_SCAN

        setContentView(buildContentView(p, isDark))
        renderFallbackMode()

        if (scanModeActive) {
            if (hasCameraPermission()) {
                renderCameraPermissionUi()
            } else {
                // User explicitly tapped "扫码配对" to launch in scan mode.
                requestCameraPermissionNow()
            }
        } else {
            renderCameraPermissionUi()
        }
    }

    override fun onResume() {
        super.onResume()
        renderCameraPermissionUi()
        if (scanModeActive && hasCameraPermission()) {
            startCameraIfSurfaceReady()
        }
    }

    override fun onPause() {
        closeCamera()
        super.onPause()
    }

    override fun onDestroy() {
        closeCamera()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA_PERMISSION) {
            renderCameraPermissionUi()
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                scanModeActive = true
                startCameraIfSurfaceReady()
            }
        }
    }

    private fun buildContentView(p: Palette, isDark: Boolean): View {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        val backButton = TextView(this).apply {
            text = "取消"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.regular
            setTextColor(p.ink2)
            setPadding(dp(4f), dp(8f), dp(12f), dp(8f))
            setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
        val titleText = TextView(this).apply {
            text = "连接到我的 Silan"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = ImeTypefaces.medium
            setTextColor(p.ink)
            gravity = Gravity.CENTER
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            addView(backButton)
            addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            // Spacer to keep title centered.
            addView(View(context), LinearLayout.LayoutParams(dp(44f), dp(1f)))
        }

        val texView = TextureView(this).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                    if (scanModeActive && hasCameraPermission()) {
                        openCamera()
                    }
                }

                override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {}
                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                    closeCamera()
                    return true
                }

                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
            }
        }
        textureView = texView

        val reticleOverlay = ScanReticleView(this, p.accent)

        val placeholderMsg = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ImeTypefaces.regular
            setTextColor(p.ink2)
            gravity = Gravity.CENTER
            setPadding(dp(16f), 0, dp(16f), dp(12f))
        }
        cameraPlaceholderText = placeholderMsg

        val camActionBtn = Button(this).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.medium
            setTextColor(p.btnInk)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            stateListAnimator = null
            setPadding(dp(18f), dp(9f), dp(18f), dp(9f))
            background = pressableRoundedRect(
                normalColor = p.btn,
                pressedColor = blendAlpha(p.btn, if (isDark) 0.85f else 0.88f),
                borderColor = p.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { handleCameraActionClick() }
        }
        cameraActionButton = camActionBtn

        val placeholder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(20f), dp(16f), dp(20f))
            setBackgroundColor(p.fn)
            addView(placeholderMsg)
            addView(
                camActionBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        cameraPlaceholder = placeholder

        val camBox = FrameLayout(this).apply {
            clipToOutline = true
            background = roundedRect(
                fillColor = Color.BLACK,
                borderColor = p.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(12f),
            )
            addView(
                texView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                reticleOverlay,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            addView(
                placeholder,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        cameraSection = camBox

        val statusHint = TextView(this).apply {
            text = "将电脑端 Silan「设置 → 访问与共享」中的二维码对准框内"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(p.hintInk)
            gravity = Gravity.CENTER
            setPadding(0, dp(8f), 0, dp(16f))
        }
        scanStatusText = statusHint

        // Fallback mode switcher (Paste pairing link vs Manual host + code)
        val pasteTab = TextView(this).apply {
            text = "粘贴配对链接"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            setOnClickListener {
                manualCodeEntry = false
                renderFallbackMode()
            }
        }
        pasteModeTab = pasteTab

        val manualTab = TextView(this).apply {
            text = "输入地址与配对码"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(7f), dp(12f), dp(7f))
            setOnClickListener {
                manualCodeEntry = true
                renderFallbackMode()
            }
        }
        manualModeTab = manualTab

        val modeTrack = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val pad = dp(3f)
            setPadding(pad, pad, pad, pad)
            background = roundedRect(
                fillColor = p.fn,
                borderColor = p.fnBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(pasteTab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(manualTab, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val linkEdit = styledEditText(
            p = p,
            hint = "粘贴 https://…/pair#token=… 或 silan://pair?…",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            imeAction = EditorInfo.IME_ACTION_DONE,
        )
        linkInput = linkEdit

        val pasteClipboardBtn = Button(this).apply {
            text = "从剪贴板粘贴"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ImeTypefaces.regular
            setTextColor(p.ink)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            stateListAnimator = null
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            background = pressableRoundedRect(
                normalColor = p.fn,
                pressedColor = p.fnPressed,
                borderColor = p.fnBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { pasteFromClipboardIntoLink() }
        }

        val confirmLinkBtn = Button(this).apply {
            text = "确认配对"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.medium
            setTextColor(p.btnInk)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            stateListAnimator = null
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = pressableRoundedRect(
                normalColor = p.btn,
                pressedColor = blendAlpha(p.btn, if (isDark) 0.85f else 0.88f),
                borderColor = p.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { submitPastedLink() }
        }

        val pasteActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(pasteClipboardBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(10f)
            })
            addView(confirmLinkBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        val pasteGroup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                linkEdit,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
            addView(pasteActions)
        }
        pasteLinkGroup = pasteGroup

        val hostEdit = styledEditText(
            p = p,
            hint = "服务器地址，例如 https://mac.tailnet.ts.net",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            imeAction = EditorInfo.IME_ACTION_NEXT,
        )
        hostInput = hostEdit

        val codeEdit = styledEditText(
            p = p,
            hint = "一次性配对码（12 位字母数字）",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            imeAction = EditorInfo.IME_ACTION_DONE,
        )
        codeInput = codeEdit

        val confirmManualBtn = Button(this).apply {
            text = "确认配对"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.medium
            setTextColor(p.btnInk)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            stateListAnimator = null
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = pressableRoundedRect(
                normalColor = p.btn,
                pressedColor = blendAlpha(p.btn, if (isDark) 0.85f else 0.88f),
                borderColor = p.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { submitManualHostAndCode() }
        }

        val manualGroup = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                hostEdit,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
            addView(
                codeEdit,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
            addView(
                confirmManualBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
            )
        }
        manualCodeGroup = manualGroup

        val errorTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(p.errorInk)
            visibility = View.GONE
            setPadding(0, dp(8f), 0, 0)
        }
        fallbackErrorText = errorTv

        val fallbackCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = roundedRect(
                fillColor = p.key,
                borderColor = p.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(
                modeTrack,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12f)
                },
            )
            addView(pasteGroup)
            addView(manualGroup)
            addView(errorTv)
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(24f))
            addView(
                camBox,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(240f)),
            )
            addView(statusHint)
            addView(fallbackCard)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            setBackgroundColor(p.kb)
            addView(topBar)
            addView(
                ScrollView(context).apply {
                    addView(body)
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
        }
        return root
    }

    private fun renderFallbackMode() {
        val p = palette ?: return
        val density = resources.displayMetrics.density
        val dp = { v: Float -> (v * density).toInt() }
        val dpf = { v: Float -> v * density }

        pasteLinkGroup?.visibility = if (manualCodeEntry) View.GONE else View.VISIBLE
        manualCodeGroup?.visibility = if (manualCodeEntry) View.VISIBLE else View.GONE
        fallbackErrorText?.visibility = View.GONE

        fun styleTab(tv: TextView?, active: Boolean) {
            tv ?: return
            tv.typeface = if (active) ImeTypefaces.medium else ImeTypefaces.regular
            tv.setTextColor(if (active) p.ink else p.ink2)
            tv.background = if (active) {
                roundedRect(
                    fillColor = p.key,
                    borderColor = p.keyBorder,
                    borderWidthPx = dp(1f).coerceAtLeast(1),
                    radiusPx = dpf(6f),
                )
            } else {
                null
            }
        }
        styleTab(pasteModeTab, active = !manualCodeEntry)
        styleTab(manualModeTab, active = manualCodeEntry)
    }

    private fun renderCameraPermissionUi() {
        val placeholder = cameraPlaceholder ?: return
        val msg = cameraPlaceholderText ?: return
        val btn = cameraActionButton ?: return

        if (scanModeActive && hasCameraPermission()) {
            placeholder.visibility = View.GONE
            return
        }

        placeholder.visibility = View.VISIBLE
        if (!scanModeActive) {
            msg.text = "当前为手动输入模式 · 也可随时点下方开启相机扫码"
            btn.text = "打开相机扫码"
        } else if (requestedCameraPermissionThisSession &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        ) {
            msg.text = "未获得相机权限 · 请前往系统设置开启，或直接使用下方粘贴链接配对"
            btn.text = "前往系统设置"
        } else {
            msg.text = "需要相机权限以扫描 Silan 二维码，也可直接使用下方粘贴链接配对"
            btn.text = "授予相机权限"
        }
    }

    private fun handleCameraActionClick() {
        if (!scanModeActive) {
            scanModeActive = true
            if (hasCameraPermission()) {
                renderCameraPermissionUi()
                startCameraIfSurfaceReady()
            } else {
                requestCameraPermissionNow()
            }
            return
        }
        if (hasCameraPermission()) {
            renderCameraPermissionUi()
            startCameraIfSurfaceReady()
        } else if (requestedCameraPermissionThisSession &&
            !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
        ) {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                ),
            )
        } else {
            requestCameraPermissionNow()
        }
    }

    private fun hasCameraPermission(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCameraPermissionNow() {
        requestedCameraPermissionThisSession = true
        requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA_PERMISSION)
    }

    private fun pasteFromClipboardIntoLink() {
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = cm?.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        if (text.isEmpty()) {
            showFallbackError("剪贴板为空，请先在 Silan 复制配对链接")
            return
        }
        linkInput?.setText(text)
        fallbackErrorText?.visibility = View.GONE
    }

    private fun submitPastedLink() {
        val raw = linkInput?.text?.toString().orEmpty()
        deliverParseResult(SilanPairingUrlParser.parse(raw))
    }

    private fun submitManualHostAndCode() {
        val host = hostInput?.text?.toString().orEmpty()
        val code = codeInput?.text?.toString().orEmpty()
        deliverParseResult(SilanPairingUrlParser.parseManual(host, code))
    }

    private fun deliverParseResult(result: SilanPairingParseResult) {
        when (result) {
            is SilanPairingParseResult.Failure -> showFallbackError(result.error.userMessage)
            is SilanPairingParseResult.Success -> finishWithTarget(result.target)
        }
    }

    private fun showFallbackError(message: String) {
        fallbackErrorText?.apply {
            text = message
            visibility = View.VISIBLE
        }
    }

    private fun finishWithTarget(target: SilanPairingTarget) {
        if (deliveredResult) return
        deliveredResult = true
        closeCamera()
        val data = Intent().apply {
            putExtra(EXTRA_SERVER_BASE_URL, target.serverBaseUrl)
            putExtra(EXTRA_ONE_TIME_TOKEN, target.oneTimeToken)
            if (!target.label.isNullOrBlank()) {
                putExtra(EXTRA_LABEL, target.label)
            }
        }
        setResult(RESULT_OK, data)
        finish()
    }

    private fun startCameraIfSurfaceReady() {
        if (cameraDevice != null) return
        val tv = textureView ?: return
        if (tv.isAvailable) {
            openCamera()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (!hasCameraPermission() || cameraDevice != null) return
        val manager = getSystemService(CameraManager::class.java) ?: return
        val cameraId = selectCameraId(manager)
        if (cameraId == null) {
            scanStatusText?.text = "未检测到可用相机，请使用下方粘贴配对链接"
            cameraPlaceholder?.visibility = View.VISIBLE
            cameraPlaceholderText?.text = "当前设备无可用相机，请使用下方粘贴链接或输入配对码"
            cameraActionButton?.visibility = View.GONE
            return
        }

        previewSize = chooseYuvSize(manager, cameraId)
        startCameraThread()
        val handler = cameraHandler ?: return
        try {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        cameraDevice = device
                        createCaptureSession(device)
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                        cameraDevice = null
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        cameraDevice = null
                        runOnUiThread {
                            scanStatusText?.text = "相机启动失败，可使用下方粘贴配对链接"
                        }
                    }
                },
                handler,
            )
        } catch (_: SecurityException) {
            renderCameraPermissionUi()
        } catch (_: Exception) {
            scanStatusText?.text = "相机不可用，可使用下方粘贴配对链接"
        }
    }

    private fun selectCameraId(manager: CameraManager): String? {
        val ids = runCatching { manager.cameraIdList }.getOrNull() ?: return null
        var fallback: String? = null
        for (id in ids) {
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) return id
            if (fallback == null) fallback = id
        }
        return fallback
    }

    private fun chooseYuvSize(manager: CameraManager, cameraId: String): Size {
        val chars = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrNull()
        val map = chars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        if (sizes.isEmpty()) return Size(960, 720)
        // Prefer ~640..1280 width for crisp QR edges with fast ZXing decode (<30 ms).
        return sizes
            .filter { it.width in 480..1280 && it.height in 360..960 }
            .minByOrNull { kotlin.math.abs(it.width - 960) + kotlin.math.abs(it.height - 720) }
            ?: sizes.minByOrNull { kotlin.math.abs(it.width - 960) }
            ?: Size(960, 720)
    }

    private fun createCaptureSession(device: CameraDevice) {
        val surfaceTexture = textureView?.surfaceTexture ?: return
        val handler = cameraHandler ?: return
        surfaceTexture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(surfaceTexture)

        val reader = ImageReader.newInstance(
            previewSize.width,
            previewSize.height,
            ImageFormat.YUV_420_888,
            2,
        )
        reader.setOnImageAvailableListener({ r -> processCameraImage(r) }, handler)
        imageReader = reader

        val requestBuilder = try {
            device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(previewSurface)
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
        } catch (_: Exception) {
            return
        }

        @Suppress("DEPRECATION")
        try {
            device.createCaptureSession(
                listOf(previewSurface, reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return
                        captureSession = session
                        runCatching {
                            session.setRepeatingRequest(requestBuilder.build(), null, handler)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        runOnUiThread {
                            scanStatusText?.text = "相机预览配置失败，可使用下方粘贴配对链接"
                        }
                    }
                },
                handler,
            )
        } catch (_: Exception) {
            runOnUiThread {
                scanStatusText?.text = "相机预览启动失败，可使用下方粘贴配对链接"
            }
        }
    }

    private fun processCameraImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return

        try {
            if (deliveredResult) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastDecodeMs < DECODE_INTERVAL_MS) return
            if (!decodingFrame.compareAndSet(false, true)) return
            lastDecodeMs = now
            try {
                val luma = extractLumaPlane(image)
                val decoded = qrDecoder.decodeLuma(luma, image.width, image.height) ?: return
                when (val parsed = SilanPairingUrlParser.parse(decoded)) {
                    is SilanPairingParseResult.Success -> {
                        runOnUiThread { finishWithTarget(parsed.target) }
                    }
                    is SilanPairingParseResult.Failure -> {
                        runOnUiThread {
                            scanStatusText?.text = "识别到二维码但不是有效的 Silan 配对链接"
                        }
                    }
                }
            } finally {
                decodingFrame.set(false)
            }
        } finally {
            image.close()
        }
    }

    private fun extractLumaPlane(image: Image): ByteArray {
        val plane = image.planes[0]
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val buffer = plane.buffer
        buffer.rewind()
        val out = ByteArray(width * height)
        if (pixelStride == 1 && rowStride == width) {
            buffer.get(out, 0, out.size)
            return out
        }
        val rowBuffer = ByteArray(rowStride)
        for (row in 0 until height) {
            val remaining = buffer.remaining()
            val toRead = minOf(rowStride, remaining)
            if (toRead <= 0) break
            buffer.get(rowBuffer, 0, toRead)
            val dstOffset = row * width
            if (pixelStride == 1) {
                System.arraycopy(rowBuffer, 0, out, dstOffset, minOf(width, toRead))
            } else {
                var col = 0
                var srcIdx = 0
                while (col < width && srcIdx < toRead) {
                    out[dstOffset + col] = rowBuffer[srcIdx]
                    col++
                    srcIdx += pixelStride
                }
            }
        }
        return out
    }

    private fun startCameraThread() {
        if (cameraThread != null) return
        val thread = HandlerThread("SilanQrCamera").apply { start() }
        cameraThread = thread
        cameraHandler = Handler(thread.looper)
    }

    private fun closeCamera() {
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { imageReader?.close() }
        imageReader = null
        val thread = cameraThread
        cameraThread = null
        cameraHandler = null
        if (thread != null) {
            thread.quitSafely()
        }
    }

    private fun styledEditText(
        p: Palette,
        hint: String,
        inputTypeFlags: Int,
        imeAction: Int,
    ): EditText {
        val density = resources.displayMetrics.density
        val dp = { v: Float -> (v * density).toInt() }
        val dpf = { v: Float -> v * density }
        return EditText(this).apply {
            this.hint = hint
            isSingleLine = true
            inputType = inputTypeFlags
            imeOptions = imeAction
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.regular
            setTextColor(p.ink)
            setHintTextColor(p.hintInk)
            minHeight = dp(44f)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedRect(
                fillColor = p.kb,
                borderColor = p.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        }
    }

    private fun applySystemBars(p: Palette, isDark: Boolean) {
        @Suppress("DEPRECATION")
        window.statusBarColor = p.kb
        @Suppress("DEPRECATION")
        window.navigationBarColor = p.kb
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.post {
                val flags = if (isDark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                window.insetsController?.setSystemBarsAppearance(
                    flags,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                )
            }
        }
    }

    private fun roundedRect(
        fillColor: Int,
        borderColor: Int,
        borderWidthPx: Int,
        radiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (borderColor != 0 && borderWidthPx > 0) {
            setStroke(borderWidthPx, borderColor)
        }
    }

    private fun pressableRoundedRect(
        normalColor: Int,
        pressedColor: Int,
        borderColor: Int,
        borderWidthPx: Int,
        radiusPx: Float,
    ): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            roundedRect(pressedColor, borderColor, borderWidthPx, radiusPx),
        )
        addState(
            intArrayOf(),
            roundedRect(normalColor, borderColor, borderWidthPx, radiusPx),
        )
    }

    private fun blendAlpha(color: Int, alphaScale: Float): Int {
        val a = ((Color.alpha(color) * alphaScale).toInt()).coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    companion object {
        const val EXTRA_INITIAL_MODE = "initial_mode"
        const val MODE_SCAN = "scan"
        const val MODE_MANUAL = "manual"

        const val EXTRA_SERVER_BASE_URL = "server_base_url"
        const val EXTRA_ONE_TIME_TOKEN = "one_time_token"
        const val EXTRA_LABEL = "label"

        private const val REQ_CAMERA_PERMISSION = 4101
        private const val DECODE_INTERVAL_MS = 150L

        fun intentForScan(context: Context): Intent =
            Intent(context, SilanQrScanActivity::class.java).apply {
                putExtra(EXTRA_INITIAL_MODE, MODE_SCAN)
            }

        fun intentForManual(context: Context): Intent =
            Intent(context, SilanQrScanActivity::class.java).apply {
                putExtra(EXTRA_INITIAL_MODE, MODE_MANUAL)
            }

        fun extractTarget(data: Intent?): SilanPairingTarget? {
            if (data == null) return null
            val baseUrl = data.getStringExtra(EXTRA_SERVER_BASE_URL)?.trim().orEmpty()
            val token = data.getStringExtra(EXTRA_ONE_TIME_TOKEN)?.trim().orEmpty()
            if (baseUrl.isEmpty() || token.isEmpty()) return null
            val label = data.getStringExtra(EXTRA_LABEL)?.trim()?.takeIf { it.isNotEmpty() }
            return SilanPairingTarget(
                serverBaseUrl = baseUrl,
                oneTimeToken = token,
                label = label,
            )
        }
    }
}

private class ScanReticleView(
    context: Context,
    accentColor: Int,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val scrimPaint = Paint().apply {
        color = 0x55000000
        style = Paint.Style.FILL
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accentColor
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val box = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val side = minOf(w, h) * 0.68f
        val left = (w - side) / 2f
        val top = (h - side) / 2f
        val right = left + side
        val bottom = top + side
        box.set(left, top, right, bottom)

        // Subtle darkened bands outside reticle.
        canvas.drawRect(0f, 0f, w, top, scrimPaint)
        canvas.drawRect(0f, bottom, w, h, scrimPaint)
        canvas.drawRect(0f, top, left, bottom, scrimPaint)
        canvas.drawRect(right, top, w, bottom, scrimPaint)

        // Corner brackets.
        val corner = 20f * density
        canvas.drawLine(left, top, left + corner, top, framePaint)
        canvas.drawLine(left, top, left, top + corner, framePaint)
        canvas.drawLine(right - corner, top, right, top, framePaint)
        canvas.drawLine(right, top, right, top + corner, framePaint)
        canvas.drawLine(left, bottom - corner, left, bottom, framePaint)
        canvas.drawLine(left, bottom, left + corner, bottom, framePaint)
        canvas.drawLine(right, bottom - corner, right, bottom, framePaint)
        canvas.drawLine(right - corner, bottom, right, bottom, framePaint)
    }
}
