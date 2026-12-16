package io.silan.ime

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import io.silan.ime.pairing.SilanAuthClient
import io.silan.ime.pairing.SilanPairingSectionView
import io.silan.ime.pairing.SilanPairingUiState
import io.silan.ime.pairing.SilanPairingUiStatus
import io.silan.ime.pairing.SilanTransportKind
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

enum class SilanPairingSnapshotCase(val id: String) {
    UNPAIRED("unpaired"),
    PAIRED("paired"),
    ERROR("error"),
    OPT_IN("opt_in"),
    ;

    override fun toString(): String = id
}

@RunWith(Parameterized::class)
class SilanPairingSettingsScreenshotTest(
    private val formFactor: BoardFormFactor,
    private val theme: BoardTheme,
    private val snapshotCase: SilanPairingSnapshotCase,
) {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = formFactor.deviceConfig(theme),
        theme = theme.themeRes,
        renderingMode = SessionParams.RenderingMode.SHRINK,
        showSystemUi = false,
    )

    @Test
    fun render() {
        val root = buildPairingSettingsRig(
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
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, SilanPairingSnapshotCase.UNPAIRED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, SilanPairingSnapshotCase.UNPAIRED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, SilanPairingSnapshotCase.PAIRED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, SilanPairingSnapshotCase.PAIRED),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, SilanPairingSnapshotCase.ERROR),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, SilanPairingSnapshotCase.ERROR),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.LIGHT, SilanPairingSnapshotCase.OPT_IN),
            arrayOf(BoardFormFactor.PHONE_PORTRAIT, BoardTheme.DARK, SilanPairingSnapshotCase.OPT_IN),
            arrayOf(BoardFormFactor.TABLET_PORTRAIT, BoardTheme.LIGHT, SilanPairingSnapshotCase.OPT_IN),
        )
    }
}

private fun buildPairingSettingsRig(
    context: Context,
    formFactor: BoardFormFactor,
    isDark: Boolean,
    snapshotCase: SilanPairingSnapshotCase,
): FrameLayout {
    val palette = Palette.of(context)
    val density = context.resources.displayMetrics.density
    val dp = { v: Float -> (v * density).toInt() }
    val screenWidthPx = (formFactor.widthDp * density).toInt()

    val section = SilanPairingSectionView(
        context = context,
        palette = palette,
        isDark = isDark,
    ).apply {
        setPadding(dp(20f), dp(20f), dp(20f), dp(24f))
    }

    val state = when (snapshotCase) {
        SilanPairingSnapshotCase.UNPAIRED -> SilanPairingUiState(
            status = SilanPairingUiStatus.UNPAIRED,
        )
        SilanPairingSnapshotCase.PAIRED -> SilanPairingUiState(
            status = SilanPairingUiStatus.PAIRED,
            environmentName = "MacBook Pro",
            serverBaseUrl = "https://macbook.tail1234.ts.net",
            transportKind = SilanTransportKind.TAILSCALE,
            grantedScopes = setOf(
                SilanAuthClient.SCOPE_IME_ASSIST,
                SilanAuthClient.SCOPE_IME_MEMORY_WRITE,
            ),
            latencyMs = 34L,
            showDataSyncOptInCard = false,
        )
        SilanPairingSnapshotCase.ERROR -> SilanPairingUiState(
            status = SilanPairingUiStatus.ERROR,
            environmentName = "MacBook Pro",
            serverBaseUrl = "https://env-a1b2.connect.silan.sh",
            transportKind = SilanTransportKind.SILAN_CONNECT,
            errorMessage = "无法连接到你的 Silan：网络不可达或服务端离线",
            showDataSyncOptInCard = false,
        )
        SilanPairingSnapshotCase.OPT_IN -> SilanPairingUiState(
            status = SilanPairingUiStatus.PAIRED,
            environmentName = "MacBook Pro",
            serverBaseUrl = "https://macbook.tail1234.ts.net",
            transportKind = SilanTransportKind.TAILSCALE,
            grantedScopes = setOf(
                SilanAuthClient.SCOPE_IME_ASSIST,
                SilanAuthClient.SCOPE_IME_MEMORY_WRITE,
            ),
            latencyMs = 28L,
            statusMessage = "配对成功 · 延迟 28 ms",
            showDataSyncOptInCard = true,
            typingDataSyncEnabled = false,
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
