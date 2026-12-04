package tv.streamhub.core.player

import android.os.Build
import android.view.Display
import android.view.Window
import kotlin.math.abs

data class DisplayModeInfo(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshRateHz: Float,
)

object DisplayRefreshMatcher {
    private const val MIN_VALID_FPS = 1f
    private const val EXACT_TOLERANCE_HZ = 0.15f
    private const val DOUBLE_PULLDOWN_TOLERANCE_HZ = 0.25f
    private const val HIGHER_MULTIPLE_BASE_TOLERANCE_HZ = 0.15f
    private const val MIN_HIGHER_MULTIPLIER = 3
    private const val MAX_HIGHER_MULTIPLIER = 5

    private data class ScoredMode(
        val mode: DisplayModeInfo,
        val tier: Int,
        val normalizedDelta: Float,
        val multiplier: Int,
        val isCurrentMode: Boolean,
    )

    fun selectBestModeId(
        videoFps: Float,
        currentMode: DisplayModeInfo,
        availableModes: List<DisplayModeInfo>,
    ): Int? {
        if (!videoFps.isFinite() || videoFps <= MIN_VALID_FPS || availableModes.isEmpty()) {
            return null
        }

        val sameResolutionModes = availableModes.filter { candidate ->
            candidate.width > 0 &&
                candidate.height > 0 &&
                candidate.refreshRateHz > 0f &&
                candidate.width == currentMode.width &&
                candidate.height == currentMode.height
        }

        val best = sameResolutionModes
            .mapNotNull { candidate -> scoreCandidate(videoFps, candidate, currentMode.modeId) }
            .minWithOrNull(
                compareBy<ScoredMode> { it.tier }
                    .thenBy { it.normalizedDelta }
                    .thenBy { it.multiplier }
                    .thenBy { if (it.isCurrentMode) 0 else 1 },
            )

        return if (best == null || best.mode.modeId == currentMode.modeId) {
            null
        } else {
            best.mode.modeId
        }
    }

    private fun scoreCandidate(
        videoFps: Float,
        candidate: DisplayModeInfo,
        currentModeId: Int,
    ): ScoredMode? {
        val hz = candidate.refreshRateHz
        val isCurrent = candidate.modeId == currentModeId
        val exactDelta = abs(hz - videoFps)
        val doubleDelta = abs(hz - videoFps * 2f)

        return when {
            exactDelta <= EXACT_TOLERANCE_HZ -> ScoredMode(
                mode = candidate,
                tier = 1,
                normalizedDelta = exactDelta,
                multiplier = 1,
                isCurrentMode = isCurrent,
            )

            doubleDelta <= DOUBLE_PULLDOWN_TOLERANCE_HZ -> ScoredMode(
                mode = candidate,
                tier = 2,
                normalizedDelta = doubleDelta / 2f,
                multiplier = 2,
                isCurrentMode = isCurrent,
            )

            else -> matchHigherMultiple(videoFps, candidate, isCurrent)
        }
    }

    private fun matchHigherMultiple(
        videoFps: Float,
        candidate: DisplayModeInfo,
        isCurrent: Boolean,
    ): ScoredMode? {
        val hz = candidate.refreshRateHz
        var matched: ScoredMode? = null
        for (mult in MIN_HIGHER_MULTIPLIER..MAX_HIGHER_MULTIPLIER) {
            val delta = abs(hz - videoFps * mult)
            val tolerance = HIGHER_MULTIPLE_BASE_TOLERANCE_HZ * mult
            if (delta <= tolerance) {
                val normalized = delta / mult
                val existing = matched
                if (existing == null || normalized < existing.normalizedDelta) {
                    matched = ScoredMode(
                        mode = candidate,
                        tier = 3,
                        normalizedDelta = normalized,
                        multiplier = mult,
                        isCurrentMode = isCurrent,
                    )
                }
            }
        }
        return matched
    }
}

/**
 * SmartTube-style Auto Frame Rate applier using standard Android Window APIs (API 23+, zero GMS).
 */
class AutoFrameRateApplier(
    private val window: Window,
) {
    private val originalPreferredModeId: Int = window.attributes.preferredDisplayModeId
    private var hasAppliedOverride: Boolean = false
    private var switchedModeId: Int? = null
    private var switchedRefreshRateHz: Float? = null

    fun applyForVideoFps(videoFps: Float): Float? {
        val display = if (videoFps.isFinite() && videoFps > 1f) resolveDisplay() else null
        val currentMode = display?.mode?.toDisplayModeInfo()
        val supportedModes = display?.supportedModes?.map { it.toDisplayModeInfo() }.orEmpty()
        if (currentMode == null || supportedModes.isEmpty()) {
            return null
        }

        val targetModeId = DisplayRefreshMatcher.selectBestModeId(
            videoFps = videoFps,
            currentMode = currentMode,
            availableModes = supportedModes,
        )

        return if (targetModeId != null) {
            val targetMode = supportedModes.firstOrNull { it.modeId == targetModeId }
            applyWindowDisplayMode(targetModeId)
            hasAppliedOverride = true
            switchedModeId = targetModeId
            switchedRefreshRateHz = targetMode?.refreshRateHz
            switchedRefreshRateHz
        } else if (switchedModeId != null && currentMode.modeId == switchedModeId) {
            switchedRefreshRateHz
        } else {
            null
        }
    }

    fun restore() {
        if (hasAppliedOverride) {
            applyWindowDisplayMode(originalPreferredModeId)
            hasAppliedOverride = false
        }
        switchedModeId = null
        switchedRefreshRateHz = null
    }

    private fun applyWindowDisplayMode(modeId: Int) {
        val currentAttrs = window.attributes
        if (currentAttrs.preferredDisplayModeId != modeId) {
            currentAttrs.preferredDisplayModeId = modeId
            window.attributes = currentAttrs
        }
    }

    private fun resolveDisplay(): Display? {
        val api30Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { window.context.display }.getOrNull()
        } else {
            null
        }
        @Suppress("DEPRECATION")
        return api30Display ?: runCatching { window.windowManager.defaultDisplay }.getOrNull()
    }

    private fun Display.Mode.toDisplayModeInfo(): DisplayModeInfo = DisplayModeInfo(
        modeId = modeId,
        width = physicalWidth,
        height = physicalHeight,
        refreshRateHz = refreshRate,
    )
}
