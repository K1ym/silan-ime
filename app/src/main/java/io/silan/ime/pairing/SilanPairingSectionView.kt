package io.silan.ime.pairing

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.Palette

enum class SilanPairingUiStatus {
    UNPAIRED,
    PAIRING,
    PAIRED,
    ERROR,
    REVOKED,
}

data class SilanPairingUiState(
    val status: SilanPairingUiStatus = SilanPairingUiStatus.UNPAIRED,
    val environmentName: String = "",
    val serverBaseUrl: String = "",
    val transportKind: SilanTransportKind? = null,
    val grantedScopes: Set<String> = emptySet(),
    val testingConnection: Boolean = false,
    val latencyMs: Long? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val showDataSyncOptInCard: Boolean = false,
    val typingDataSyncEnabled: Boolean = false,
)

/**
 * Self-contained "连接到我的 Silan" settings section embedded in [io.silan.ime.SetupActivity]
 * and directly renderable in Paparazzi screenshot tests.
 */
class SilanPairingSectionView(
    context: Context,
    private val palette: Palette,
    private val isDark: Boolean,
    private val onScanClick: () -> Unit = {},
    private val onPasteClick: () -> Unit = {},
    private val onTestLatencyClick: () -> Unit = {},
    private val onRepairClick: () -> Unit = {},
    private val onDisconnectClick: () -> Unit = {},
    private val onTypingDataSyncChanged: (Boolean) -> Unit = {},
) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val statusBadge: TextView
    private val cardTitleText: TextView
    private val transportBadge: TextView
    private val endpointText: TextView
    private val detailText: TextView
    private val lanHintText: TextView
    private val statusLineText: TextView
    private val primaryButton: Button
    private val secondaryButton: Button
    private val destructiveButton: Button

    private val optInCard: LinearLayout
    private val optInBadge: TextView
    private val optInCheckbox: CheckBox
    private val optInFootNote: TextView

    private var updatingOptInCheckbox = false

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
                    text = "连接到我的 Silan"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(statusBadge)
        }

        val sectionDesc = TextView(context).apply {
            text = "扫码连接你自己的 Silan，仅申请输入法最小权限；基本打字始终完全离线可用"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(3f), 0, dp(14f))
        }

        cardTitleText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        transportBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = ImeTypefaces.medium
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            visibility = View.GONE
        }

        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(cardTitleText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) })
            addView(transportBadge)
        }

        endpointText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(3f), 0, 0)
            visibility = View.GONE
        }

        detailText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setPadding(0, dp(5f), 0, 0)
        }

        lanHintText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.warnInk)
            setPadding(0, dp(4f), 0, 0)
            visibility = View.GONE
        }

        statusLineText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.accent)
            setPadding(0, dp(6f), 0, 0)
            visibility = View.GONE
        }

        primaryButton = Button(context).apply {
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

        secondaryButton = Button(context).apply {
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

        val actionsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(primaryButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(
                secondaryButton,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(10f)
                },
            )
        }

        destructiveButton = Button(context).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.errorInk)
            minHeight = dp(40f)
            minimumHeight = dp(40f)
            stateListAnimator = null
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            background = pressableRoundedRect(
                normalColor = palette.errorSoft,
                pressedColor = blendAlpha(palette.errorSoft, 1.35f),
                borderColor = blendAlpha(palette.errorInk, 0.22f),
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            visibility = View.GONE
        }

        val mainCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(14f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(titleRow)
            addView(endpointText)
            addView(detailText)
            addView(lanHintText)
            addView(statusLineText)
            addView(
                actionsRow,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(12f)
                },
            )
            addView(
                destructiveButton,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                },
            )
        }

        // Post-pairing data-sync opt-in card (checkbox OFF by default).
        optInBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = ImeTypefaces.medium
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        }

        val optInHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = "打字数据同步（可选）"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
            )
            addView(optInBadge)
        }

        val optInDesc = TextView(context).apply {
            text = "开启后，非敏感应用中最终上屏的文字会加密同步到你自己的 Silan，帮助记住常用表达与约定事项。密码框、无痕模式与金融支付应用永不记录，随时可关闭或删除。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setPadding(0, dp(6f), 0, dp(10f))
        }

        optInCheckbox = CheckBox(context).apply {
            isChecked = false
            buttonTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(palette.accent, palette.ink2),
            )
            setOnCheckedChangeListener { _, isChecked ->
                if (updatingOptInCheckbox) return@setOnCheckedChangeListener
                onTypingDataSyncChanged(isChecked)
            }
        }

        val optInLabel = TextView(context).apply {
            text = "同步非敏感应用的最终上屏文字到我的 Silan"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
        }

        val optInCheckRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(42f)
            setPadding(dp(8f), dp(6f), dp(10f), dp(6f))
            background = roundedRect(
                fillColor = palette.fn,
                borderColor = palette.fnBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(optInCheckbox, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(6f)
            })
            addView(optInLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            setOnClickListener { optInCheckbox.toggle() }
        }

        optInFootNote = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(7f), 0, 0)
        }

        optInCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.accentBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(optInHeader)
            addView(optInDesc)
            addView(optInCheckRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(optInFootNote)
            visibility = View.GONE
        }

        addView(headerRow)
        addView(sectionDesc)
        addView(mainCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(
            optInCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
    }

    fun render(state: SilanPairingUiState) {
        when (state.status) {
            SilanPairingUiStatus.UNPAIRED -> renderUnpaired()
            SilanPairingUiStatus.PAIRING -> renderPairing()
            SilanPairingUiStatus.PAIRED -> renderPaired(state)
            SilanPairingUiStatus.ERROR -> renderError(state)
            SilanPairingUiStatus.REVOKED -> renderRevoked(state)
        }

        val showOptIn = state.status == SilanPairingUiStatus.PAIRED && state.showDataSyncOptInCard
        optInCard.visibility = if (showOptIn) View.VISIBLE else View.GONE
        if (showOptIn) {
            updatingOptInCheckbox = true
            optInCheckbox.isChecked = state.typingDataSyncEnabled
            updatingOptInCheckbox = false
            if (state.typingDataSyncEnabled) {
                optInBadge.text = "已开启"
                optInBadge.setTextColor(palette.accent)
                optInBadge.background = roundedRect(
                    fillColor = palette.accentSoft,
                    borderColor = 0,
                    borderWidthPx = 0,
                    radiusPx = dpf(99f),
                )
                optInFootNote.text = "已开启 · 仅存放在你自己的 Silan，随时可关闭或删除"
            } else {
                optInBadge.text = "默认关闭"
                optInBadge.setTextColor(palette.ink2)
                optInBadge.background = roundedRect(
                    fillColor = palette.fn,
                    borderColor = 0,
                    borderWidthPx = 0,
                    radiusPx = dpf(99f),
                )
                optInFootNote.text = "当前关闭 · 仅本机离线打字，不记录也不上传输入内容"
            }
        }
    }

    private fun renderUnpaired() {
        statusBadge.text = "未连接"
        statusBadge.setTextColor(palette.hintInk)
        cardTitleText.text = "尚未连接到 Silan"
        transportBadge.visibility = View.GONE
        endpointText.visibility = View.GONE
        detailText.setTextColor(palette.ink2)
        detailText.text = "在电脑端 Silan「设置 → 访问与共享」生成输入法配对二维码，或直接粘贴配对链接。"
        lanHintText.visibility = View.GONE
        statusLineText.visibility = View.GONE

        configurePrimaryButton(text = "扫码配对", enabled = true, onClick = onScanClick)
        configureSecondaryButton(visible = true, text = "粘贴链接", onClick = onPasteClick)
        destructiveButton.visibility = View.GONE
    }

    private fun renderPairing() {
        statusBadge.text = "配对中…"
        statusBadge.setTextColor(palette.accent)
        cardTitleText.text = "正在与 Silan 建立连接…"
        transportBadge.visibility = View.GONE
        endpointText.visibility = View.GONE
        detailText.setTextColor(palette.ink2)
        detailText.text = "正在绑定本机硬件密钥并完成令牌换取，请稍候"
        lanHintText.visibility = View.GONE
        statusLineText.visibility = View.GONE

        configurePrimaryButton(text = "配对中…", enabled = false, onClick = {})
        configureSecondaryButton(visible = false, text = "", onClick = {})
        destructiveButton.visibility = View.GONE
    }

    private fun renderPaired(state: SilanPairingUiState) {
        statusBadge.text = "已连接"
        statusBadge.setTextColor(palette.accent)
        cardTitleText.text = state.environmentName.ifBlank { "我的 Silan" }
        renderTransportBadge(state.transportKind)

        if (state.serverBaseUrl.isNotBlank()) {
            endpointText.text = state.serverBaseUrl
            endpointText.visibility = View.VISIBLE
        } else {
            endpointText.visibility = View.GONE
        }

        detailText.setTextColor(palette.ink2)
        detailText.text = formatScopesSummary(state.grantedScopes)

        if (state.transportKind == SilanTransportKind.LAN) {
            lanHintText.text = "局域网连接 · 仅在当前 Wi-Fi 下可用"
            lanHintText.visibility = View.VISIBLE
        } else {
            lanHintText.visibility = View.GONE
        }

        val latencyLine = when {
            state.testingConnection -> "正在测试连接与往返延迟…"
            !state.statusMessage.isNullOrBlank() -> state.statusMessage
            state.latencyMs != null && state.latencyMs >= 0L -> "连接正常 · 延迟 ${state.latencyMs} ms"
            else -> "已绑定硬件密钥 · 自动 30 天续期"
        }
        statusLineText.text = latencyLine
        statusLineText.setTextColor(palette.accent)
        statusLineText.visibility = View.VISIBLE

        configurePrimaryButton(
            text = if (state.testingConnection) "测试中…" else "测试延迟",
            enabled = !state.testingConnection,
            onClick = onTestLatencyClick,
        )
        configureSecondaryButton(visible = true, text = "重新配对", onClick = onRepairClick)
        destructiveButton.text = "断开连接"
        destructiveButton.visibility = View.VISIBLE
        destructiveButton.setOnClickListener { onDisconnectClick() }
    }

    private fun renderError(state: SilanPairingUiState) {
        statusBadge.text = "连接异常"
        statusBadge.setTextColor(palette.errorInk)
        val hasEndpoint = state.serverBaseUrl.isNotBlank()
        cardTitleText.text = if (hasEndpoint) {
            state.environmentName.ifBlank { "我的 Silan" }
        } else {
            "配对失败"
        }
        renderTransportBadge(if (hasEndpoint) state.transportKind else null)
        if (hasEndpoint) {
            endpointText.text = state.serverBaseUrl
            endpointText.visibility = View.VISIBLE
        } else {
            endpointText.visibility = View.GONE
        }
        detailText.setTextColor(palette.errorInk)
        detailText.text = state.errorMessage?.takeIf { it.isNotBlank() }
            ?: "无法连接到你的 Silan，请检查网络或确认电脑端 Silan 在线"
        lanHintText.visibility = View.GONE
        statusLineText.visibility = View.GONE

        if (hasEndpoint) {
            configurePrimaryButton(
                text = if (state.testingConnection) "测试中…" else "重试连接",
                enabled = !state.testingConnection,
                onClick = onTestLatencyClick,
            )
            configureSecondaryButton(visible = true, text = "重新配对", onClick = onRepairClick)
            destructiveButton.text = "断开连接"
            destructiveButton.visibility = View.VISIBLE
            destructiveButton.setOnClickListener { onDisconnectClick() }
        } else {
            configurePrimaryButton(text = "重新扫码", enabled = true, onClick = onScanClick)
            configureSecondaryButton(visible = true, text = "粘贴链接", onClick = onPasteClick)
            destructiveButton.visibility = View.GONE
        }
    }

    private fun renderRevoked(state: SilanPairingUiState) {
        statusBadge.text = "已撤销"
        statusBadge.setTextColor(palette.errorInk)
        cardTitleText.text = "连接已被 Silan 撤销"
        transportBadge.visibility = View.GONE
        if (state.serverBaseUrl.isNotBlank()) {
            endpointText.text = state.serverBaseUrl
            endpointText.visibility = View.VISIBLE
        } else {
            endpointText.visibility = View.GONE
        }
        detailText.setTextColor(palette.errorInk)
        detailText.text = state.errorMessage?.takeIf { it.isNotBlank() }
            ?: "此设备连接已被 Silan 撤销或超过 30 天未续期，已自动清除本地令牌，请重新扫码配对。"
        lanHintText.visibility = View.GONE
        statusLineText.visibility = View.GONE

        configurePrimaryButton(text = "重新扫码配对", enabled = true, onClick = onRepairClick)
        configureSecondaryButton(visible = true, text = "粘贴链接", onClick = onPasteClick)
        if (state.serverBaseUrl.isNotBlank()) {
            destructiveButton.text = "清除记录"
            destructiveButton.visibility = View.VISIBLE
            destructiveButton.setOnClickListener { onDisconnectClick() }
        } else {
            destructiveButton.visibility = View.GONE
        }
    }

    private fun renderTransportBadge(kind: SilanTransportKind?) {
        if (kind == null) {
            transportBadge.visibility = View.GONE
            return
        }
        transportBadge.visibility = View.VISIBLE
        transportBadge.text = kind.displayName
        val isLan = kind == SilanTransportKind.LAN
        transportBadge.setTextColor(if (isLan) palette.warnInk else palette.accent)
        transportBadge.background = roundedRect(
            fillColor = if (isLan) palette.warnSoft else palette.accentSoft,
            borderColor = 0,
            borderWidthPx = 0,
            radiusPx = dpf(99f),
        )
    }

    private fun configurePrimaryButton(
        text: String,
        enabled: Boolean,
        onClick: () -> Unit,
    ) {
        primaryButton.visibility = View.VISIBLE
        primaryButton.text = text
        primaryButton.isEnabled = enabled
        primaryButton.alpha = if (enabled) 1f else 0.55f
        primaryButton.setOnClickListener { if (enabled) onClick() }
    }

    private fun configureSecondaryButton(
        visible: Boolean,
        text: String,
        onClick: () -> Unit,
    ) {
        secondaryButton.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        secondaryButton.text = text
        secondaryButton.setOnClickListener { onClick() }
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
        internal fun formatScopesSummary(scopes: Set<String>): String {
            if (scopes.isEmpty()) return "最小权限：输入法专用"
            val labels = ArrayList<String>(3)
            if (SilanAuthClient.SCOPE_IME_ASSIST in scopes) labels.add("AI 辅助")
            if (SilanAuthClient.SCOPE_IME_MEMORY_WRITE in scopes) labels.add("打字同步")
            if (SilanAuthClient.SCOPE_IME_VOICE_TRANSCRIBE in scopes) labels.add("远端语音")
            return if (labels.isNotEmpty()) {
                "最小权限：${labels.joinToString(" · ")}"
            } else {
                "已授权 ${scopes.size} 项权限"
            }
        }
    }
}
