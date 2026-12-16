package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.data.TypingDataSettingsSectionView
import io.silan.ime.data.TypingDataSettingsUiState
import io.silan.ime.data.TypingSyncTier
import io.silan.ime.pairing.SilanPairingStatus
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class TypingDataSnapshotCase(val id: String) {
    UNPAIRED("unpaired"),
    ACTIVE_STANDARD("active_standard"),
    PAUSED_CACHE("paused_cache"),
    REVOKED_CACHE("revoked_cache"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class TypingDataSettingsScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: TypingDataSnapshotCase,
) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = formFactor.deviceConfig(theme).let {
            it.copy(screenHeight = maxOf(it.screenHeight, 2800))
        },
        theme = theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        val root = buildTypingDataSettingsRig(
            context = paparazzi.context,
            formFactor = formFactor,
            isDark = theme == BoardTheme.DARK,
            snapshotCase = snapshotCase,
        )
        paparazzi.snapshot(root)
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}_{2}")
        fun params(): List<Array<Any>> = listOf(
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, TypingDataSnapshotCase.UNPAIRED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, TypingDataSnapshotCase.UNPAIRED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, TypingDataSnapshotCase.ACTIVE_STANDARD),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, TypingDataSnapshotCase.ACTIVE_STANDARD),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, TypingDataSnapshotCase.PAUSED_CACHE),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, TypingDataSnapshotCase.PAUSED_CACHE),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, TypingDataSnapshotCase.REVOKED_CACHE),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, TypingDataSnapshotCase.REVOKED_CACHE),
            arrayOf(BoardFormFactor.TABLET_PORTRAIT, BoardTheme.LIGHT, TypingDataSnapshotCase.ACTIVE_STANDARD),
        )
    }
}

private fun buildTypingDataSettingsRig(
    context: Context,
    formFactor: BoardFormFactor,
    isDark: Boolean,
    snapshotCase: TypingDataSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val dp = { v: Float -> (v * density).toInt() }
    val screenWidthPx = (formFactor.widthDp * density).toInt()

    val section = TypingDataSettingsSectionView(
        context = context,
        palette = palette,
        isDark = isDark,
    ).apply {
        setPadding(dp(20f), dp(20f), dp(20f), dp(24f))
    }

    val state = when (snapshotCase) {
        TypingDataSnapshotCase.UNPAIRED -> TypingDataSettingsUiState(
            pairingStatus = SilanPairingStatus.UNPAIRED,
            tier = TypingSyncTier.OFF,
            includeAppName = true,
            wifiOnly = false,
            excludedAppCount = 0,
            bufferCount = 0,
            bufferBytes = 0L,
        )
        TypingDataSnapshotCase.ACTIVE_STANDARD -> TypingDataSettingsUiState(
            pairingStatus = SilanPairingStatus.PAIRED,
            hasMemoryWriteScope = true,
            tier = TypingSyncTier.STANDARD,
            includeAppName = true,
            wifiOnly = false,
            excludedAppCount = 2,
            bufferCount = 14,
            bufferBytes = 6_554L,
            lastSyncedLabel = "上次同步：3 分钟前",
        )
        TypingDataSnapshotCase.PAUSED_CACHE -> TypingDataSettingsUiState(
            pairingStatus = SilanPairingStatus.PAIRED,
            hasMemoryWriteScope = true,
            tier = TypingSyncTier.STANDARD,
            pauseRemainingLabel = "已暂停 · 约 52 分钟后自动恢复",
            includeAppName = true,
            wifiOnly = true,
            excludedAppCount = 1,
            bufferCount = 7,
            bufferBytes = 3_180L,
            lastSyncedLabel = "上次同步：18 分钟前",
            feedbackMessage = "已暂停同步 1 小时，可随时恢复",
            feedbackIsError = false,
        )
        TypingDataSnapshotCase.REVOKED_CACHE -> TypingDataSettingsUiState(
            pairingStatus = SilanPairingStatus.REVOKED,
            hasMemoryWriteScope = true,
            tier = TypingSyncTier.OFF,
            includeAppName = true,
            wifiOnly = false,
            excludedAppCount = 1,
            bufferCount = 5,
            bufferBytes = 2_420L,
            feedbackMessage = "连接已被 Silan 撤销，本机缓存已保留",
            feedbackIsError = true,
        )
    }
    section.render(state)

    val maxContentWidthPx = dp(520f).coerceAtMost(screenWidthPx)
    return FrameLayout(context).apply {
        setBackgroundColor(palette.kb)
        layoutParams = FrameLayout.LayoutParams(screenWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
        minimumWidth = screenWidthPx
        addView(
            section,
            FrameLayout.LayoutParams(
                maxContentWidthPx,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL,
            ),
        )
    }
}
