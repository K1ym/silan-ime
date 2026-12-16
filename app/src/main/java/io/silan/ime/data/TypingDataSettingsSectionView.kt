package io.silan.ime.data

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
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import io.silan.ime.FeelDimens
import io.silan.ime.ImeTypefaces
import io.silan.ime.Palette
import io.silan.ime.pairing.SilanPairingStatus
import java.util.Locale

data class TypingDataSettingsUiState(
    val pairingStatus: SilanPairingStatus = SilanPairingStatus.UNPAIRED,
    val hasMemoryWriteScope: Boolean = true,
    val tier: TypingSyncTier = TypingSyncTier.OFF,
    val pauseRemainingLabel: String? = null,
    val includeAppName: Boolean = true,
    val wifiOnly: Boolean = false,
    val excludedAppCount: Int = 0,
    val bufferCount: Int = 0,
    val bufferBytes: Long = 0L,
    val lastSyncedLabel: String? = null,
    val syncingNow: Boolean = false,
    val deletingRemote: Boolean = false,
    val feedbackMessage: String? = null,
    val feedbackIsError: Boolean = false,
) {
    val isPaired: Boolean
        get() = pairingStatus == SilanPairingStatus.PAIRED

    val isPaused: Boolean
        get() = !pauseRemainingLabel.isNullOrBlank()
}

/**
 * Self-contained "打字数据与隐私" settings section embedded in [io.silan.ime.SetupActivity]
 * and directly renderable in Paparazzi screenshot tests.
 */
