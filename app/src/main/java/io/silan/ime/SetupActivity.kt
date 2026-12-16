package io.silan.ime

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import io.silan.ime.ai.AiCallHandle
import io.silan.ime.ai.AiEndpointConfig
import io.silan.ime.ai.AiError
import io.silan.ime.ai.AiMetricsLogger
import io.silan.ime.ai.AiPrefs
import io.silan.ime.ai.AiProviderPreset
import io.silan.ime.ai.OpenAiCompatBackend
import io.silan.ime.ai.SecretStore
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanPairingPrefs
import io.silan.ime.pairing.SilanPairingSectionView
import io.silan.ime.pairing.SilanPairingStatus
import io.silan.ime.pairing.SilanPairingTarget
import io.silan.ime.pairing.SilanPairingUiState
import io.silan.ime.pairing.SilanPairingUiStatus
import io.silan.ime.pairing.SilanQrScanActivity
import io.silan.ime.rime.RimeEngine
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import io.silan.ime.voice.MicPermissionUiState
import io.silan.ime.voice.VoiceDownloadState
import io.silan.ime.voice.VoiceModelDownloader
import io.silan.ime.voice.VoiceModelManifest
import io.silan.ime.voice.VoicePermissionState
import io.silan.ime.voice.VoicePermissionStatus
import io.silan.ime.voice.VoicePrefs
import io.silan.ime.voice.VoiceRuntime
import io.silan.ime.voice.VoiceSettingsSectionView
import io.silan.ime.voice.VoiceSettingsUiState

/** Launcher screen: enable the keyboard, switch to it, try it, adjust feel/engine/AI settings, and warm up the dictionary. */
class SetupActivity : Activity() {
    private var fuzzyRow: LinearLayout? = null
    private var fuzzySubtitle: TextView? = null
    private var fuzzySwitch: Switch? = null
    private var updatingFuzzySwitch = false

    private var selectedPreset: AiProviderPreset = AiProviderPreset.DEFAULT
    private var aiStatusBadge: TextView? = null
    private var aiPresetValue: TextView? = null
    private var aiApiKeySavedLabel: TextView? = null
    private var aiApiKeyInput: EditText? = null
    private var aiBaseUrlInput: EditText? = null
    private var aiModelInput: EditText? = null
    private var aiTestButton: Button? = null
    private var aiClearKeyButton: Button? = null
    private var aiTestStatus: TextView? = null
    private var aiCompletionSwitch: Switch? = null
    private var updatingCompletionSwitch: Boolean = false
    private var activeHealthCheck: AiCallHandle? = null
    private var pairingSection: SilanPairingSectionView? = null
    private var pairingPrefs: SilanPairingPrefs? = null
    private var pairingAuthClient: SilanAuthClient? = null
    private val pairingExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var pairingInFlight: Boolean = false
    private var pairingTestingLatency: Boolean = false
    private var pairingErrorMessage: String? = null
    private var pairingStatusMessage: String? = null
    private var voiceSection: VoiceSettingsSectionView? = null
    private var voiceDownloader: VoiceModelDownloader? = null
    private var voiceDownloadListener: ((VoiceDownloadState) -> Unit)? = null
    private var isDarkTheme: Boolean = false
    private var currentPalette: Palette? = null
    private var isDestroyedFlag: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Palette.of(this)
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        currentPalette = palette
        isDarkTheme = isDark
        isDestroyedFlag = false
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        applySystemBars(palette, isDark)

        val status = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setPadding(0, dp(8f), 0, dp(20f))
            text = if (RimeEngine.ready) "词库已就绪" else "正在准备词库，第一次大约需要半分钟…"
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                ImageView(context).apply {
                    setImageResource(R.drawable.silan_mark)
                    contentDescription = "Silan"
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                LinearLayout.LayoutParams(dp(26f), dp(26f)).apply { marginEnd = dp(10f) },
            )
            addView(
                TextView(context).apply {
                    text = getString(R.string.app_name)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
            )
        }

        val primaryButton = Button(this).apply {
            text = "1. 在系统设置里启用 Silan 输入法"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.btnInk)
            minHeight = dp(46f)
            minimumHeight = dp(46f)
            stateListAnimator = null
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = pressableRoundedRect(
                normalColor = palette.btn,
                pressedColor = blendAlpha(palette.btn, if (isDark) 0.85f else 0.88f),
                borderColor = palette.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        }

