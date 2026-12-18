package io.silan.ime.telemetry

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TelemetrySettingsUiState(
    val enabled: Boolean = true,
    val snapshot: TelemetrySnapshot,
    val feedbackMessage: String? = null,
)

/**
 * Local privacy-safe performance telemetry & outbound transparency panel for [io.silan.ime.SetupActivity].
 * Displays only aggregate numeric metrics and redacted outbound metadata (zero user text/PII).
 */
@SuppressLint("ViewConstructor")
class TelemetrySettingsSectionView(
    context: Context,
    private val palette: Palette,
    private val isDark: Boolean,
    private val onToggleEnabled: (Boolean) -> Unit,
    private val onCopyJson: () -> Unit,
    private val onReset: () -> Unit,
) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private fun dpf(v: Float) = v * density

    private var binding = false
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val enabledSwitch: Switch
    private val summaryText: TextView
    private val auditHeaderText: TextView
    private val auditListText: TextView
    private val feedbackText: TextView
    private val copyJsonButton: Button
    private val resetButton: Button

    init {
        orientation = VERTICAL

        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(
                TextView(context).apply {
                    text = "性能遥测与联网透明"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
            )
            addView(
                TextView(context).apply {
                    text = "仅存本机匿名延迟与计数，绝不记录任何输入正文"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.hintInk)
                    setPadding(0, dp(2f), dp(12f), 0)
                },
            )
        }
        enabledSwitch = Switch(context).apply {
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(
                    if (isDark) palette.btn else palette.key,
                    if (isDark) palette.fnInk else palette.key,
                ),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(palette.accent, palette.fnBorder),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (!binding) {
                    onToggleEnabled(isChecked)
                }
            }
        }
        headerRow.addView(titleCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(enabledSwitch)
        addView(headerRow)

        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
        }
        summaryText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setLineSpacing(dpf(3f), 1f)
        }
        auditHeaderText = TextView(context).apply {
            text = "最近联网记录（仅元数据，不含正文）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
            setPadding(0, dp(10f), 0, dp(4f))
        }
        auditListText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setLineSpacing(dpf(2f), 1f)
        }
        card.addView(summaryText)
        card.addView(auditHeaderText)
        card.addView(auditListText)
        addView(
            card,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        val actionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        copyJsonButton = actionButton("复制诊断 JSON") { onCopyJson() }
        resetButton = actionButton("清空统计") { onReset() }
        actionsRow.addView(
            copyJsonButton,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
        )
        actionsRow.addView(
            resetButton,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(
            actionsRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )

        feedbackText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.accent)
            setPadding(0, dp(6f), 0, 0)
            visibility = View.GONE
        }
        addView(feedbackText)
    }

    fun render(state: TelemetrySettingsUiState) {
        binding = true
        enabledSwitch.isChecked = state.enabled
        binding = false

        val snap = state.snapshot
        val t = snap.typing
        val aiCalls = snap.aiByTask.values.sumOf { it.calls }
        val aiTokens = snap.aiByTask.values.sumOf { it.promptTokens + it.completionTokens }
        val aiErrors = snap.aiByTask.values.sumOf { it.errors }
        val v = snap.voice
        val s = snap.sync

        summaryText.text = buildString {
            append(
                String.format(
                    Locale.US,
                    "击键延迟：P50 %.2f ms · P95 %.2f ms · >16ms %.1f%%（%d 次）\n",
                    t.keyToCandidates.p50Ms,
                    t.keyToCandidates.p95Ms,
                    t.keyToCandidates.overBudgetRate * 100.0,
                    t.keyToCandidates.totalCount,
                ),
            )
            append(
                String.format(
                    Locale.US,
                    "引擎/启动：Rime P95 %.2f ms · 弹起 P95 %.2f ms · 面板 P95 %.2f ms\n",
                    t.rimeJni.p95Ms,
                    t.startInputView.p95Ms,
                    t.panelOpen.p95Ms,
                ),
            )
            append(
                String.format(
                    Locale.US,
                    "打字命中：首词 %.1f%% · 联想 %.1f%% · 候选复用 %.1f%% · 布局缓存命中 %d\n",
                    t.top1HitRate * 100.0,
                    t.nextWordAcceptRate * 100.0,
                    t.candidateViewReuseRate * 100.0,
                    t.layoutCacheHits,
                ),
            )
            append(
                String.format(
                    Locale.US,
                    "AI / 语音：AI %d 次（错误 %d，Token %d）· 语音 %d 次（本地 %d / Silan %d）\n",
                    aiCalls,
                    aiErrors,
                    aiTokens,
                    v.totalUtterances,
                    v.localUtterances,
                    v.remoteSilanUtterances,
                ),
            )
            append(
                String.format(
                    Locale.US,
                    "同步健康：已上传 %d · 去重 %d · 续期成功 %d/%d · 写盘 %d 次",
                    s.eventsAccepted,
                    s.eventsDeduplicated,
                    s.authRefreshesOk,
                    s.authRefreshesOk + s.authRefreshesFailed,
                    s.bufferFlushes,
                ),
            )
        }

        val recent = snap.recentOutbound.takeLast(5).asReversed()
        if (recent.isEmpty()) {
            auditListText.text = "暂无联网请求（离线打字零联网）"
        } else {
            auditListText.text = recent.joinToString("\n") { entry ->
                val ts = timeFormat.format(Date(entry.timestampMs))
                val statusLabel = when {
                    entry.httpStatus != null -> "HTTP ${entry.httpStatus}"
                    entry.succeeded -> "OK"
                    else -> "失败"
                }
                "$ts · ${entry.target.label} · ${entry.category.label} · ${entry.payloadUnits}u · ${entry.latencyMs}ms · $statusLabel"
            }
        }

        if (state.feedbackMessage.isNullOrBlank()) {
            feedbackText.visibility = View.GONE
        } else {
            feedbackText.text = state.feedbackMessage
            feedbackText.visibility = View.VISIBLE
        }
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.ink)
        minHeight = dp(40f)
        minimumHeight = dp(40f)
        stateListAnimator = null
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        background = pressableRoundedRect(
            normalColor = palette.key,
            pressedColor = palette.keyPressed,
            borderColor = palette.keyBorder,
            borderWidthPx = dp(1f).coerceAtLeast(1),
            radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
        )
        setOnClickListener { onClick() }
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

    @Suppress("unused")
    private fun blendAlpha(color: Int, alphaScale: Float): Int {
        val a = ((Color.alpha(color) * alphaScale).toInt()).coerceIn(0, 255)
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }
}
