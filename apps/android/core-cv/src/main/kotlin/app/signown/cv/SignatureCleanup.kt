package app.signown.cv

import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight on-device signature background removal specification.
 * Normalizes uneven phone lighting against local background luminance and applies
 * a soft alpha ramp so pen ink stays anti-aliased on transparent PNG output.
 */
object SignatureCleanup {
    data class CleanupConfig(
        /** Luminance ratio below which pixels are fully opaque ink (0f..1f). */
        val inkFloor: Float = 0.62f,
        /** Luminance ratio above which pixels are fully transparent paper (0f..1f). */
        val paperCeiling: Float = 0.88f,
        /** Optional ARGB ink tint (e.g. 0xFF0A2E5C fountain blue or 0xFF111827 ink black). */
        val inkTintRgb: Int? = null,
    )

    const val DEFAULT_STRENGTH = 0.5f

    /**
     * [strength] 0..1: higher keeps fainter ink but also more paper texture. The default matches
     * [CleanupConfig]'s own thresholds.
     */
    fun configFor(strength: Float, inkTintRgb: Int?): CleanupConfig {
        val shift = (strength.coerceIn(0f, 1f) - DEFAULT_STRENGTH) * 0.2f
        return CleanupConfig(
            inkFloor = 0.62f + shift,
            paperCeiling = 0.88f + shift,
            inkTintRgb = inkTintRgb,
        )
    }

    /**
     * Converts a single pixel normalized against its local blurred paper background luminance
     * into an ARGB pixel with smooth transparency.
     */
    fun pixelToTransparentInk(
        argb: Int,
        localPaperLuminance: Float,
        config: CleanupConfig = CleanupConfig(),
    ): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF

        val luma = (0.299f * r + 0.587f * g + 0.114f * b) / max(1f, localPaperLuminance)
        val clamped = min(1f, max(0f, luma))

        // Soft alpha ramp: 1.0 when <= inkFloor, 0.0 when >= paperCeiling
        val alphaFloat = when {
            clamped <= config.inkFloor -> 1f
            clamped >= config.paperCeiling -> 0f
            else -> 1f - (clamped - config.inkFloor) / (config.paperCeiling - config.inkFloor)
        }
        val alpha = (alphaFloat * 255f).toInt().coerceIn(0, 255)
        if (alpha == 0) return 0x00000000

        val rgb = config.inkTintRgb?.and(0x00FFFFFF) ?: (argb and 0x00FFFFFF)
        return (alpha shl 24) or rgb
    }
}