        val secondaryButton = Button(this).apply {
            text = "2. 切换到 Silan 输入法"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
            minHeight = dp(46f)
            minimumHeight = dp(46f)
            stateListAnimator = null
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        }

        val tryInput = EditText(this).apply {
            hint = "3. 在这里试试打字"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            setHintTextColor(palette.hintInk)
            minHeight = dp(46f)
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        }

        val divider = View(this).apply {
            setBackgroundColor(palette.candDivider)
        }

        val fuzzySub = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, 0)
        }
        val fuzzyToggle = Switch(this).apply {
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    if (isDark) palette.btn else palette.key,
                    if (isDark) palette.fnInk else palette.key,
                ),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    palette.accent,
                    if (isDark) palette.keyPressed else palette.fnPressed,
                ),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (updatingFuzzySwitch) return@setOnCheckedChangeListener
                if (!RimeEngine.ready) {
                    syncFuzzyPinyinUi(loadFailed = false)
                    return@setOnCheckedChangeListener
                }
                if (!RimeEngine.setFuzzyPinyin(isChecked)) {
                    syncFuzzyPinyinUi(loadFailed = false)
                }
            }
        }
        val fuzzyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16f), 0, dp(8f))
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = "模糊音"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(fuzzySub)
            }
            addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12f)
            })
            addView(fuzzyToggle)
        }
        fuzzyRow = fuzzyContainer
        fuzzySubtitle = fuzzySub
        fuzzySwitch = fuzzyToggle

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(28f), dp(20f), dp(28f))
            addView(headerRow)
            addView(status)
            addView(
                primaryButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(10f) },
            )
            addView(
                secondaryButton,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(12f) },
            )
            addView(
                tryInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
            addView(
                divider,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1f).coerceAtLeast(1),
                ).apply {
                    topMargin = dp(22f)
                    bottomMargin = dp(8f)
                },
            )
            addView(
                feedbackRow(
                    title = "按键震动",
                    initial = FeelPrefs.hapticLevel(context),
                    palette = palette,
                    topPad = dp(12f),
                    onSelect = { FeelPrefs.setHapticLevel(context, it) },
                ),
            )
            addView(
                feedbackRow(
                    title = "按键音",
                    initial = FeelPrefs.soundLevel(context),
                    palette = palette,
                    topPad = dp(14f),
                    onSelect = { FeelPrefs.setSoundLevel(context, it) },
                ),
            )
            addView(fuzzyContainer)
            addView(
                View(context).apply { setBackgroundColor(palette.candDivider) },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1f).coerceAtLeast(1),
                ).apply {
                    topMargin = dp(14f)
                    bottomMargin = dp(16f)
                },
            )
            addView(buildPairingSettingsSection(palette, isDark))
            addView(
                View(context).apply { setBackgroundColor(palette.candDivider) },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1f).coerceAtLeast(1),
                ).apply {
                    topMargin = dp(16f)
                    bottomMargin = dp(16f)
                },
            )
            addView(buildAiSettingsSection(palette, isDark))
            addView(
                View(context).apply { setBackgroundColor(palette.candDivider) },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(1f).coerceAtLeast(1),
                ).apply {
                    topMargin = dp(16f)
                    bottomMargin = dp(16f)
                },
            )
            addView(buildVoiceSettingsSection(palette, isDark))
        }

        val capped = CappedWidthFrameLayout(this).apply {
            maxWidthDp = MAX_CONTENT_WIDTH_DP
            addView(
                column,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val centeredHost = FrameLayout(this).apply {
            addView(
                capped,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL,
                ),
            )
        }
        setContentView(
            ScrollView(this).apply {
                fitsSystemWindows = true
                setBackgroundColor(palette.kb)
                addView(centeredHost)
            },
        )

        syncFuzzyPinyinUi(loadFailed = false)
        syncPairingSettingsUi()
        syncAiConfiguredUi()
        attachVoiceDownloader()
        RimeEngine.start(this) {
            val ready = RimeEngine.ready
            status.text = if (ready) "词库已就绪" else "词库准备失败，请重新打开应用"
            syncFuzzyPinyinUi(loadFailed = !ready)
        }
    }

    override fun onResume() {
        super.onResume()
        if (RimeEngine.ready) {
            syncFuzzyPinyinUi(loadFailed = false)
        }
        syncPairingSettingsUi()
        syncAiConfiguredUi()
        voiceDownloader?.refreshState()
        syncVoiceSettingsUi()
    }

    override fun onPause() {
        persistAiInputs(clearBlankKey = false)
        super.onPause()
    }

    override fun onDestroy() {
        isDestroyedFlag = true
        activeHealthCheck?.cancel()
        activeHealthCheck = null
        pairingExecutor.shutdownNow()
        val listener = voiceDownloadListener
        if (listener != null) {
            voiceDownloader?.removeListener(listener)
        }
        voiceDownloadListener = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SILAN_PAIRING && resultCode == RESULT_OK) {
            val target = SilanQrScanActivity.extractTarget(data) ?: return
            startPairingWithTarget(target)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC_PERMISSION) {
            syncVoiceSettingsUi()
        }
    }

    private fun buildAiSettingsSection(palette: Palette, isDark: Boolean): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        selectedPreset = AiPrefs.preset(this)

        fun fieldLabel(text: String, trailing: View? = null): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    this.text = text
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink2)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (trailing != null) addView(trailing)
        }

        fun styledInput(
            hint: String,
            inputTypeFlags: Int,
            initialText: String = "",
            imeAction: Int = EditorInfo.IME_ACTION_NEXT,
        ): EditText = EditText(this).apply {
            this.hint = hint
            setText(initialText)
            isSingleLine = true
            inputType = inputTypeFlags
            imeOptions = imeAction
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            setHintTextColor(palette.hintInk)
            minHeight = dp(44f)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
                if (!hasFocus) persistAiInputs(clearBlankKey = false)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    persistAiInputs(clearBlankKey = false)
                }
                false
            }
        }

        val statusBadge = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
        }
        aiStatusBadge = statusBadge

        val sectionHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = "AI 助手"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(statusBadge)
        }

        val sectionDesc = TextView(this).apply {
            text = "配置 API 密钥后开启改写、补全与叫 Silan；留空则键盘不显示任何 AI 功能"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(3f), 0, dp(14f))
        }

        val presetValue = TextView(this).apply {
            text = selectedPreset.displayName
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        aiPresetValue = presetValue

        val presetPicker = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(44f)
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(presetValue, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                TextView(context).apply {
                    text = "▾"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink2)
                    setPadding(dp(8f), 0, 0, 0)
                },
            )
            setOnClickListener { showPresetPickerDialog() }
        }

        val keySavedLabel = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.accent)
        }
        aiApiKeySavedLabel = keySavedLabel

        val apiKeyInput = styledInput(
            hint = "",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            initialText = "",
            imeAction = EditorInfo.IME_ACTION_DONE,
        )
        aiApiKeyInput = apiKeyInput

        val baseUrlInput = styledInput(
            hint = "OpenAI 兼容接口地址，例如 https://…/v1",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            initialText = AiPrefs.baseUrl(this),
            imeAction = EditorInfo.IME_ACTION_NEXT,
        )
        aiBaseUrlInput = baseUrlInput

        val modelInput = styledInput(
            hint = MODEL_HINT,
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            initialText = AiPrefs.model(this),
            imeAction = EditorInfo.IME_ACTION_DONE,
        )
        aiModelInput = modelInput

        val fetchModelsLabel = TextView(this).apply {
            text = "获取模型列表"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.accent)
            setOnClickListener { fetchModelList() }
        }

        val testBtn = Button(this).apply {
            text = "测试连接"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.btnInk)
            minHeight = dp(44f)
            minimumHeight = dp(44f)
            stateListAnimator = null
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            background = pressableRoundedRect(
                normalColor = palette.btn,
                pressedColor = blendAlpha(palette.btn, if (isDark) 0.85f else 0.88f),
                borderColor = palette.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { runAiConnectionTest() }
        }
        aiTestButton = testBtn

        val clearBtn = Button(this).apply {
            text = "清除密钥"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            minHeight = dp(44f)
            minimumHeight = dp(44f)
            stateListAnimator = null
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { clearSavedApiKey() }
        }
        aiClearKeyButton = clearBtn

        val actionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(testBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(
                clearBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(10f) },
            )
        }

        val testStatus = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            visibility = View.GONE
            setPadding(0, dp(8f), 0, 0)
        }
        aiTestStatus = testStatus

        val completionSwitch = Switch(this).apply {
            isChecked = AiPrefs.isCompletionEnabled(context)
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    if (isDark) palette.btn else palette.key,
                    if (isDark) palette.fnInk else palette.key,
                ),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    palette.accent,
                    if (isDark) palette.keyPressed else palette.fnPressed,
                ),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (updatingCompletionSwitch) return@setOnCheckedChangeListener
                AiPrefs.setCompletionEnabled(context, isChecked)
            }
        }
        aiCompletionSwitch = completionSwitch
        val completionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16f), 0, dp(4f))
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = "整句补全"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = "停顿后在候选栏提供续写建议（配置密钥后默认开启）"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.hintInk)
                        setPadding(0, dp(2f), 0, 0)
                    },
                )
            }
            addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12f)
            })
            addView(completionSwitch)
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionHeader)
            addView(sectionDesc)

            addView(fieldLabel("常用服务（可选，只填接口地址）"), marginBottomLp(dp(5f)))
            addView(presetPicker, marginBottomLp(dp(12f)))

            addView(fieldLabel("API Key", trailing = keySavedLabel), marginBottomLp(dp(5f)))
            addView(apiKeyInput, marginBottomLp(dp(12f)))

            addView(fieldLabel("Base URL"), marginBottomLp(dp(5f)))
            addView(baseUrlInput, marginBottomLp(dp(12f)))

            addView(fieldLabel("模型", trailing = fetchModelsLabel), marginBottomLp(dp(5f)))
            addView(modelInput, marginBottomLp(dp(12f)))

            addView(
                actionsRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4f) },
            )
            addView(testStatus)
            addView(completionRow)
        }
    }

    private fun marginBottomLp(bottomMarginPx: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = bottomMarginPx }

    private fun showPresetPickerDialog() {
        val presets = AiProviderPreset.entries
        val labels = presets.map { it.displayName }.toTypedArray()
        val currentIdx = presets.indexOf(selectedPreset).coerceAtLeast(0)
        val themeRes = if (isDarkTheme) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
        AlertDialog.Builder(this, themeRes)
            .setTitle("常用服务")
            .setSingleChoiceItems(labels, currentIdx) { dialog, which ->
                val chosen = presets[which]
                applyPresetSelection(chosen)
                dialog.dismiss()
            }
            .show()
    }

    private fun applyPresetSelection(preset: AiProviderPreset) {
        selectedPreset = preset
        aiPresetValue?.text = preset.displayName
        if (preset != AiProviderPreset.CUSTOM) {
            aiBaseUrlInput?.setText(preset.defaultBaseUrl)
            aiModelInput?.setText("")
        } else {
            val currentUrl = aiBaseUrlInput?.text?.toString()?.trim().orEmpty()
            val isKnownPresetUrl = AiProviderPreset.entries.any {
                it != AiProviderPreset.CUSTOM && it.defaultBaseUrl == currentUrl
            }
            if (isKnownPresetUrl) {
                aiBaseUrlInput?.setText("")
                aiModelInput?.setText("")
            }
        }
        persistAiInputs(clearBlankKey = false)
        aiTestStatus?.visibility = View.GONE
    }

    private fun persistAiInputs(clearBlankKey: Boolean): Boolean {
        val baseUrl = aiBaseUrlInput?.text?.toString()?.trim() ?: return true
        val model = aiModelInput?.text?.toString()?.trim() ?: return true
        AiPrefs.saveEndpoint(this, selectedPreset, baseUrl, model)

        val typedKey = aiApiKeyInput?.text?.toString()?.trim().orEmpty()
        var savedOk = true
        if (typedKey.isNotEmpty()) {
            savedOk = AiPrefs.saveApiKey(this, typedKey)
            if (savedOk) {
                aiApiKeyInput?.setText("")
            }
        } else if (clearBlankKey) {
            AiPrefs.clearApiKey(this)
        }
        syncAiConfiguredUi()
        return savedOk
    }

    private fun clearSavedApiKey() {
        activeHealthCheck?.cancel()
        activeHealthCheck = null
        AiPrefs.clearApiKey(this)
        aiApiKeyInput?.setText("")
        setTestRunning(false)
        syncAiConfiguredUi()
        showTestStatus("已清除密钥，键盘不显示 AI 功能", StatusTone.NEUTRAL)
    }

    private fun runAiConnectionTest() {
        val baseUrl = aiBaseUrlInput?.text?.toString()?.trim().orEmpty()
        val model = aiModelInput?.text?.toString()?.trim().orEmpty()
        val typedKey = aiApiKeyInput?.text?.toString()?.trim().orEmpty()

        if (!AiPrefs.isValidEndpointUrl(baseUrl)) {
            showTestStatus("接口地址格式不正确，请填写以 https:// 开头的地址", StatusTone.ERROR)
            return
        }
        if (model.isEmpty()) {
            showTestStatus("请先填写模型名称", StatusTone.ERROR)
            return
        }

        val store = SecretStore.create(this)
        val effectiveKey = if (typedKey.isNotEmpty()) {
            if (!store.writeApiKey(typedKey)) {
                showTestStatus("密钥加密存储失败，请重试", StatusTone.ERROR)
                return
            }
            aiApiKeyInput?.setText("")
            typedKey
        } else {
            val existing = store.readApiKey()
            if (existing.isNullOrBlank()) {
                syncAiConfiguredUi()
                val msg = if (store.lastOperationRecoveredFromCorruption) {
                    "本地密钥已失效并清除，请重新填写 API Key"
                } else {
                    "请先填写 API Key"
                }
                showTestStatus(msg, StatusTone.ERROR)
                return
            }
            existing
        }

        AiPrefs.saveEndpoint(this, selectedPreset, baseUrl, model)
        syncAiConfiguredUi()

        activeHealthCheck?.cancel()
        setTestRunning(true)
        showTestStatus("正在测试连接…", StatusTone.NEUTRAL)

        val config = AiEndpointConfig(
            preset = selectedPreset,
            baseUrl = baseUrl,
            model = model,
            apiKey = effectiveKey,
            completionEnabled = AiPrefs.isCompletionEnabled(this),
        )
        val backend = OpenAiCompatBackend(
            config = config,
            metricsLogger = AiMetricsLogger.forContext(this),
        )
        activeHealthCheck = backend.healthCheck { result ->
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                activeHealthCheck = null
                setTestRunning(false)
                result.fold(
                    onSuccess = { health ->
                        showTestStatus(
                            "连接成功 · 首字延迟 ${health.ttftMs} ms（${health.model}）",
                            StatusTone.SUCCESS,
                        )
                    },
                    onFailure = { err ->
                        val aiErr = err as? AiError
                        if (aiErr is AiError.Cancelled) return@fold
                        showTestStatus(
                            aiErr?.userMessage ?: "连接失败，请检查配置与网络",
                            StatusTone.ERROR,
                        )
                    },
                )
            }
        }
    }

    private fun fetchModelList() {
        val baseUrl = aiBaseUrlInput?.text?.toString()?.trim().orEmpty()
        if (!AiPrefs.isValidEndpointUrl(baseUrl)) {
            showTestStatus("先填写接口地址", StatusTone.ERROR)
            return
        }
        val typedKey = aiApiKeyInput?.text?.toString()?.trim().orEmpty()
        val key = typedKey.ifEmpty { SecretStore.create(this).readApiKey().orEmpty() }
        if (key.isEmpty()) {
            showTestStatus("先填写 API Key", StatusTone.ERROR)
            return
        }
        activeHealthCheck?.cancel()
        showTestStatus("正在获取模型列表…", StatusTone.NEUTRAL)
        activeHealthCheck = OpenAiCompatBackend.listModels(baseUrl, key) { result ->
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                activeHealthCheck = null
                result.fold(
                    onSuccess = { models ->
                        if (models.isEmpty()) {
                            showTestStatus("这个接口没有返回模型列表，请手动填写模型名", StatusTone.NEUTRAL)
                        } else {
                            aiTestStatus?.visibility = View.GONE
                            showModelPickerDialog(models)
                        }
                    },
                    onFailure = { err ->
                        val aiErr = err as? AiError
                        if (aiErr is AiError.Cancelled) return@fold
                        showTestStatus(
                            (aiErr?.userMessage ?: "获取失败") + "；也可以手动填写模型名",
                            StatusTone.ERROR,
                        )
                    },
                )
            }
        }
    }

    private fun showModelPickerDialog(models: List<String>) {
        val current = aiModelInput?.text?.toString()?.trim().orEmpty()
        val themeRes = if (isDarkTheme) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
        AlertDialog.Builder(this, themeRes)
            .setTitle("选择模型")
            .setSingleChoiceItems(models.toTypedArray(), models.indexOf(current)) { dialog, which ->
                aiModelInput?.setText(models[which])
                persistAiInputs(clearBlankKey = false)
                dialog.dismiss()
            }
            .show()
    }

    private fun setTestRunning(running: Boolean) {
        val btn = aiTestButton ?: return
        btn.isEnabled = !running
        btn.alpha = if (running) 0.6f else 1f
        btn.text = if (running) "测试中…" else "测试连接"
    }

    private fun syncAiConfiguredUi() {
        val palette = currentPalette ?: return
        val hasKey = AiPrefs.hasApiKey(this)
        val configured = AiPrefs.isConfigured(this)

        aiStatusBadge?.apply {
            text = if (configured) "已配置" else "未配置"
            setTextColor(if (configured) palette.accent else palette.hintInk)
        }
        aiApiKeySavedLabel?.text = if (hasKey) "已加密保存" else ""
        aiApiKeyInput?.hint = if (hasKey) "已保存（输入新密钥可覆盖）" else "粘贴 API Key（如 sk-...）"
        aiClearKeyButton?.apply {
            isEnabled = hasKey
            alpha = if (hasKey) 1f else 0.45f
        }
        aiCompletionSwitch?.let { toggle ->
            updatingCompletionSwitch = true
            toggle.isChecked = AiPrefs.isCompletionEnabled(this)
            updatingCompletionSwitch = false
        }
        syncVoiceSettingsUi()
    }

    private fun buildPairingSettingsSection(palette: Palette, isDark: Boolean): SilanPairingSectionView {
        pairingPrefs = SilanPairingPrefs.create(this)
        pairingAuthClient = SilanAuthClient.create(this)
        val section = SilanPairingSectionView(
            context = this,
            palette = palette,
            isDark = isDark,
            onScanClick = { launchQrPairing(manual = false) },
            onPasteClick = { launchQrPairing(manual = true) },
            onTestLatencyClick = { runPairingLatencyTest() },
            onRepairClick = { launchQrPairing(manual = false) },
            onDisconnectClick = { confirmDisconnectSilan() },
            onTypingDataSyncChanged = { enabled ->
                pairingPrefs?.setTypingDataSyncEnabled(enabled)
                syncPairingSettingsUi()
            },
        )
        pairingSection = section
        return section
    }

    @Suppress("DEPRECATION")
    private fun launchQrPairing(manual: Boolean) {
        val intent = if (manual) {
            SilanQrScanActivity.intentForManual(this)
        } else {
            SilanQrScanActivity.intentForScan(this)
        }
        startActivityForResult(intent, REQ_SILAN_PAIRING)
    }

    private fun startPairingWithTarget(target: SilanPairingTarget) {
        val client = pairingAuthClient ?: return
        pairingInFlight = true
        pairingTestingLatency = false
        pairingErrorMessage = null
        pairingStatusMessage = null
        syncPairingSettingsUi()

        pairingExecutor.execute {
            val result = client.pair(target)
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                pairingInFlight = false
                when (result) {
                    is SilanAuthResult.Success -> {
                        pairingErrorMessage = null
                        val latency = result.value.health?.latencyMs
                        pairingStatusMessage = if (latency != null && latency >= 0L) {
                            "配对成功 · 延迟 $latency ms"
                        } else {
                            "配对成功 · 已绑定硬件密钥"
                        }
                    }
                    is SilanAuthResult.Failure -> {
                        pairingStatusMessage = null
                        pairingErrorMessage = result.error.userMessage
                    }
                }
                syncPairingSettingsUi()
            }
        }
    }

    private fun runPairingLatencyTest() {
        val client = pairingAuthClient ?: return
        if (pairingTestingLatency || pairingInFlight) return
        pairingTestingLatency = true
        pairingErrorMessage = null
        syncPairingSettingsUi()

        pairingExecutor.execute {
            val result = client.checkHealth()
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                pairingTestingLatency = false
                when (result) {
                    is SilanAuthResult.Success -> {
                        pairingErrorMessage = null
                        pairingStatusMessage = "连接正常 · 延迟 ${result.value.latencyMs} ms"
                    }
                    is SilanAuthResult.Failure -> {
                        pairingStatusMessage = null
                        pairingErrorMessage = result.error.userMessage
                    }
                }
                syncPairingSettingsUi()
            }
        }
    }

    private fun confirmDisconnectSilan() {
        val themeRes = if (isDarkTheme) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
        AlertDialog.Builder(this, themeRes)
            .setTitle("断开与 Silan 的连接？")
            .setMessage("断开后将立即清除本机访问令牌与硬件密钥，并尝试通知 Silan 撤销此设备会话。本地打字不受影响。")
            .setNegativeButton("取消", null)
            .setPositiveButton("断开") { _, _ ->
                val client = pairingAuthClient ?: return@setPositiveButton
                pairingExecutor.execute {
                    client.disconnect()
                    runOnUiThread {
                        if (isDestroyedFlag || isFinishing) return@runOnUiThread
                        pairingInFlight = false
                        pairingTestingLatency = false
                        pairingErrorMessage = null
                        pairingStatusMessage = null
                        syncPairingSettingsUi()
                    }
                }
            }
            .show()
    }

    private fun syncPairingSettingsUi() {
        val section = pairingSection ?: return
        val record = pairingPrefs?.load() ?: return
        val uiStatus = when {
            pairingInFlight -> SilanPairingUiStatus.PAIRING
            record.status == SilanPairingStatus.REVOKED -> SilanPairingUiStatus.REVOKED
            !pairingErrorMessage.isNullOrBlank() -> SilanPairingUiStatus.ERROR
            record.isPaired -> SilanPairingUiStatus.PAIRED
            else -> SilanPairingUiStatus.UNPAIRED
        }
        section.render(
            SilanPairingUiState(
                status = uiStatus,
                environmentName = record.environmentName,
                serverBaseUrl = record.serverBaseUrl,
                transportKind = record.transportKind,
                grantedScopes = record.grantedScopes,
                testingConnection = pairingTestingLatency,
                latencyMs = record.lastLatencyMs.takeIf { it >= 0L },
                statusMessage = pairingStatusMessage,
                errorMessage = pairingErrorMessage,
                showDataSyncOptInCard = record.isPaired,
                typingDataSyncEnabled = record.typingDataSyncEnabled,
            ),
        )
    }

    private fun buildVoiceSettingsSection(palette: Palette, isDark: Boolean): VoiceSettingsSectionView {
        val section = VoiceSettingsSectionView(
            context = this,
            palette = palette,
            isDark = isDark,
            onDownloadClick = { voiceDownloader?.startDownload() },
            onCancelDownloadClick = { voiceDownloader?.cancel() },
            onClearCacheClick = { voiceDownloader?.clearPartialCache() },
            onDeleteModelClick = { confirmDeleteVoiceModel() },
            onRequestMicPermissionClick = { handleMicPermissionAction() },
            onAutoPolishChanged = { enabled -> VoicePrefs.setAutoPolishEnabled(this, enabled) },
        )
        voiceSection = section
        return section
    }

    private fun attachVoiceDownloader() {
        val dl = VoiceRuntime.downloader(this)
        voiceDownloader = dl
        val listener: (VoiceDownloadState) -> Unit = { dlState ->
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                syncVoiceSettingsUi(dlState)
            }
        }
        voiceDownloadListener = listener
        dl.addListener(listener)
    }

    private fun syncVoiceSettingsUi(downloadState: VoiceDownloadState? = voiceDownloader?.state) {
        val section = voiceSection ?: return
        section.render(
            VoiceSettingsUiState(
                modelSpec = VoiceModelManifest.DEFAULT,
                downloadState = downloadState ?: VoiceDownloadState.NotInstalled(),
                micPermission = resolveMicPermissionUiState(),
                aiConfigured = AiPrefs.isConfigured(this),
                autoPolishEnabled = VoicePrefs.isAutoPolishEnabled(this),
            ),
        )
    }

    private fun resolveMicPermissionUiState(): MicPermissionUiState =
        when (VoicePermissionState.currentForActivity(this)) {
            VoicePermissionStatus.GRANTED -> MicPermissionUiState.GRANTED
            VoicePermissionStatus.PERMANENTLY_DENIED -> MicPermissionUiState.PERMANENTLY_DENIED
            VoicePermissionStatus.NOT_REQUESTED,
            VoicePermissionStatus.DENIED_RETRYABLE,
            -> MicPermissionUiState.NOT_GRANTED
        }

    private fun handleMicPermissionAction() {
        val state = resolveMicPermissionUiState()
        if (state == MicPermissionUiState.GRANTED) return
        val declaredInManifest = runCatching {
            val info = packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            info.requestedPermissions?.contains(Manifest.permission.RECORD_AUDIO) == true
        }.getOrDefault(false)

        if (declaredInManifest && state != MicPermissionUiState.PERMANENTLY_DENIED) {
            VoicePrefs.setHasRequestedMicPermission(this, true)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC_PERMISSION)
        } else {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
            startActivity(intent)
        }
    }

    private fun confirmDeleteVoiceModel() {
        val themeRes = if (isDarkTheme) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
        val sizeMb = VoiceSettingsSectionView.formatMiB(VoiceModelManifest.DEFAULT.totalBytes)
        AlertDialog.Builder(this, themeRes)
            .setTitle("删除离线语音模型？")
            .setMessage("删除后可立即释放约 $sizeMb MB 存储空间，下次使用语音输入时需重新下载。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                voiceDownloader?.deleteModel(
                    onBeforeDelete = { VoiceRuntime.engine(this).release() },
                )
            }
            .show()
    }

    private enum class StatusTone { NEUTRAL, SUCCESS, ERROR }

    private fun showTestStatus(message: String, tone: StatusTone) {
        val palette = currentPalette ?: return
        val tv = aiTestStatus ?: return
        tv.visibility = View.VISIBLE
        tv.text = message
        val color = when (tone) {
            StatusTone.NEUTRAL -> palette.ink2
            StatusTone.SUCCESS -> palette.accent
            StatusTone.ERROR -> if (isDarkTheme) COLOR_ERROR_DARK else COLOR_ERROR_LIGHT
        }
        tv.setTextColor(color)
    }

    private fun syncFuzzyPinyinUi(loadFailed: Boolean) {
        val ready = RimeEngine.ready
        val row = fuzzyRow ?: return
        val sub = fuzzySubtitle ?: return
        val toggle = fuzzySwitch ?: return

        updatingFuzzySwitch = true
        toggle.isEnabled = ready
        toggle.isChecked = if (ready) RimeEngine.isFuzzyPinyinEnabled() else false
        updatingFuzzySwitch = false

        row.alpha = if (ready) 1f else 0.48f
        sub.text = when {
            ready -> FUZZY_PINYIN_DESC
            loadFailed -> "词库未就绪"
            else -> "词库准备中"
        }
    }

    private fun applySystemBars(palette: Palette, isDark: Boolean) {
        @Suppress("DEPRECATION")
        window.statusBarColor = palette.kb
        @Suppress("DEPRECATION")
        window.navigationBarColor = palette.kb
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.decorView.post {
                val flags = if (isDark) 0 else WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                window.insetsController?.setSystemBarsAppearance(
                    flags,
                    WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                )
            }
        } else {
            @Suppress("DEPRECATION")
            val vis = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (isDark) {
                vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }
    }

    private fun feedbackRow(
        title: String,
        initial: FeedbackLevel,
        palette: Palette,
        topPad: Int,
        onSelect: (FeedbackLevel) -> Unit,
    ): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, topPad, 0, 0)
            addView(
                TextView(context).apply {
                    text = title
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )

            val track = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                val pad = dp(3f)
                setPadding(pad, pad, pad, pad)
                background = roundedRect(
                    fillColor = palette.fn,
                    borderColor = palette.fnBorder,
                    borderWidthPx = dp(1f).coerceAtLeast(1),
                    radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
                )
            }

            var selected = initial
            val buttons = ArrayList<Pair<FeedbackLevel, TextView>>(FeedbackLevel.entries.size)

            fun renderSelection() {
                for ((level, tv) in buttons) {
                    val active = level == selected
                    tv.typeface = if (active) ImeTypefaces.medium else ImeTypefaces.regular
                    tv.setTextColor(if (active) palette.ink else palette.ink2)
                    tv.background = if (active) {
                        roundedRect(
                            fillColor = palette.key,
                            borderColor = palette.keyBorder,
                            borderWidthPx = dp(1f).coerceAtLeast(1),
                            radiusPx = dpf(6f),
                        )
                    } else {
                        null
                    }
                }
            }

            for (level in FeedbackLevel.entries) {
                val tv = TextView(context).apply {
                    text = level.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    gravity = Gravity.CENTER
                    minWidth = dp(44f)
                    setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                    setOnClickListener {
                        if (selected == level) return@setOnClickListener
                        selected = level
                        renderSelection()
                        onSelect(level)
                    }
                }
                buttons.add(level to tv)
                track.addView(tv)
            }
            renderSelection()
            addView(track)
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

    private companion object {
        const val REQ_MIC_PERMISSION = 4001
        const val REQ_SILAN_PAIRING = 4002
        const val MODEL_HINT = "点「获取模型列表」选择，或手动填写"
        const val MAX_CONTENT_WIDTH_DP = 520f
        const val FUZZY_PINYIN_DESC = "z/zh、c/ch、s/sh、n/l、前后鼻音"
        const val COLOR_ERROR_LIGHT = 0xFFB42318.toInt()
        const val COLOR_ERROR_DARK = 0xFFF97066.toInt()
    }
}
