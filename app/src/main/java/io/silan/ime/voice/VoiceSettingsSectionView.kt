package io.silan.ime.voice

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.Palette
import java.util.Locale

enum class MicPermissionUiState {
    GRANTED,
    NOT_GRANTED,
    PERMANENTLY_DENIED,
}

data class VoiceSettingsUiState(
    val modelSpec: VoiceModelSpec = VoiceModelManifest.DEFAULT,
    val downloadState: VoiceDownloadState = VoiceDownloadState.NotInstalled(),
    val micPermission: MicPermissionUiState = MicPermissionUiState.NOT_GRANTED,
    val aiConfigured: Boolean = false,
    val autoPolishEnabled: Boolean = true,
)

/**
 * Self-contained "语音输入" settings section embedded in [io.silan.ime.SetupActivity]
 * and directly renderable in Paparazzi screenshot tests.
 */
class VoiceSettingsSectionView(
    context: Context,
    private val palette: Palette,
    private val isDark: Boolean,
    private val onDownloadClick: () -> Unit = {},
    private val onCancelDownloadClick: () -> Unit = {},
    private val onClearCacheClick: () -> Unit = {},
    private val onDeleteModelClick: () -> Unit = {},
    private val onRequestMicPermissionClick: () -> Unit = {},
    private val onAutoPolishChanged: (Boolean) -> Unit = {},
) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val statusBadge: TextView
    private val modelNameText: TextView
    private val modelSizeText: TextView
    private val modelDetailText: TextView
    private val progressBar: VoiceProgressBarView
    private val primaryActionButton: Button
    private val secondaryActionButton: Button
    private val actionsRow: LinearLayout

    private val micSubtitle: TextView
    private val micGrantedBadge: TextView
    private val micActionButton: Button

    private val polishRow: LinearLayout
    private val polishSubtitle: TextView
    private val polishSwitch: Switch

    private var updatingPolishSwitch = false

    init {
        orientation = VERTICAL

        statusBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
        }

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = "语音输入"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(statusBadge)
        }

        val sectionDesc = TextView(context).apply {
            text = "端侧中英双语流式识别，模型按需下载且绝不打包进应用，音频仅在本地处理"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(3f), 0, dp(14f))
        }

        modelNameText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
        }
        modelSizeText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
        }
        val modelTitleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(modelNameText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
            addView(modelSizeText)
        }

        modelDetailText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setPadding(0, dp(4f), 0, 0)
        }

        progressBar = VoiceProgressBarView(
            context = context,
            trackColor = palette.fn,
            fillColor = palette.accent,
            cornerRadiusPx = dpf(3f),
        ).apply {
            visibility = View.GONE
        }

        primaryActionButton = Button(context).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.btnInk)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            stateListAnimator = null
            setPadding(dp(16f), dp(9f), dp(16f), dp(9f))
            background = pressableRoundedRect(
                normalColor = palette.btn,
                pressedColor = blendAlpha(palette.btn, if (isDark) 0.85f else 0.88f),
                borderColor = palette.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        }

        secondaryActionButton = Button(context).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            minHeight = dp(42f)
            minimumHeight = dp(42f)
            stateListAnimator = null
            setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
            background = pressableRoundedRect(
                normalColor = palette.fn,
                pressedColor = palette.fnPressed,
                borderColor = palette.fnBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        }

        actionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(primaryActionButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(
                secondaryActionButton,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(10f)
                },
            )
        }

        val modelCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(14f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(modelTitleRow)
            addView(modelDetailText)
            addView(
                progressBar,
                LayoutParams(LayoutParams.MATCH_PARENT, dp(6f)).apply {
                    topMargin = dp(10f)
                },
            )
            addView(
                actionsRow,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12f)
                },
            )
        }

        micSubtitle = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, 0)
        }
        micGrantedBadge = TextView(context).apply {
            text = "已授权"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.accent)
        }
        micActionButton = Button(context).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
            minHeight = dp(34f)
            minimumHeight = dp(34f)
            minWidth = 0
            minimumWidth = 0
            stateListAnimator = null
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = pressableRoundedRect(
                normalColor = palette.key,
                pressedColor = palette.keyPressed,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { onRequestMicPermissionClick() }
        }
        val micRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16f), 0, dp(4f))
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    TextView(context).apply {
                        text = "麦克风权限"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(micSubtitle)
            }
            addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12f) })
            addView(micGrantedBadge)
            addView(micActionButton)
        }

        polishSubtitle = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, 0)
        }
        polishSwitch = Switch(context).apply {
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
                if (updatingPolishSwitch) return@setOnCheckedChangeListener
                onAutoPolishChanged(isChecked)
            }
        }
        polishRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16f), 0, dp(4f))
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    TextView(context).apply {
                        text = "松手后用 AI 整理成书面文字"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(polishSubtitle)
            }
            addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(12f) })
            addView(polishSwitch)
        }

        addView(headerRow)
        addView(sectionDesc)
        addView(modelCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(micRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(polishRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun render(state: VoiceSettingsUiState) {
        val spec = state.modelSpec
        val totalMb = formatMiB(spec.totalBytes)
        modelNameText.text = spec.displayName
        modelSizeText.text = "${totalMb} MB"

        when (val dl = state.downloadState) {
            is VoiceDownloadState.NotInstalled -> {
                statusBadge.text = if (dl.hasPartialCache) "已暂停" else "未下载"
                statusBadge.setTextColor(palette.hintInk)
                progressBar.visibility = View.GONE
                modelDetailText.setTextColor(palette.ink2)
                if (dl.hasPartialCache) {
                    val cachedMb = formatMiB(dl.cachedBytes)
                    modelDetailText.text = "已缓存 $cachedMb / $totalMb MB，支持断点续传"
                    configurePrimaryButton(text = "继续下载", enabled = true, onClick = onDownloadClick)
                    configureSecondaryButton(
                        visible = true,
                        fullWidth = false,
                        text = "清除缓存",
                        destructive = false,
                        onClick = onClearCacheClick,
                    )
                } else {
                    modelDetailText.text = "未下载 · 支持断点续传与 SHA-256 校验，随时可删除释放空间"
                    configurePrimaryButton(text = "下载语音模型（约 ${totalMb} MB）", enabled = true, onClick = onDownloadClick)
                    configureSecondaryButton(visible = false, fullWidth = false, text = "", destructive = false, onClick = {})
                }
            }

            is VoiceDownloadState.Downloading -> {
                val pct = dl.progressPercent
                val curMb = formatMiB(dl.downloadedBytes)
                statusBadge.text = "下载中 $pct%"
                statusBadge.setTextColor(palette.accent)
                modelDetailText.setTextColor(palette.ink2)
                modelDetailText.text = "正在下载 $pct%（$curMb / $totalMb MB）· 校验后自动启用"
                progressBar.visibility = View.VISIBLE
                progressBar.progress = pct / 100f
                primaryActionButton.visibility = View.GONE
                configureSecondaryButton(
                    visible = true,
                    fullWidth = true,
                    text = "取消下载",
                    destructive = false,
                    onClick = onCancelDownloadClick,
                )
            }

            is VoiceDownloadState.Verifying -> {
                statusBadge.text = "校验中…"
                statusBadge.setTextColor(palette.accent)
                modelDetailText.setTextColor(palette.ink2)
                modelDetailText.text = "正在校验 SHA-256 完整性并切换模型目录…"
                progressBar.visibility = View.VISIBLE
                progressBar.progress = 1f
                configurePrimaryButton(text = "校验中…", enabled = false, onClick = {})
                configureSecondaryButton(visible = false, fullWidth = false, text = "", destructive = false, onClick = {})
            }

            is VoiceDownloadState.Ready -> {
                val installedMb = formatMiB(dl.paths.totalBytes)
                statusBadge.text = "已就绪"
                statusBadge.setTextColor(palette.accent)
                modelSizeText.text = "已占 $installedMb MB"
                modelDetailText.setTextColor(palette.ink2)
                modelDetailText.text = "离线模型已就绪（${spec.license} · 本地运行）"
                progressBar.visibility = View.GONE
                primaryActionButton.visibility = View.GONE
                configureSecondaryButton(
                    visible = true,
                    fullWidth = true,
                    text = "删除模型（释放 $installedMb MB）",
                    destructive = true,
                    onClick = onDeleteModelClick,
                )
            }

            is VoiceDownloadState.Failed -> {
                statusBadge.text = "下载失败"
                statusBadge.setTextColor(palette.errorInk)
                modelDetailText.setTextColor(palette.errorInk)
                modelDetailText.text = dl.message
                progressBar.visibility = View.GONE
                val primaryText = if (dl.hasPartialCache) "继续下载" else "重试下载"
                configurePrimaryButton(text = primaryText, enabled = true, onClick = onDownloadClick)
                configureSecondaryButton(
                    visible = dl.hasPartialCache,
                    fullWidth = false,
                    text = "清除缓存",
                    destructive = false,
                    onClick = onClearCacheClick,
                )
            }
        }

        when (state.micPermission) {
            MicPermissionUiState.GRANTED -> {
                micSubtitle.text = "已授权，按住麦克风即可离线语音输入"
                micGrantedBadge.visibility = View.VISIBLE
                micActionButton.visibility = View.GONE
            }
            MicPermissionUiState.NOT_GRANTED -> {
                micSubtitle.text = "尚未授权 · 仅按住麦克风时开麦，松手立刻关麦"
                micGrantedBadge.visibility = View.GONE
                micActionButton.visibility = View.VISIBLE
                micActionButton.text = "去授权"
            }
            MicPermissionUiState.PERMANENTLY_DENIED -> {
                micSubtitle.text = "权限已关闭 · 请前往系统设置开启麦克风权限"
                micGrantedBadge.visibility = View.GONE
                micActionButton.visibility = View.VISIBLE
                micActionButton.text = "去系统设置"
            }
        }

        updatingPolishSwitch = true
        if (state.aiConfigured) {
            polishRow.alpha = 1f
            polishSwitch.isEnabled = true
            polishSwitch.isChecked = state.autoPolishEnabled
            polishSubtitle.text = "自动去除口头禅、纠正改口与润色标点；断网时自动保留原话"
        } else {
            polishRow.alpha = 0.55f
            polishSwitch.isEnabled = false
            polishSwitch.isChecked = false
            polishSubtitle.text = "配置上方 AI 接口后自动可用，未配置时直接上屏原话"
        }
        updatingPolishSwitch = false
    }

    private fun configurePrimaryButton(
        text: String,
        enabled: Boolean,
        onClick: () -> Unit,
    ) {
        primaryActionButton.visibility = View.VISIBLE
        primaryActionButton.text = text
        primaryActionButton.isEnabled = enabled
        primaryActionButton.alpha = if (enabled) 1f else 0.55f
        primaryActionButton.setOnClickListener { if (enabled) onClick() }
    }

    private fun configureSecondaryButton(
        visible: Boolean,
        fullWidth: Boolean,
        text: String,
        destructive: Boolean,
        onClick: () -> Unit,
    ) {
        secondaryActionButton.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        secondaryActionButton.text = text
        secondaryActionButton.setTextColor(if (destructive) palette.errorInk else palette.ink2)
        secondaryActionButton.typeface = if (destructive) ImeTypefaces.medium else ImeTypefaces.regular
        secondaryActionButton.background = if (destructive) {
            pressableRoundedRect(
                normalColor = palette.errorSoft,
                pressedColor = blendAlpha(palette.errorSoft, 1.35f),
                borderColor = blendAlpha(palette.errorInk, 0.22f),
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        } else {
            pressableRoundedRect(
                normalColor = palette.fn,
                pressedColor = palette.fnPressed,
                borderColor = palette.fnBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        }
        val lp = if (fullWidth) {
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        } else {
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(10f)
            }
        }
        secondaryActionButton.layoutParams = lp
        secondaryActionButton.setOnClickListener { onClick() }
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
        internal fun formatMiB(bytes: Long): String {
            val mib = bytes.toDouble() / (1024.0 * 1024.0)
            return if (mib >= 100.0) {
                String.format(Locale.US, "%.0f", mib)
            } else {
                String.format(Locale.US, "%.1f", mib)
            }
        }
    }
}

private class VoiceProgressBarView(
    context: Context,
    trackColor: Int,
    fillColor: Int,
    private val cornerRadiusPx: Float,
) : View(context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = trackColor
        style = Paint.Style.FILL
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillColor
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    var progress: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, trackPaint)
        if (progress > 0f) {
            val fillW = (w * progress).coerceIn(cornerRadiusPx * 2f, w)
            rect.set(0f, 0f, fillW, h)
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, fillPaint)
        }
    }
}