class TypingDataSettingsSectionView(
    context: Context,
    private val palette: Palette,
    private val isDark: Boolean,
    private val onTierSelected: (TypingSyncTier) -> Unit = {},
    private val onPauseClick: () -> Unit = {},
    private val onResumeClick: () -> Unit = {},
    private val onIncludeAppNameChanged: (Boolean) -> Unit = {},
    private val onWifiOnlyChanged: (Boolean) -> Unit = {},
    private val onManageExcludedAppsClick: () -> Unit = {},
    private val onSyncNowClick: () -> Unit = {},
    private val onViewCacheClick: () -> Unit = {},
    private val onExportCacheClick: () -> Unit = {},
    private val onClearCacheClick: () -> Unit = {},
    private val onDeleteRemote24hClick: () -> Unit = {},
    private val onDeleteRemoteAllClick: () -> Unit = {},
) : LinearLayout(context) {

    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val statusBadge: TextView
    private val noticeBanner: TextView

    private val tierButtons = ArrayList<Pair<TypingSyncTier, TextView>>(TypingSyncTier.entries.size)
    private val tierTrack: LinearLayout
    private val tierDescText: TextView

    private val pauseActionRow: LinearLayout
    private val pauseButton: Button
    private val pausedBannerRow: LinearLayout
    private val pausedBannerText: TextView
    private val resumeButton: Button

    private val appNameRow: LinearLayout
    private val appNameSwitch: Switch
    private val wifiOnlyRow: LinearLayout
    private val wifiOnlySwitch: Switch
    private val excludedAppsRow: LinearLayout
    private val excludedAppsSubtitle: TextView

    private val cacheBadge: TextView
    private val cacheDetailText: TextView
    private val feedbackText: TextView
    private val syncNowButton: Button
    private val viewCacheButton: Button
    private val exportCacheButton: Button
    private val clearCacheButton: Button

    private val remoteDeleteCard: LinearLayout
    private val delete24hButton: Button
    private val deleteAllButton: Button

    private var updatingSwitches = false
    private var currentTier: TypingSyncTier = TypingSyncTier.OFF
    private var tierInteractive: Boolean = false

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
                    text = "打字数据与隐私"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
            )
            addView(statusBadge)
        }

        val sectionDesc = TextView(context).apply {
            text = "仅同步到你自己的 Silan；密码框、无痕模式与金融支付应用永不记录，未配对或关闭时零落盘"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(3f), 0, dp(14f))
        }

        noticeBanner = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
            visibility = View.GONE
        }

        val tierTitle = TextView(context).apply {
            text = "收集档位"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink)
        }

        tierTrack = LinearLayout(context).apply {
            orientation = HORIZONTAL
            val pad = dp(3f)
            setPadding(pad, pad, pad, pad)
            background = roundedRect(
                fillColor = palette.fn,
                borderColor = palette.fnBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            for (tier in TypingSyncTier.entries) {
                val seg = TextView(context).apply {
                    text = tier.label
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
                    setOnClickListener {
                        if (!tierInteractive || currentTier == tier) return@setOnClickListener
                        onTierSelected(tier)
                    }
                }
                tierButtons.add(tier to seg)
                addView(seg, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
        }

        tierDescText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setPadding(0, dp(7f), 0, 0)
        }

        pauseButton = Button(context).apply {
            text = "暂停…"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.ink2)
            minHeight = dp(36f)
            minimumHeight = dp(36f)
            stateListAnimator = null
            setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
            background = pressableRoundedRect(
                normalColor = palette.fn,
                pressedColor = palette.fnPressed,
                borderColor = palette.fnBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { onPauseClick() }
        }

        pauseActionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12f), 0, dp(2f))
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    TextView(context).apply {
                        text = "临时暂停同步"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = "暂停期间停止采集与上传，可随时恢复"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.hintInk)
                        setPadding(0, dp(2f), 0, 0)
                    },
                )
            }
            addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10f) })
            addView(pauseButton)
            visibility = View.GONE
        }

        pausedBannerText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.warnInk)
        }

        resumeButton = Button(context).apply {
            text = "立即恢复"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = ImeTypefaces.medium
            setTextColor(palette.btnInk)
            minHeight = dp(36f)
            minimumHeight = dp(36f)
            stateListAnimator = null
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = pressableRoundedRect(
                normalColor = palette.btn,
                pressedColor = blendAlpha(palette.btn, if (isDark) 0.85f else 0.88f),
                borderColor = palette.btn,
                borderWidthPx = dp(1f),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            setOnClickListener { onResumeClick() }
        }

        pausedBannerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(11f), dp(9f), dp(10f), dp(9f))
            background = roundedRect(
                fillColor = palette.warnSoft,
                borderColor = blendAlpha(palette.warnInk, 0.25f),
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(pausedBannerText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10f) })
            addView(resumeButton)
            visibility = View.GONE
        }

        appNameSwitch = styledSwitch { checked -> onIncludeAppNameChanged(checked) }
        appNameRow = toggleRow(
            title = "附带应用名",
            subtitle = "上报给自己的 Silan 时附带应用名（如微信）；回退第三方接口时一律剥离",
            toggle = appNameSwitch,
        )

        wifiOnlySwitch = styledSwitch { checked -> onWifiOnlyChanged(checked) }
        wifiOnlyRow = toggleRow(
            title = "仅在 Wi-Fi 下上传",
            subtitle = "蜂窝网络下仅加密暂存本机，连上 Wi-Fi 后再批量同步",
            toggle = wifiOnlySwitch,
        )

        excludedAppsSubtitle = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.hintInk)
            setPadding(0, dp(2f), 0, 0)
        }

        excludedAppsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48f)
            setPadding(0, dp(12f), 0, dp(4f))
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    TextView(context).apply {
                        text = "不记录的 App"
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(excludedAppsSubtitle)
            }
            addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10f) })
            addView(
                TextView(context).apply {
                    text = "管理 ›"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.accent)
                },
            )
            setOnClickListener { onManageExcludedAppsClick() }
        }

        val controlCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(
                noticeBanner,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10f)
                },
            )
            addView(tierTitle)
            addView(
                tierTrack,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                },
            )
            addView(tierDescText)
            addView(pauseActionRow)
            addView(
                pausedBannerRow,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(10f)
                },
            )
            addView(hairline(topMarginDp = 12f))
            addView(appNameRow)
            addView(hairline(topMarginDp = 10f))
            addView(wifiOnlyRow)
            addView(hairline(topMarginDp = 10f))
            addView(excludedAppsRow)
        }

        // Local encrypted cache card
        cacheBadge = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = ImeTypefaces.medium
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        }

        val cacheHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(context).apply {
                    text = "本机加密缓存"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8f) },
            )
            addView(cacheBadge)
        }

        cacheDetailText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.regular
            setTextColor(palette.ink2)
            setPadding(0, dp(5f), 0, 0)
        }

        feedbackText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ImeTypefaces.medium
            setPadding(0, dp(6f), 0, 0)
            visibility = View.GONE
        }

        syncNowButton = primaryButton("立即同步") { onSyncNowClick() }
        viewCacheButton = secondaryButton("查看缓存") { onViewCacheClick() }
        exportCacheButton = secondaryButton("导出 JSON") { onExportCacheClick() }
        clearCacheButton = destructiveButton("清空缓存") { onClearCacheClick() }

        val cacheRow1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(syncNowButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(
                viewCacheButton,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) },
            )
        }

        val cacheRow2 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(exportCacheButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(
                clearCacheButton,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) },
            )
        }

        val cacheCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(14f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(cacheHeader)
            addView(cacheDetailText)
            addView(feedbackText)
            addView(
                cacheRow1,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(11f)
                },
            )
            addView(
                cacheRow2,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                },
            )
        }

        // Remote device records deletion card
        delete24hButton = secondaryButton("删除近 24 小时") { onDeleteRemote24hClick() }
        deleteAllButton = destructiveButton("删除本设备全部") { onDeleteRemoteAllClick() }

        val remoteActions = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(delete24hButton, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(
                deleteAllButton,
                LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) },
            )
        }

        remoteDeleteCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(14f), dp(13f), dp(14f), dp(14f))
            background = roundedRect(
                fillColor = palette.key,
                borderColor = palette.keyBorder,
                borderWidthPx = dp(1f).coerceAtLeast(1),
                radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
            )
            addView(
                TextView(context).apply {
                    text = "删除本设备远端记录"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = ImeTypefaces.medium
                    setTextColor(palette.ink)
                },
            )
            addView(
                TextView(context).apply {
                    text = "仅删除此设备上传到你 Silan 的原始打字记录，不影响其他设备或已确认的长期记忆"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    typeface = ImeTypefaces.regular
                    setTextColor(palette.ink2)
                    setPadding(0, dp(4f), 0, 0)
                },
            )
            addView(
                remoteActions,
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(11f)
                },
            )
        }

        addView(headerRow)
        addView(sectionDesc)
        addView(controlCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(
            cacheCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
        addView(
            remoteDeleteCard,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
    }

    fun render(state: TypingDataSettingsUiState) {
        currentTier = if (state.isPaired && state.hasMemoryWriteScope) state.tier else TypingSyncTier.OFF
        tierInteractive = state.isPaired && state.hasMemoryWriteScope

        // Header status badge
        when {
            state.pairingStatus == SilanPairingStatus.UNPAIRED -> {
                statusBadge.text = "未连接"
                statusBadge.setTextColor(palette.hintInk)
            }
            state.pairingStatus == SilanPairingStatus.REVOKED -> {
                statusBadge.text = "连接已撤销"
                statusBadge.setTextColor(palette.errorInk)
            }
            !state.hasMemoryWriteScope -> {
                statusBadge.text = "未授权同步"
                statusBadge.setTextColor(palette.warnInk)
            }
            currentTier == TypingSyncTier.OFF -> {
                statusBadge.text = "已关闭"
                statusBadge.setTextColor(palette.hintInk)
            }
            state.isPaused -> {
                statusBadge.text = "已暂停"
                statusBadge.setTextColor(palette.warnInk)
            }
            currentTier == TypingSyncTier.AI_ONLY -> {
                statusBadge.text = "仅 AI 交互"
                statusBadge.setTextColor(palette.accent)
            }
            else -> {
                statusBadge.text = "常规与 AI"
                statusBadge.setTextColor(palette.accent)
            }
        }

        // Contextual notice banner
        when {
            state.pairingStatus == SilanPairingStatus.UNPAIRED -> {
                noticeBanner.visibility = View.VISIBLE
                noticeBanner.text = "请先连接到你的 Silan 后再开启同步；未连接时零采集、零写盘。"
                noticeBanner.setTextColor(palette.ink2)
                noticeBanner.background = roundedRect(
                    fillColor = palette.fn,
                    borderColor = palette.fnBorder,
                    borderWidthPx = dp(1f).coerceAtLeast(1),
                    radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
                )
            }
            state.pairingStatus == SilanPairingStatus.REVOKED -> {
                noticeBanner.visibility = View.VISIBLE
                noticeBanner.text = "Silan 连接已被撤销，已停止采集；重新配对后可继续上传，或直接清空下方本机缓存。"
                noticeBanner.setTextColor(palette.errorInk)
                noticeBanner.background = roundedRect(
                    fillColor = palette.errorSoft,
                    borderColor = palette.errorBorder,
                    borderWidthPx = dp(1f).coerceAtLeast(1),
                    radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
                )
            }
            !state.hasMemoryWriteScope -> {
                noticeBanner.visibility = View.VISIBLE
                noticeBanner.text = "当前配对链接未授予「打字同步」权限（ime:memory:write），请重新扫码配对。"
                noticeBanner.setTextColor(palette.warnInk)
                noticeBanner.background = roundedRect(
                    fillColor = palette.warnSoft,
                    borderColor = blendAlpha(palette.warnInk, 0.25f),
                    borderWidthPx = dp(1f).coerceAtLeast(1),
                    radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
                )
            }
            else -> {
                noticeBanner.visibility = View.GONE
            }
        }

        // Tier segments
        tierTrack.alpha = if (tierInteractive) 1f else 0.5f
        for ((tier, seg) in tierButtons) {
            val selected = tier == currentTier
            seg.typeface = if (selected) ImeTypefaces.medium else ImeTypefaces.regular
            seg.setTextColor(if (selected) palette.ink else palette.ink2)
            seg.background = if (selected) {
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
        tierDescText.text = when (currentTier) {
            TypingSyncTier.OFF -> "关闭 · 本机零采集、零写盘，不上传任何输入内容"
            TypingSyncTier.AI_ONLY -> "档位 A · 仅记录改写、补全、叫 Silan 与语音润色采纳结果"
            TypingSyncTier.STANDARD -> "档位 B · AI 交互 + 非敏感应用最终上屏成句（不录击键流与删除草稿）"
        }

        // Pause / resume controls
        val showPauseArea = tierInteractive && currentTier != TypingSyncTier.OFF
        if (!showPauseArea) {
            pauseActionRow.visibility = View.GONE
            pausedBannerRow.visibility = View.GONE
        } else if (state.isPaused) {
            pauseActionRow.visibility = View.GONE
            pausedBannerRow.visibility = View.VISIBLE
            pausedBannerText.text = state.pauseRemainingLabel
        } else {
            pauseActionRow.visibility = View.VISIBLE
            pausedBannerRow.visibility = View.GONE
        }

        // Switches
        updatingSwitches = true
        appNameSwitch.isChecked = state.includeAppName
        appNameSwitch.isEnabled = state.isPaired
        appNameRow.alpha = if (state.isPaired) 1f else 0.55f

        wifiOnlySwitch.isChecked = state.wifiOnly
        wifiOnlySwitch.isEnabled = state.isPaired
        wifiOnlyRow.alpha = if (state.isPaired) 1f else 0.55f
        updatingSwitches = false

        // Excluded apps
        excludedAppsSubtitle.text = if (state.excludedAppCount > 0) {
            "已自定义排除 ${state.excludedAppCount} 个应用 · 密码管理器与金融支付应用始终强制排除"
        } else {
            "密码管理器、无痕模式与金融支付应用始终强制排除；可添加其他应用"
        }

        // Local buffer card
        val hasBuffered = state.bufferCount > 0
        if (hasBuffered) {
            cacheBadge.text = "${state.bufferCount} 条 · ${formatBytes(state.bufferBytes)}"
            cacheBadge.setTextColor(palette.accent)
            cacheBadge.background = roundedRect(
                fillColor = palette.accentSoft,
                borderColor = 0,
                borderWidthPx = 0,
                radiusPx = dpf(99f),
            )
        } else {
            cacheBadge.text = "空"
            cacheBadge.setTextColor(palette.ink2)
            cacheBadge.background = roundedRect(
                fillColor = palette.fn,
                borderColor = 0,
                borderWidthPx = 0,
                radiusPx = dpf(99f),
            )
        }

        val syncLine = state.lastSyncedLabel?.takeIf { it.isNotBlank() }
        cacheDetailText.text = buildString {
            append("AES-256-GCM 加密存放在本机无备份目录（上限 500 条 / 2 MB / 7 天）")
            if (syncLine != null) {
                append('\n')
                append(syncLine)
            }
        }

        if (!state.feedbackMessage.isNullOrBlank()) {
            feedbackText.visibility = View.VISIBLE
            feedbackText.text = state.feedbackMessage
            feedbackText.setTextColor(if (state.feedbackIsError) palette.errorInk else palette.accent)
        } else {
            feedbackText.visibility = View.GONE
        }

        val canSyncNow = state.isPaired && state.hasMemoryWriteScope && hasBuffered && !state.syncingNow
        setButtonEnabled(
            button = syncNowButton,
            enabled = canSyncNow,
            label = if (state.syncingNow) "同步中…" else "立即同步",
        )
        setButtonEnabled(viewCacheButton, enabled = hasBuffered, label = "查看缓存")
        setButtonEnabled(exportCacheButton, enabled = hasBuffered, label = "导出 JSON")
        setButtonEnabled(clearCacheButton, enabled = hasBuffered, label = "清空缓存")

        // Remote deletion card
        val showRemoteCard = state.isPaired && state.hasMemoryWriteScope
        remoteDeleteCard.visibility = if (showRemoteCard) View.VISIBLE else View.GONE
        if (showRemoteCard) {
            setButtonEnabled(
                delete24hButton,
                enabled = !state.deletingRemote,
                label = if (state.deletingRemote) "删除中…" else "删除近 24 小时",
            )
            setButtonEnabled(
                deleteAllButton,
                enabled = !state.deletingRemote,
                label = if (state.deletingRemote) "删除中…" else "删除本设备全部",
            )
        }
    }

    private fun styledSwitch(onChanged: (Boolean) -> Unit): Switch = Switch(context).apply {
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
            if (updatingSwitches) return@setOnCheckedChangeListener
            onChanged(isChecked)
        }
    }

    private fun toggleRow(title: String, subtitle: String, toggle: Switch): LinearLayout =
        LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10f), 0, dp(2f))
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(
                    TextView(context).apply {
                        text = title
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.ink)
                    },
                )
                addView(
                    TextView(context).apply {
                        text = subtitle
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        typeface = ImeTypefaces.regular
                        setTextColor(palette.hintInk)
                        setPadding(0, dp(2f), 0, 0)
                    },
                )
            }
            addView(labels, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10f) })
            addView(toggle)
        }

    private fun hairline(topMarginDp: Float): View = View(context).apply {
        setBackgroundColor(palette.candDivider)
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(1f).coerceAtLeast(1)).apply {
            topMargin = dp(topMarginDp)
        }
    }

    private fun primaryButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.btnInk)
        minHeight = dp(40f)
        minimumHeight = dp(40f)
        stateListAnimator = null
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        background = pressableRoundedRect(
            normalColor = palette.btn,
            pressedColor = blendAlpha(palette.btn, if (isDark) 0.85f else 0.88f),
            borderColor = palette.btn,
            borderWidthPx = dp(1f),
            radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
        )
        setOnClickListener { if (isEnabled) onClick() }
    }

    private fun secondaryButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = ImeTypefaces.regular
        setTextColor(palette.ink2)
        minHeight = dp(40f)
        minimumHeight = dp(40f)
        stateListAnimator = null
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        background = pressableRoundedRect(
            normalColor = palette.fn,
            pressedColor = palette.fnPressed,
            borderColor = palette.fnBorder,
            borderWidthPx = dp(1f).coerceAtLeast(1),
            radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
        )
        setOnClickListener { if (isEnabled) onClick() }
    }

    private fun destructiveButton(label: String, onClick: () -> Unit): Button = Button(context).apply {
        text = label
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        typeface = ImeTypefaces.medium
        setTextColor(palette.errorInk)
        minHeight = dp(40f)
        minimumHeight = dp(40f)
        stateListAnimator = null
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        background = pressableRoundedRect(
            normalColor = palette.errorSoft,
            pressedColor = blendAlpha(palette.errorSoft, 1.35f),
            borderColor = palette.errorBorder,
            borderWidthPx = dp(1f).coerceAtLeast(1),
            radiusPx = dpf(FeelDimens.KEY_CORNER_RADIUS_DP),
        )
        setOnClickListener { if (isEnabled) onClick() }
    }

    private fun setButtonEnabled(button: Button, enabled: Boolean, label: String) {
        button.text = label
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.45f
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
        internal fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "${bytes.coerceAtLeast(0L)} B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
            return String.format(Locale.US, "%.2f MB", kb / 1024.0)
        }

        internal fun formatLastSynced(lastSyncedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String? {
            if (lastSyncedAtMs <= 0L) return null
            val diffSec = ((nowMs - lastSyncedAtMs) / 1_000L).coerceAtLeast(0L)
            return when {
                diffSec < 60L -> "上次同步：刚刚"
                diffSec < 3600L -> "上次同步：${diffSec / 60L} 分钟前"
                diffSec < 86_400L -> "上次同步：${diffSec / 3600L} 小时前"
                else -> "上次同步：${diffSec / 86_400L} 天前"
            }
        }
    }
}
