package io.silan.ime

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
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
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsetsController
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import io.silan.ime.ai.AiBackendProvider
import io.silan.ime.ai.AiCallHandle
import io.silan.ime.ai.AiEndpointConfig
import io.silan.ime.ai.AiError
import io.silan.ime.ai.AiMetricsLogger
import io.silan.ime.ai.AiPrefs
import io.silan.ime.ai.AiProviderPreset
import io.silan.ime.ai.OpenAiCompatBackend
import io.silan.ime.ai.SecretStore
import io.silan.ime.clipboard.ClipboardRuntime
import io.silan.ime.clipboard.ClipboardSettingsSectionView
import io.silan.ime.clipboard.ClipboardSettingsUiState
import io.silan.ime.data.RemoteDeleteRange
import io.silan.ime.data.TypingBufferStats
import io.silan.ime.data.TypingDataRuntime
import io.silan.ime.data.TypingDataSettingsSectionView
import io.silan.ime.data.TypingDataSettingsUiState
import io.silan.ime.data.TypingEventRecord
import io.silan.ime.data.TypingRemoteDeleteResult
import io.silan.ime.data.TypingSyncTier
import io.silan.ime.data.TypingUploadResult
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanAuthResult
import io.silan.ime.pairing.SilanPairingPrefs
import io.silan.ime.pairing.SilanPairingSectionView
import io.silan.ime.pairing.SilanPairingStatus
import io.silan.ime.pairing.SilanPairingTarget
import io.silan.ime.pairing.SilanPairingUiState
import io.silan.ime.pairing.SilanPairingUiStatus
import io.silan.ime.pairing.SilanQrScanActivity
import io.silan.ime.phrases.EncryptedQuickPhraseStore
import io.silan.ime.phrases.QuickPhraseAddResult
import io.silan.ime.phrases.QuickPhraseEntry
import io.silan.ime.phrases.QuickPhraseRuntime
import io.silan.ime.phrases.QuickPhraseSettingsSectionView
import io.silan.ime.phrases.QuickPhraseSettingsUiState
import io.silan.ime.phrases.QuickPhraseUpdateResult
import io.silan.ime.prediction.PredictionRuntime
import io.silan.ime.rime.RimeEngine
import io.silan.ime.rime.RimeInputScheme
import io.silan.ime.telemetry.TelemetryPrefs
import io.silan.ime.telemetry.TelemetryRuntime
import io.silan.ime.telemetry.TelemetrySettingsSectionView
import io.silan.ime.telemetry.TelemetrySettingsUiState
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    private var schemeRow: LinearLayout? = null
    private var schemeButtons: List<Pair<RimeInputScheme, TextView>> = emptyList()
    private var fuzzyRow: LinearLayout? = null
    private var fuzzySubtitle: TextView? = null
    private var fuzzySwitch: Switch? = null
    private var updatingFuzzySwitch = false
    private var englishAutoAssistSwitch: Switch? = null
    private var updatingEnglishAutoAssistSwitch = false
    private var predictionSubtitle: TextView? = null
    private var clearPredictionButton: TextView? = null
    private var predictionLearnedCount: Int = 0
    private var predictionSuppressedCount: Int = 0
    private var splitMarginSection: SplitMarginSettingsSectionView? = null
    private var clipboardSection: ClipboardSettingsSectionView? = null
    private var quickPhraseSection: QuickPhraseSettingsSectionView? = null
    private var rootScrollView: ScrollView? = null

    private var selectedPreset: AiProviderPreset = AiProviderPreset.DEFAULT
    private var aiStatusBadge: TextView? = null
    private var aiPresetValue: TextView? = null
    private var aiApiKeySavedLabel: TextView? = null
    private var aiApiKeyInput: EditText? = null
    private var aiBaseUrlInput: EditText? = null
    private var aiModelInput: EditText? = null
    private var aiFastModelInput: EditText? = null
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
    private var typingDataSection: TypingDataSettingsSectionView? = null
    private var typingBufferStats: TypingBufferStats = TypingBufferStats()
    private var typingSyncingNow: Boolean = false
    private var typingDeletingRemote: Boolean = false
    private var typingFeedbackMessage: String? = null
    private var typingFeedbackIsError: Boolean = false
    private var voiceSection: VoiceSettingsSectionView? = null
    private var silanSpaceRow: LinearLayout? = null
    private var silanSpaceValue: TextView? = null
    private var silanVoiceRemoteRow: LinearLayout? = null
    private var silanVoiceRemoteSwitch: Switch? = null
    private var updatingSilanVoiceRemoteSwitch = false
    private var telemetrySection: TelemetrySettingsSectionView? = null
    private var telemetryFeedbackMessage: String? = null
    private var voiceDownloader: VoiceModelDownloader? = null
    private var voiceDownloadListener: ((VoiceDownloadState) -> Unit)? = null
    private var isDarkTheme: Boolean = false
    private var currentPalette: Palette? = null
    private var showKeyHintsSwitch: Switch? = null
    private var updatingShowKeyHintsSwitch = false
    private var isDestroyedFlag: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val palette = Palette.ofUserPref(this)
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
                skinRow(
                    initial = FeelPrefs.skinId(context),
                    palette = palette,
                    topPad = dp(12f),
                    onSelect = { selectedSkin ->
                        FeelPrefs.setSkinId(context, selectedSkin)
                        recreate()
                    },
                ),
            )
            addView(buildShowKeyHintsRow(palette, isDark))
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
            addView(buildInputSchemeRow(palette))
            addView(fuzzyContainer)
            addView(buildEnglishAutoAssistRow(palette, isDark))
            addView(buildPredictionSettingsRow(palette))
            addView(buildSplitMarginSection(palette, isDark))
            addView(buildClipboardSettingsSection(palette, isDark))
            addView(buildQuickPhraseSettingsSection(palette))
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
            addView(buildSilanSpaceRow(palette))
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
            addView(buildTypingDataSettingsSection(palette, isDark))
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
            addView(buildSilanVoiceRemoteRow(palette, isDark))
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
            addView(buildTelemetrySettingsSection(palette, isDark))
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
        val scrollView = ScrollView(this).apply {
            fitsSystemWindows = true
            setBackgroundColor(palette.kb)
            addView(centeredHost)
        }
        rootScrollView = scrollView
        setContentView(scrollView)

        syncFuzzyPinyinUi(loadFailed = false)
        syncShowKeyHintsUi()
        syncEnglishAutoAssistUi()
        refreshPredictionStatsAndUi()
        syncSplitMarginUi()
        syncClipboardSettingsUi()
        syncQuickPhraseSettingsUi()
        syncPairingSettingsUi()
        refreshTypingBufferStatsAndUi()
        syncAiConfiguredUi()
        attachVoiceDownloader()
        syncSilanVoiceRemoteUi()
        syncTelemetrySettingsUi()
        handleLaunchIntent(intent)
        RimeEngine.start(this) {
            val ready = RimeEngine.ready
            status.text = if (ready) "词库已就绪" else "词库准备失败，请重新打开应用"
            syncFuzzyPinyinUi(loadFailed = !ready)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        syncQuickPhraseSettingsUi()
        handleLaunchIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (RimeEngine.ready) {
            syncFuzzyPinyinUi(loadFailed = false)
        }
        syncShowKeyHintsUi()
        syncEnglishAutoAssistUi()
        refreshPredictionStatsAndUi()
        syncSplitMarginUi()
        syncClipboardSettingsUi()
        syncQuickPhraseSettingsUi()
        syncPairingSettingsUi()
        refreshTypingBufferStatsAndUi()
        syncAiConfiguredUi()
        voiceDownloader?.refreshState()
        syncVoiceSettingsUi()
        syncSilanVoiceRemoteUi()
        syncTelemetrySettingsUi()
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
            return
        }
        if (requestCode == REQ_EXPORT_TYPING_CACHE && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            exportTypingCacheToUri(uri)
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

    private fun buildShowKeyHintsRow(palette: Palette, isDark: Boolean): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        val toggle = Switch(this).apply {
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    if (isDark) palette.ink else palette.surfaceCanvas,
                    if (isDark) palette.fnInk else palette.surfaceCanvas,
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
                if (updatingShowKeyHintsSwitch) return@setOnCheckedChangeListener
                FeelPrefs.setShowKeyHints(this@SetupActivity, isChecked)
            }
        }
        showKeyHintsSwitch = toggle
        syncShowKeyHintsUi()

        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = "键帽长按角标"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                },
            )
            addView(
                TextView(context).apply {
                    text = "关闭时键面更纯净；长按字母仍可输入数字与符号"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.hintInk)
                    setPadding(0, dp(2f), 0, 0)
                },
            )
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, dp(4f))
            addView(
                labels,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(12f)
                },
            )
            addView(toggle)
        }
    }

    private fun syncShowKeyHintsUi() {
        val toggle = showKeyHintsSwitch ?: return
        updatingShowKeyHintsSwitch = true
        toggle.isChecked = FeelPrefs.showKeyHints(this)
        updatingShowKeyHintsSwitch = false
    }

    private fun buildEnglishAutoAssistRow(palette: Palette, isDark: Boolean): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()

        val toggle = Switch(this).apply {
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
                if (updatingEnglishAutoAssistSwitch) return@setOnCheckedChangeListener
                FeelPrefs.setEnglishAutoAssistEnabled(this@SetupActivity, isChecked)
            }
        }
        englishAutoAssistSwitch = toggle

        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = "句首自动大写 / 双击空格输入句号"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                },
            )
            addView(
                TextView(context).apply {
                    text = "英文直输模式下生效；邮箱、网址和密码框自动关闭"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.hintInk)
                    setPadding(0, dp(2f), 0, 0)
                },
            )
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, dp(8f))
            addView(
                labels,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(12f)
                },
            )
            addView(toggle)
        }
    }

    private fun syncEnglishAutoAssistUi() {
        val toggle = englishAutoAssistSwitch ?: return
        updatingEnglishAutoAssistSwitch = true
        toggle.isChecked = FeelPrefs.isEnglishAutoAssistEnabled(this)
        updatingEnglishAutoAssistSwitch = false
    }

    private fun buildPredictionSettingsRow(palette: Palette): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        val sub = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, 0)
        }
        val clearBtn = TextView(this).apply {
            text = "清空联想记录"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            gravity = Gravity.CENTER
            minHeight = dp(32f)
            setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener {
                if (!isEnabled) return@setOnClickListener
                confirmClearPredictionData()
            }
        }
        predictionSubtitle = sub
        clearPredictionButton = clearBtn

        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                TextView(context).apply {
                    text = "上屏后联想"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                },
            )
            addView(sub)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, dp(8f))
            addView(
                labels,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(12f)
                },
            )
            addView(clearBtn)
        }
    }

    private fun refreshPredictionStatsAndUi() {
        syncPredictionUi()
        PredictionRuntime.ioExecutor.execute {
            val store = PredictionRuntime.store(this)
            val learned = store.learnedPairCount()
            val suppressed = store.suppressedPairCount()
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                predictionLearnedCount = learned
                predictionSuppressedCount = suppressed
                syncPredictionUi()
            }
        }
    }

    private fun syncPredictionUi() {
        val palette = currentPalette ?: return
        val sub = predictionSubtitle ?: return
        val btn = clearPredictionButton ?: return
        sub.text = if (predictionLearnedCount > 0) {
            "本机加密学习常用词搭配，不联网（已学习 $predictionLearnedCount 组）"
        } else {
            "本机加密学习常用词搭配，不联网"
        }
        val canClear = predictionLearnedCount > 0 || predictionSuppressedCount > 0
        btn.isEnabled = canClear
        btn.alpha = if (canClear) 1f else 0.45f
        btn.setTextColor(if (canClear) palette.errorInk else palette.hintInk)
    }

    private fun confirmClearPredictionData() {
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("清空联想记录？")
            .setMessage("将删除本机学习与屏蔽的所有词组联想记录，操作不可撤销。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ ->
                PredictionRuntime.ioExecutor.execute {
                    PredictionRuntime.clearAll(this)
                    runOnUiThread {
                        if (isDestroyedFlag || isFinishing) return@runOnUiThread
                        predictionLearnedCount = 0
                        predictionSuppressedCount = 0
                        syncPredictionUi()
                    }
                }
            }
            .show()
    }

    private fun buildClipboardSettingsSection(palette: Palette, isDark: Boolean): ClipboardSettingsSectionView {
        val section = ClipboardSettingsSectionView(
            context = this,
            palette = palette,
            isDark = isDark,
            onEnabledChanged = { enabled ->
                ClipboardRuntime.setEnabled(this, enabled)
                syncClipboardSettingsUi()
            },
            onClearAllClick = {
                AlertDialog.Builder(this)
                    .setTitle("清空全部剪贴板记录")
                    .setMessage("将删除本机保存的所有剪贴板记录（包括已置顶条目）。")
                    .setPositiveButton("清空全部") { _, _ ->
                        ClipboardRuntime.clearAll(this)
                        syncClipboardSettingsUi()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            },
        )
        clipboardSection = section
        return section
    }

    private fun syncClipboardSettingsUi() {
        val enabled = ClipboardRuntime.prefs(this).isEnabled()
        val count = if (enabled) ClipboardRuntime.store(this).totalCount() else 0
        clipboardSection?.render(
            ClipboardSettingsUiState(
                enabled = enabled,
                totalCount = count,
            ),
        )
    }

    private fun buildQuickPhraseSettingsSection(palette: Palette): QuickPhraseSettingsSectionView {
        val section = QuickPhraseSettingsSectionView(
            context = this,
            palette = palette,
            onAddClick = { showQuickPhraseEditorDialog(existing = null) },
            onEditClick = { entry -> showQuickPhraseEditorDialog(existing = entry) },
            onDeleteClick = { entry -> confirmDeleteQuickPhrase(entry) },
            onMoveUpClick = { entry ->
                QuickPhraseRuntime.moveUp(this, entry.id)
                syncQuickPhraseSettingsUi()
            },
            onMoveDownClick = { entry ->
                QuickPhraseRuntime.moveDown(this, entry.id)
                syncQuickPhraseSettingsUi()
            },
            onClearAllClick = { confirmClearAllQuickPhrases() },
        )
        quickPhraseSection = section
        return section
    }

    private fun syncQuickPhraseSettingsUi() {
        quickPhraseSection?.render(
            QuickPhraseSettingsUiState(
                entries = QuickPhraseRuntime.store(this).allEntries(),
                maxEntries = EncryptedQuickPhraseStore.MAX_PHRASES,
            ),
        )
    }

    private fun handleLaunchIntent(launchIntent: Intent?) {
        val section = launchIntent?.getStringExtra(EXTRA_OPEN_SECTION) ?: return
        if (section != SECTION_QUICK_PHRASES) return
        val addPhrase = launchIntent.getBooleanExtra(EXTRA_ADD_PHRASE, false)
        val editId = launchIntent.getStringExtra(EXTRA_EDIT_PHRASE_ID)
        // Consume one-shot extras so configuration changes / re-resumes do not re-trigger dialogs.
        launchIntent.removeExtra(EXTRA_OPEN_SECTION)
        launchIntent.removeExtra(EXTRA_ADD_PHRASE)
        launchIntent.removeExtra(EXTRA_EDIT_PHRASE_ID)

        val target = quickPhraseSection
        val scroller = rootScrollView
        if (target != null && scroller != null) {
            scroller.post {
                if (isDestroyedFlag || isFinishing) return@post
                scroller.smoothScrollTo(0, target.top)
                when {
                    editId != null -> {
                        val entry = QuickPhraseRuntime.store(this).findById(editId)
                        if (entry != null) showQuickPhraseEditorDialog(existing = entry)
                    }
                    addPhrase -> showQuickPhraseEditorDialog(existing = null)
                }
            }
        }
    }

    private fun showQuickPhraseEditorDialog(existing: QuickPhraseEntry?) {
        val palette = currentPalette ?: Palette.ofUserPref(this)
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        val maxChars = EncryptedQuickPhraseStore.MAX_PHRASE_CHARS
        val counter = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            fontFeatureSettings = "tnum"
            gravity = Gravity.END
        }
        val errorView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.errorInk)
            visibility = View.GONE
        }
        val input = EditText(this).apply {
            hint = "例如：收货地址、常用邮箱、固定回复"
            setText(existing?.text.orEmpty())
            setSelection(text.length)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            filters = arrayOf(InputFilter.LengthFilter(maxChars))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink)
            setHintTextColor(palette.hintInk)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    counter.text = "${s?.length ?: 0}/$maxChars"
                    errorView.visibility = View.GONE
                }
            })
        }
        counter.text = "${input.text.length}/$maxChars"

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(12f), dp(20f), dp(4f))
            addView(input, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            val metaRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6f), 0, 0)
                addView(errorView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                addView(counter, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            }
            addView(metaRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        val dialog = AlertDialog.Builder(this, dialogThemeRes())
            .setTitle(if (existing == null) "添加常用语" else "编辑常用语")
            .setView(container)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val raw = input.text?.toString().orEmpty()
                val errorMessage = if (existing == null) {
                    when (QuickPhraseRuntime.add(this, raw)) {
                        is QuickPhraseAddResult.Added -> null
                        QuickPhraseAddResult.Empty -> "请输入内容"
                        QuickPhraseAddResult.Full -> "常用语已满（上限 ${EncryptedQuickPhraseStore.MAX_PHRASES} 条）"
                        is QuickPhraseAddResult.Duplicate -> "已存在相同常用语"
                        QuickPhraseAddResult.StorageError -> "保存失败，请重试"
                    }
                } else {
                    when (QuickPhraseRuntime.update(this, existing.id, raw)) {
                        is QuickPhraseUpdateResult.Updated -> null
                        QuickPhraseUpdateResult.Empty -> "请输入内容"
                        QuickPhraseUpdateResult.Duplicate -> "已存在相同常用语"
                        QuickPhraseUpdateResult.NotFound -> "该常用语已被删除"
                        QuickPhraseUpdateResult.StorageError -> "保存失败，请重试"
                    }
                }
                if (errorMessage != null) {
                    errorView.text = errorMessage
                    errorView.visibility = View.VISIBLE
                } else {
                    syncQuickPhraseSettingsUi()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    private fun confirmDeleteQuickPhrase(entry: QuickPhraseEntry) {
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("删除这条常用语？")
            .setMessage("删除后不可恢复。")
            .setNegativeButton("取消", null)
            .setPositiveButton("删除") { _, _ ->
                QuickPhraseRuntime.delete(this, entry.id)
                syncQuickPhraseSettingsUi()
            }
            .show()
    }

    private fun confirmClearAllQuickPhrases() {
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("清空全部常用语？")
            .setMessage("将删除本机保存的所有常用语，操作不可撤销。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空全部") { _, _ ->
                QuickPhraseRuntime.clearAll(this)
                syncQuickPhraseSettingsUi()
            }
            .show()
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
            text = "独立模式或配对离线时的备用接口；已配对 Silan 后端时由服务端按任务自动路由模型"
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
            imeAction = EditorInfo.IME_ACTION_NEXT,
        )
        aiModelInput = modelInput

        val fetchModelsLabel = TextView(this).apply {
            text = "获取模型列表"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.accent)
            setOnClickListener { fetchModelList(forFastModel = false) }
        }

        val fastModelInput = styledInput(
            hint = "留空则统一使用主模型（填小模型可提速省费）",
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,
            initialText = AiPrefs.fastModel(this),
            imeAction = EditorInfo.IME_ACTION_DONE,
        )
        aiFastModelInput = fastModelInput

        val fetchFastModelsLabel = TextView(this).apply {
            text = "从列表选择"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.accent)
            setOnClickListener { fetchModelList(forFastModel = true) }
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

            addView(fieldLabel("主模型（多轮对话 / 换语气）", trailing = fetchModelsLabel), marginBottomLp(dp(5f)))
            addView(modelInput, marginBottomLp(dp(12f)))

            addView(fieldLabel("轻量模型（可选 · 翻译 / 补全 / 语音润色）", trailing = fetchFastModelsLabel), marginBottomLp(dp(5f)))
            addView(fastModelInput, marginBottomLp(dp(12f)))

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
            aiFastModelInput?.setText("")
        } else {
            val currentUrl = aiBaseUrlInput?.text?.toString()?.trim().orEmpty()
            val isKnownPresetUrl = AiProviderPreset.entries.any {
                it != AiProviderPreset.CUSTOM && it.defaultBaseUrl == currentUrl
            }
            if (isKnownPresetUrl) {
                aiBaseUrlInput?.setText("")
                aiModelInput?.setText("")
                aiFastModelInput?.setText("")
            }
        }
        persistAiInputs(clearBlankKey = false)
        aiTestStatus?.visibility = View.GONE
    }

    private fun persistAiInputs(clearBlankKey: Boolean): Boolean {
        val baseUrl = aiBaseUrlInput?.text?.toString()?.trim() ?: return true
        val model = aiModelInput?.text?.toString()?.trim() ?: return true
        val fastModel = aiFastModelInput?.text?.toString()?.trim().orEmpty()
        AiPrefs.saveEndpoint(this, selectedPreset, baseUrl, model, fastModel)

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
        val fastModel = aiFastModelInput?.text?.toString()?.trim().orEmpty()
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

        AiPrefs.saveEndpoint(this, selectedPreset, baseUrl, model, fastModel)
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
            fastModel = fastModel,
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

    private fun fetchModelList(forFastModel: Boolean = false) {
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
                            showModelPickerDialog(models, forFastModel = forFastModel)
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

    private fun showModelPickerDialog(models: List<String>, forFastModel: Boolean = false) {
        val targetInput = if (forFastModel) aiFastModelInput else aiModelInput
        val current = targetInput?.text?.toString()?.trim().orEmpty()
        val themeRes = if (isDarkTheme) {
            android.R.style.Theme_Material_Dialog_Alert
        } else {
            android.R.style.Theme_Material_Light_Dialog_Alert
        }
        AlertDialog.Builder(this, themeRes)
            .setTitle(if (forFastModel) "选择轻量模型" else "选择主模型")
            .setSingleChoiceItems(models.toTypedArray(), models.indexOf(current)) { dialog, which ->
                targetInput?.setText(models[which])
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
                if (enabled) {
                    TypingDataRuntime.prefs(this).resume()
                }
                syncPairingSettingsUi()
                syncTypingDataSettingsUi()
            },
        )
        pairingSection = section
        return section
    }

    private fun buildTypingDataSettingsSection(palette: Palette, isDark: Boolean): TypingDataSettingsSectionView {
        val section = TypingDataSettingsSectionView(
            context = this,
            palette = palette,
            isDark = isDark,
            onTierSelected = { tier ->
                TypingDataRuntime.prefs(this).setTier(tier)
                typingFeedbackMessage = null
                syncPairingSettingsUi()
                syncTypingDataSettingsUi()
            },
            onPauseClick = { showPauseSyncDialog() },
            onResumeClick = {
                TypingDataRuntime.prefs(this).resume()
                typingFeedbackMessage = "已恢复打字数据同步"
                typingFeedbackIsError = false
                syncTypingDataSettingsUi()
            },
            onIncludeAppNameChanged = { enabled ->
                TypingDataRuntime.prefs(this).setIncludeAppNameEnabled(enabled)
                syncTypingDataSettingsUi()
            },
            onWifiOnlyChanged = { enabled ->
                TypingDataRuntime.prefs(this).setWifiOnly(enabled)
                syncTypingDataSettingsUi()
            },
            onManageExcludedAppsClick = { showExcludedAppsDialog() },
            onSyncNowClick = { runTypingDataManualSync() },
            onViewCacheClick = { showLocalCacheViewerDialog() },
            onExportCacheClick = { launchExportTypingCacheDocument() },
            onClearCacheClick = { confirmClearLocalTypingCache() },
            onDeleteRemote24hClick = { confirmDeleteRemoteTypingRecords(RemoteDeleteRange.LAST_24H) },
            onDeleteRemoteAllClick = { confirmDeleteRemoteTypingRecords(RemoteDeleteRange.ALL) },
        )
        typingDataSection = section
        return section
    }

    private fun dialogThemeRes(): Int = if (isDarkTheme) {
        android.R.style.Theme_Material_Dialog_Alert
    } else {
        android.R.style.Theme_Material_Light_Dialog_Alert
    }

    private fun showPauseSyncDialog() {
        val options = arrayOf("暂停 1 小时", "暂停到明天（00:00 自动恢复）", "关闭同步")
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("暂停打字数据同步")
            .setItems(options) { _, which ->
                val prefs = TypingDataRuntime.prefs(this)
                when (which) {
                    0 -> {
                        prefs.pauseOneHour()
                        typingFeedbackMessage = "已暂停同步 1 小时，可随时恢复"
                        typingFeedbackIsError = false
                    }
                    1 -> {
                        prefs.pauseUntilTomorrow()
                        typingFeedbackMessage = "已暂停同步至明天，可随时恢复"
                        typingFeedbackIsError = false
                    }
                    2 -> {
                        prefs.setTier(TypingSyncTier.OFF)
                        typingFeedbackMessage = "已关闭打字数据同步"
                        typingFeedbackIsError = false
                        syncPairingSettingsUi()
                    }
                }
                syncTypingDataSettingsUi()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showExcludedAppsDialog() {
        val prefs = TypingDataRuntime.prefs(this)
        val excluded = prefs.userExcludedPackages()
        val recent = prefs.recentApps()
        val entries = LinkedHashMap<String, String>()
        for (app in recent) {
            entries[app.packageName] = "${app.appLabel} (${app.packageName})"
        }
        for (pkg in excluded.sorted()) {
            if (!entries.containsKey(pkg)) {
                val label = TypingDataRuntime.cachedAppLabel(pkg)
                entries[pkg] = if (!label.isNullOrBlank()) "$label ($pkg)" else pkg
            }
        }

        if (entries.isEmpty()) {
            AlertDialog.Builder(this, dialogThemeRes())
                .setTitle("不记录的 App")
                .setMessage(
                    "密码管理器、无痕模式与银行/支付应用始终强制排除，不可取消。\n\n" +
                        "你也可以手动添加其他应用包名；在日常使用键盘后，最近用过的非敏感应用也会出现在这里供一键排除。",
                )
                .setNeutralButton("手动添加包名") { _, _ -> showAddExcludedPackageDialog() }
                .setPositiveButton("知道了", null)
                .show()
            return
        }

        val packages = entries.keys.toList()
        val labels = entries.values.toTypedArray()
        val checked = BooleanArray(packages.size) { idx -> packages[idx] in excluded }

        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("不记录的 App（勾选即排除）")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val pkg = packages[which]
                if (isChecked) {
                    prefs.excludePackage(pkg)
                    TypingDataRuntime.ioExecutor.execute {
                        val removed = TypingDataRuntime.buffer(this).removeByPackage(pkg)
                        val stats = TypingDataRuntime.buffer(this).stats()
                        runOnUiThread {
                            if (isDestroyedFlag || isFinishing) return@runOnUiThread
                            typingBufferStats = stats
                            if (removed > 0) {
                                typingFeedbackMessage = "已排除该应用，并立即清除 $removed 条待传缓存"
                                typingFeedbackIsError = false
                            }
                            syncTypingDataSettingsUi()
                        }
                    }
                } else {
                    prefs.includePackage(pkg)
                    syncTypingDataSettingsUi()
                }
            }
            .setNeutralButton("手动添加包名") { _, _ -> showAddExcludedPackageDialog() }
            .setPositiveButton("完成") { _, _ -> syncTypingDataSettingsUi() }
            .show()
    }

    private fun showAddExcludedPackageDialog() {
        val density = resources.displayMetrics.density
        val pad = (18f * density).toInt()
        val input = EditText(this).apply {
            hint = "例如 com.example.app"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val wrapper = FrameLayout(this).apply {
            setPadding(pad, (10f * density).toInt(), pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("添加不记录的 App 包名")
            .setView(wrapper)
            .setNegativeButton("取消", null)
            .setPositiveButton("排除") { _, _ ->
                val rawPkg = input.text?.toString()?.trim().orEmpty()
                if (rawPkg.isEmpty()) return@setPositiveButton
                val prefs = TypingDataRuntime.prefs(this)
                if (io.silan.ime.ai.EditorSensitivity.isHardBlockedTypingPackage(rawPkg)) {
                    typingFeedbackMessage = "该应用已在内置隐私保护名单中，始终不会记录"
                    typingFeedbackIsError = false
                    syncTypingDataSettingsUi()
                    return@setPositiveButton
                }
                prefs.excludePackage(rawPkg)
                TypingDataRuntime.ioExecutor.execute {
                    val removed = TypingDataRuntime.buffer(this).removeByPackage(rawPkg)
                    val stats = TypingDataRuntime.buffer(this).stats()
                    runOnUiThread {
                        if (isDestroyedFlag || isFinishing) return@runOnUiThread
                        typingBufferStats = stats
                        typingFeedbackMessage = if (removed > 0) {
                            "已添加排除，并清除 $removed 条待传缓存"
                        } else {
                            "已添加排除应用"
                        }
                        typingFeedbackIsError = false
                        syncTypingDataSettingsUi()
                    }
                }
            }
            .show()
    }

    private fun runTypingDataManualSync() {
        if (typingSyncingNow) return
        typingSyncingNow = true
        typingFeedbackMessage = "正在批量加密上传到你的 Silan…"
        typingFeedbackIsError = false
        syncTypingDataSettingsUi()

        TypingDataRuntime.ioExecutor.execute {
            val result = TypingDataRuntime.uploader(this).syncNow()
            val stats = TypingDataRuntime.buffer(this).stats()
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                typingSyncingNow = false
                typingBufferStats = stats
                when (result) {
                    is TypingUploadResult.Uploaded -> {
                        val total = result.acceptedCount + result.deduplicatedCount
                        typingFeedbackMessage = if (result.remainingCount > 0) {
                            "已同步 $total 条记录，本机剩余 ${result.remainingCount} 条待传"
                        } else {
                            "同步完成 · 已上传 $total 条记录"
                        }
                        typingFeedbackIsError = false
                    }
                    TypingUploadResult.NothingToUpload -> {
                        typingFeedbackMessage = "当前没有待上传的缓存记录"
                        typingFeedbackIsError = false
                    }
                    TypingUploadResult.SkippedWifiOnly -> {
                        typingFeedbackMessage = "已开启「仅在 Wi-Fi 下上传」，当前非 Wi-Fi 网络"
                        typingFeedbackIsError = true
                    }
                    TypingUploadResult.MissingScope -> {
                        typingFeedbackMessage = "缺少 ime:memory:write 权限，请重新扫码配对"
                        typingFeedbackIsError = true
                    }
                    is TypingUploadResult.Revoked -> {
                        typingFeedbackMessage = result.userMessage
                        typingFeedbackIsError = true
                        syncPairingSettingsUi()
                    }
                    is TypingUploadResult.SkippedNotReady -> {
                        typingFeedbackMessage = result.reason
                        typingFeedbackIsError = true
                    }
                    is TypingUploadResult.SkippedBackoff -> {
                        typingFeedbackMessage = "正在退避等待重试"
                        typingFeedbackIsError = true
                    }
                    is TypingUploadResult.Failed -> {
                        typingFeedbackMessage = result.userMessage
                        typingFeedbackIsError = true
                    }
                }
                syncTypingDataSettingsUi()
            }
        }
    }

    private fun showLocalCacheViewerDialog() {
        TypingDataRuntime.ioExecutor.execute {
            val records = TypingDataRuntime.buffer(this).snapshotAll()
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                if (records.isEmpty()) {
                    typingBufferStats = TypingBufferStats()
                    typingFeedbackMessage = "本机加密缓存为空"
                    typingFeedbackIsError = false
                    syncTypingDataSettingsUi()
                    return@runOnUiThread
                }
                val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                val lines = records.asReversed().map { rec ->
                    formatCachePreviewRow(rec, timeFmt)
                }.toTypedArray()
                AlertDialog.Builder(this, dialogThemeRes())
                    .setTitle("本机待传缓存（共 ${records.size} 条）")
                    .setItems(lines, null)
                    .setNeutralButton("导出 JSON") { _, _ -> launchExportTypingCacheDocument() }
                    .setPositiveButton("关闭", null)
                    .show()
            }
        }
    }

    private fun formatCachePreviewRow(record: TypingEventRecord, timeFmt: SimpleDateFormat): String {
        val time = timeFmt.format(Date(record.occurredAtMs))
        val source = record.appLabel?.takeIf { it.isNotBlank() } ?: record.scene
        val preview = record.text.replace('\n', ' ').let {
            if (it.length > 72) it.substring(0, 72) + "…" else it
        }
        return "$time · ${record.kind.displayLabel} · $source\n$preview"
    }

    @Suppress("DEPRECATION")
    private fun launchExportTypingCacheDocument() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "silan-ime-typing-cache-$stamp.json")
        }
        runCatching {
            startActivityForResult(intent, REQ_EXPORT_TYPING_CACHE)
        }.onFailure {
            typingFeedbackMessage = "无法打开系统文件保存器"
            typingFeedbackIsError = true
            syncTypingDataSettingsUi()
        }
    }

    private fun exportTypingCacheToUri(uri: Uri) {
        TypingDataRuntime.ioExecutor.execute {
            val json = TypingDataRuntime.buffer(this).exportJson()
            val saved = runCatching {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(json.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                } != null
            }.getOrDefault(false)
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                typingFeedbackMessage = if (saved) "已导出本机缓存为 JSON 文件" else "导出失败，请检查存储权限"
                typingFeedbackIsError = !saved
                syncTypingDataSettingsUi()
            }
        }
    }

    private fun confirmClearLocalTypingCache() {
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("清空本机未上传缓存？")
            .setMessage("将立即物理删除本机所有尚未上传的加密打字缓存、联想记录与常用语，操作不可撤销。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ ->
                TypingDataRuntime.ioExecutor.execute {
                    TypingDataRuntime.buffer(this).clear()
                    PredictionRuntime.clearAll(this)
                    QuickPhraseRuntime.clearAll(this)
                    runOnUiThread {
                        if (isDestroyedFlag || isFinishing) return@runOnUiThread
                        typingBufferStats = TypingBufferStats()
                        predictionLearnedCount = 0
                        predictionSuppressedCount = 0
                        typingFeedbackMessage = "已清空本机未上传缓存、联想记录与常用语"
                        typingFeedbackIsError = false
                        syncTypingDataSettingsUi()
                        syncPredictionUi()
                        syncQuickPhraseSettingsUi()
                    }
                }
            }
            .show()
    }

    private fun confirmDeleteRemoteTypingRecords(range: RemoteDeleteRange) {
        val title = when (range) {
            RemoteDeleteRange.LAST_24H -> "删除本设备最近 24 小时记录？"
            RemoteDeleteRange.ALL -> "删除本设备上传的全部记录？"
        }
        val message = when (range) {
            RemoteDeleteRange.LAST_24H ->
                "将从你的 Silan 原始打字收件箱中永久删除此设备最近 24 小时上传的记录，不影响其他设备或已确认的长期记忆。"
            RemoteDeleteRange.ALL ->
                "将从你的 Silan 原始打字收件箱中永久删除此设备上传的全部记录，操作不可撤销，不影响其他设备或已确认的长期记忆。"
        }
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("取消", null)
            .setPositiveButton("确认删除") { _, _ ->
                executeRemoteTypingDelete(range)
            }
            .show()
    }

    private fun executeRemoteTypingDelete(range: RemoteDeleteRange) {
        if (typingDeletingRemote) return
        typingDeletingRemote = true
        typingFeedbackMessage = "正在请求 Silan 删除本设备${range.label}…"
        typingFeedbackIsError = false
        syncTypingDataSettingsUi()

        TypingDataRuntime.ioExecutor.execute {
            val result = TypingDataRuntime.uploader(this).deleteRemoteRecords(range)
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                typingDeletingRemote = false
                when (result) {
                    is TypingRemoteDeleteResult.Deleted -> {
                        typingFeedbackMessage = if (result.deletedCount >= 0) {
                            "已删除本设备${result.range.label}（共 ${result.deletedCount} 条）"
                        } else {
                            "已删除本设备${result.range.label}"
                        }
                        typingFeedbackIsError = false
                    }
                    TypingRemoteDeleteResult.NotPaired -> {
                        typingFeedbackMessage = "尚未连接到 Silan"
                        typingFeedbackIsError = true
                    }
                    TypingRemoteDeleteResult.MissingScope -> {
                        typingFeedbackMessage = "缺少 ime:memory:write 权限，无法删除远端记录"
                        typingFeedbackIsError = true
                    }
                    is TypingRemoteDeleteResult.Revoked -> {
                        typingFeedbackMessage = result.userMessage
                        typingFeedbackIsError = true
                        syncPairingSettingsUi()
                    }
                    is TypingRemoteDeleteResult.Failed -> {
                        typingFeedbackMessage = result.userMessage
                        typingFeedbackIsError = true
                    }
                }
                syncTypingDataSettingsUi()
            }
        }
    }

    private fun refreshTypingBufferStatsAndUi() {
        syncTypingDataSettingsUi()
        TypingDataRuntime.ioExecutor.execute {
            val stats = TypingDataRuntime.buffer(this).stats()
            runOnUiThread {
                if (isDestroyedFlag || isFinishing) return@runOnUiThread
                typingBufferStats = stats
                syncTypingDataSettingsUi()
            }
        }
    }

    private fun syncTypingDataSettingsUi() {
        val section = typingDataSection ?: return
        val prefs = TypingDataRuntime.prefs(this)
        val record = prefs.pairingRecord()
        section.render(
            TypingDataSettingsUiState(
                pairingStatus = record.status,
                hasMemoryWriteScope = prefs.hasMemoryWriteScope(record),
                tier = prefs.effectiveTier(),
                pauseRemainingLabel = prefs.formatPauseRemaining(),
                includeAppName = prefs.isIncludeAppNameEnabled(),
                wifiOnly = prefs.isWifiOnly(),
                excludedAppCount = prefs.userExcludedPackages().size,
                bufferCount = typingBufferStats.count,
                bufferBytes = typingBufferStats.totalBytes,
                lastSyncedLabel = TypingDataSettingsSectionView.formatLastSynced(prefs.lastSyncedAtMs()),
                syncingNow = typingSyncingNow,
                deletingRemote = typingDeletingRemote,
                feedbackMessage = typingFeedbackMessage,
                feedbackIsError = typingFeedbackIsError,
            ),
        )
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
                        AiBackendProvider.resetSilanCooldown()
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
                syncVoiceSettingsUi()
                refreshTypingBufferStatsAndUi()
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
                        AiBackendProvider.resetSilanCooldown()
                        pairingErrorMessage = null
                        pairingStatusMessage = "连接正常 · 延迟 ${result.value.latencyMs} ms"
                    }
                    is SilanAuthResult.Failure -> {
                        pairingStatusMessage = null
                        pairingErrorMessage = result.error.userMessage
                    }
                }
                syncPairingSettingsUi()
                syncVoiceSettingsUi()
                refreshTypingBufferStatsAndUi()
            }
        }
    }

    private fun confirmDisconnectSilan() {
        val density = resources.displayMetrics.density
        val padH = (20f * density).toInt()
        val padTop = (6f * density).toInt()
        val clearCacheCheck = CheckBox(this).apply {
            text = "同时清空本机未上传的打字缓存"
            isChecked = true
        }
        val shredCompartmentCheck = CheckBox(this).apply {
            text = "同时销毁 Silan 服务端输入法分舱数据"
            isChecked = false
        }
        val checkWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padTop, padH, 0)
            addView(clearCacheCheck)
            addView(shredCompartmentCheck)
        }
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("断开与 Silan 的连接？")
            .setMessage("断开后将立即清除本机访问令牌与硬件密钥，并尝试通知 Silan 撤销此设备会话。本地打字不受影响。")
            .setView(checkWrapper)
            .setNegativeButton("取消", null)
            .setPositiveButton("断开") { _, _ ->
                val shouldClearCache = clearCacheCheck.isChecked
                val shouldShred = shredCompartmentCheck.isChecked
                val client = pairingAuthClient ?: return@setPositiveButton
                pairingExecutor.execute {
                    client.disconnect(shredCompartment = shouldShred)
                    if (shouldClearCache) {
                        TypingDataRuntime.buffer(this).clear()
                    }
                    val updatedStats = TypingDataRuntime.buffer(this).stats()
                    runOnUiThread {
                        if (isDestroyedFlag || isFinishing) return@runOnUiThread
                        AiBackendProvider.resetSilanCooldown()
                        pairingInFlight = false
                        pairingTestingLatency = false
                        pairingErrorMessage = null
                        pairingStatusMessage = null
                        typingBufferStats = updatedStats
                        typingFeedbackMessage = null
                        syncPairingSettingsUi()
                        syncVoiceSettingsUi()
                        syncSilanVoiceRemoteUi()
                        syncTypingDataSettingsUi()
                        syncTelemetrySettingsUi()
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
        syncSilanSpaceUi()
        syncSilanVoiceRemoteUi()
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
                aiConfigured = AiBackendProvider.isConfigured(this),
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

    private fun buildSplitMarginSection(palette: Palette, isDark: Boolean): SplitMarginSettingsSectionView {
        val section = SplitMarginSettingsSectionView(
            context = this,
            palette = palette,
            isDark = isDark,
            onMarginChanged = { marginDp ->
                FeelPrefs.setSplitSideMarginDp(this, marginDp)
            },
            onResetClick = {
                FeelPrefs.resetSplitSideMarginDp(this)
                syncSplitMarginUi()
            },
        )
        splitMarginSection = section
        return section
    }

    private fun syncSplitMarginUi() {
        val section = splitMarginSection ?: return
        val swDp = resources.configuration.smallestScreenWidthDp
        val isTablet = swDp >= FeelDimens.TABLET_MIN_SMALLEST_WIDTH_DP
        val maxMarginDp = if (isTablet) {
            computeMaxSplitSideMarginDp(
                landscapeWidthDp = resolveTabletLandscapeWidthDp(),
                smallestScreenWidthDp = swDp,
            )
        } else {
            0f
        }
        section.render(
            SplitMarginSettingsUiState(
                isTablet = isTablet,
                marginDp = FeelPrefs.splitSideMarginDp(this),
                maxMarginDp = maxMarginDp,
            ),
        )
    }

    private fun resolveTabletLandscapeWidthDp(): Float {
        val density = resources.displayMetrics.density
        if (density <= 0f) return 0f
        val (wPx, hPx) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            resources.displayMetrics.widthPixels to resources.displayMetrics.heightPixels
        }
        return maxOf(wPx, hPx) / density
    }

    private fun buildInputSchemeRow(palette: Palette): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        fun dpf(v: Float) = v * density

        val options = listOf(RimeInputScheme.PINYIN, RimeInputScheme.SHUANGPIN_XIAOHE)
        val buttons = ArrayList<Pair<RimeInputScheme, TextView>>(options.size)

        val track = LinearLayout(this).apply {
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
        for (scheme in options) {
            val tv = TextView(this).apply {
                text = scheme.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                minWidth = dp(58f)
                setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
                setOnClickListener {
                    if (!RimeEngine.ready) return@setOnClickListener
                    val target = if (scheme == RimeInputScheme.PINYIN && fuzzySwitch?.isChecked == true) {
                        RimeInputScheme.PINYIN_FUZZY
                    } else {
                        scheme
                    }
                    RimeEngine.setScheme(target)
                    syncFuzzyPinyinUi(loadFailed = false)
                }
            }
            buttons.add(scheme to tv)
            track.addView(tv)
        }
        schemeButtons = buttons

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16f), 0, 0)
            addView(
                TextView(context).apply {
                    text = "中文方案"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(track)
        }.also { schemeRow = it }
    }

    private fun buildSilanSpaceRow(palette: Palette): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        val valueTv = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.accent)
        }
        silanSpaceValue = valueTv
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, dp(12f), 0, dp(2f))
            addView(
                TextView(context).apply {
                    text = "Silan 目标空间（spaceId）"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                },
            )
            addView(valueTv)
            setOnClickListener { showSilanSpacePickerDialog() }
        }.also { silanSpaceRow = it }
    }

    private fun syncSilanSpaceUi() {
        val row = silanSpaceRow ?: return
        val valueTv = silanSpaceValue ?: return
        val record = pairingPrefs?.load()
        if (record == null || !record.isPaired || record.allowedSpaceIds.isEmpty()) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE
        valueTv.text = record.selectedSpaceId.ifBlank { "默认空间" }
    }

    private fun showSilanSpacePickerDialog() {
        val prefs = pairingPrefs ?: return
        val record = prefs.load()
        val spaces = record.allowedSpaceIds.sorted()
        if (spaces.isEmpty()) return
        val labels = (listOf("默认空间") + spaces).toTypedArray()
        AlertDialog.Builder(this, dialogThemeRes())
            .setTitle("选择 Silan 目标空间")
            .setItems(labels) { _, which ->
                val chosen = if (which == 0) null else spaces[which - 1]
                prefs.setSelectedSpaceId(chosen)
                syncSilanSpaceUi()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun buildSilanVoiceRemoteRow(palette: Palette, isDark: Boolean): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Float) = (v * density).toInt()
        val toggle = Switch(this).apply {
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    if (isDark) palette.btn else palette.key,
                    if (isDark) palette.fnInk else palette.key,
                ),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(palette.accent, if (isDark) palette.keyPressed else palette.fnPressed),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (updatingSilanVoiceRemoteSwitch) return@setOnCheckedChangeListener
                VoicePrefs.setPreferSilanVoiceTranscribe(this@SetupActivity, isChecked)
            }
        }
        silanVoiceRemoteSwitch = toggle
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(0, dp(12f), 0, dp(4f))
            val labels = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(context).apply {
                        text = "优先使用 Silan 电脑端语音转写"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = "已授权 ime:voice:transcribe；未下载离线模型时也会自动使用"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.hintInk)
                        setPadding(0, dp(2f), dp(12f), 0)
                    },
                )
            }
            addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(toggle)
        }.also { silanVoiceRemoteRow = it }
    }

    private fun syncSilanVoiceRemoteUi() {
        val row = silanVoiceRemoteRow ?: return
        val toggle = silanVoiceRemoteSwitch ?: return
        val available = VoiceRuntime.isRemoteSilanVoiceAvailable(this)
        row.visibility = if (available) View.VISIBLE else View.GONE
        updatingSilanVoiceRemoteSwitch = true
        toggle.isChecked = VoicePrefs.isPreferSilanVoiceTranscribe(this)
        updatingSilanVoiceRemoteSwitch = false
    }

    private fun buildTelemetrySettingsSection(palette: Palette, isDark: Boolean): TelemetrySettingsSectionView {
        val section = TelemetrySettingsSectionView(
            context = this,
            palette = palette,
            isDark = isDark,
            onToggleEnabled = { enabled ->
                TelemetryPrefs.setEnabled(this, enabled)
                telemetryFeedbackMessage = if (enabled) "已开启本地性能遥测" else "已关闭本地性能遥测"
                syncTelemetrySettingsUi()
            },
            onCopyJson = {
                val json = TelemetryRuntime.store(this).exportJson()
                val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Silan IME Telemetry", json))
                telemetryFeedbackMessage = "已复制匿名诊断 JSON（${json.length} 字符）"
                syncTelemetrySettingsUi()
            },
            onReset = {
                TelemetryRuntime.store(this).reset()
                telemetryFeedbackMessage = "已清空本地统计记录"
                syncTelemetrySettingsUi()
            },
        )
        telemetrySection = section
        return section
    }

    private fun syncTelemetrySettingsUi() {
        val section = telemetrySection ?: return
        section.render(
            TelemetrySettingsUiState(
                enabled = TelemetryPrefs.isEnabled(this),
                snapshot = TelemetryRuntime.store(this).snapshot(),
                feedbackMessage = telemetryFeedbackMessage,
            ),
        )
    }

    private fun syncFuzzyPinyinUi(loadFailed: Boolean) {
        val ready = RimeEngine.ready
        val scheme = if (ready) RimeEngine.currentScheme() else RimeInputScheme.PINYIN
        val isShuangpin = scheme == RimeInputScheme.SHUANGPIN_XIAOHE

        schemeRow?.alpha = if (ready) 1f else 0.48f
        val palette = currentPalette
        val density = resources.displayMetrics.density
        if (palette != null) {
            for ((option, tv) in schemeButtons) {
                val active = (option == RimeInputScheme.SHUANGPIN_XIAOHE && isShuangpin) ||
                    (option == RimeInputScheme.PINYIN && !isShuangpin)
                tv.typeface = if (active) ImeTypefaces.medium else ImeTypefaces.regular
                tv.setTextColor(if (active) palette.ink else palette.ink2)
                tv.background = if (active) {
                    roundedRect(
                        fillColor = palette.key,
                        borderColor = palette.keyBorder,
                        borderWidthPx = (1f * density).toInt().coerceAtLeast(1),
                        radiusPx = 6f * density,
                    )
                } else {
                    null
                }
            }
        }

        val row = fuzzyRow ?: return
        val sub = fuzzySubtitle ?: return
        val toggle = fuzzySwitch ?: return

        updatingFuzzySwitch = true
        toggle.isEnabled = ready && !isShuangpin
        toggle.isChecked = if (ready && !isShuangpin) RimeEngine.isFuzzyPinyinEnabled() else false
        updatingFuzzySwitch = false

        row.alpha = if (ready && !isShuangpin) 1f else 0.48f
        sub.text = when {
            isShuangpin -> "小鹤双拼模式不适用全拼模糊音"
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

    private fun skinRow(
        initial: KeyboardSkinId,
        palette: Palette,
        topPad: Int,
        onSelect: (KeyboardSkinId) -> Unit,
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
                    text = "键盘外观"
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
            val buttons = ArrayList<Pair<KeyboardSkinId, TextView>>(KeyboardSkinId.entries.size)

            fun renderSelection() {
                for ((skinId, tv) in buttons) {
                    val active = skinId == selected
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

            for (skinId in KeyboardSkinId.entries) {
                val tv = TextView(context).apply {
                    text = skinId.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    gravity = Gravity.CENTER
                    minWidth = dp(68f)
                    setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                    setOnClickListener {
                        if (selected == skinId) return@setOnClickListener
                        selected = skinId
                        renderSelection()
                        onSelect(skinId)
                    }
                }
                buttons.add(skinId to tv)
                track.addView(tv)
            }
            renderSelection()
            addView(track)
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

    companion object {
        const val EXTRA_OPEN_SECTION = "io.silan.ime.extra.OPEN_SECTION"
        const val EXTRA_ADD_PHRASE = "io.silan.ime.extra.ADD_PHRASE"
        const val EXTRA_EDIT_PHRASE_ID = "io.silan.ime.extra.EDIT_PHRASE_ID"
        const val SECTION_QUICK_PHRASES = "quick_phrases"

        fun quickPhrasesIntent(
            context: android.content.Context,
            addNew: Boolean = false,
            editPhraseId: String? = null,
        ): Intent = Intent(context, SetupActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_SECTION, SECTION_QUICK_PHRASES)
            putExtra(EXTRA_ADD_PHRASE, addNew)
            if (editPhraseId != null) {
                putExtra(EXTRA_EDIT_PHRASE_ID, editPhraseId)
            }
        }

        private const val REQ_MIC_PERMISSION = 4001
        private const val REQ_SILAN_PAIRING = 4002
        private const val REQ_EXPORT_TYPING_CACHE = 4003
        private const val MODEL_HINT = "点「获取模型列表」选择，或手动填写"
        private const val MAX_CONTENT_WIDTH_DP = 520f
        private const val FUZZY_PINYIN_DESC = "z/zh、c/ch、s/sh、n/l、前后鼻音"
        private const val COLOR_ERROR_LIGHT = 0xFFB42318.toInt()
        private const val COLOR_ERROR_DARK = 0xFFF97066.toInt()
    }
}
