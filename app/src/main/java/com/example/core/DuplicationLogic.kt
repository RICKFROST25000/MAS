package com.example.core

/**
 * Result of negotiating client-requested packet duplication against VPS capabilities.
 * Never overwrites the user's requested value; always exposes requested and effective values.
 */
data class DuplicationNegotiationResult(
    val requestedDuplication: Int,
    val effectiveDuplication: Int,
    val requestedSetupDuplication: Int,
    val effectiveSetupDuplication: Int,
    val serverMaxDuplication: Int?,
    val serverMaxSetupDuplication: Int?,
    val isNormalCappedByServer: Boolean,
    val isSetupCappedByServer: Boolean,
    val explanation: String,
)

object DuplicationNegotiator {
    /**
     * Explicit compatibility rule:
     * - Client supports 1..12.
     * - Setup duplication must be >= normal duplication and <= 12.
     * - If the VPS advertises a max duplication level, cap the effective value to that max
     *   while keeping the user's requested preference untouched.
     * - If the VPS does NOT advertise a limit, do NOT invent one; use the requested value.
     */
    fun negotiate(
        requestedDuplication: Int,
        requestedSetupDuplication: Int,
        capability: ServerCapability,
    ): DuplicationNegotiationResult {
        val safeReq = requestedDuplication.coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION)
        val safeReqSetup = requestedSetupDuplication.coerceIn(safeReq, VpnConstants.MAX_DUPLICATION)

        val serverMax = capability.advertisedMaxDuplication?.takeIf { it >= VpnConstants.MIN_DUPLICATION }
        val serverSetupMax = capability.advertisedMaxSetupDuplication?.takeIf { it >= VpnConstants.MIN_DUPLICATION }
            ?: serverMax

        val effectiveNormal = if (serverMax != null) {
            safeReq.coerceAtMost(serverMax)
        } else {
            safeReq
        }
        val effectiveSetupRaw = if (serverSetupMax != null) {
            safeReqSetup.coerceAtMost(serverSetupMax)
        } else {
            safeReqSetup
        }
        val effectiveSetup = effectiveSetupRaw.coerceAtLeast(effectiveNormal)

        val normalCapped = serverMax != null && safeReq > serverMax
        val setupCapped = serverSetupMax != null && safeReqSetup > serverSetupMax

        val explanation = when {
            normalCapped && setupCapped ->
                "Server currently supports up to $serverMax (setup: $serverSetupMax). " +
                    "Saved preferences ($safeReq / $safeReqSetup) are preserved; effective values are $effectiveNormal / $effectiveSetup."
            normalCapped ->
                "Server currently supports only $serverMax for normal duplication. " +
                    "Requested $safeReq stays saved; applying effective $effectiveNormal."
            setupCapped ->
                "Server currently supports only $serverSetupMax for setup duplication. " +
                    "Requested $safeReqSetup stays saved; applying effective $effectiveSetup."
            serverMax != null ->
                "Within server capability limit (max $serverMax). Applying $effectiveNormal (setup: $effectiveSetup)."
            else ->
                "Server did not advertise a duplication limit. Applying requested $effectiveNormal (setup: $effectiveSetup)."
        }

        return DuplicationNegotiationResult(
            requestedDuplication = safeReq,
            effectiveDuplication = effectiveNormal,
            requestedSetupDuplication = safeReqSetup,
            effectiveSetupDuplication = effectiveSetup,
            serverMaxDuplication = serverMax,
            serverMaxSetupDuplication = serverSetupMax,
            isNormalCappedByServer = normalCapped,
            isSetupCappedByServer = setupCapped,
            explanation = explanation,
        )
    }
}

data class AdaptiveSample(
    val packetLossPercent: Double,
    val retransmissionPercent: Double,
    val rttMs: Double,
    val timestampEpochMs: Long,
)

data class AdaptiveDecision(
    val previousLevel: Int,
    val nextLevel: Int,
    val changed: Boolean,
    val reason: String,
)

/**
 * Optional hysteresis-based adaptive packet duplication controller.
 * Rules:
 * - Only reacts to sustained packet loss or retransmission pressure.
 * - NEVER increases duplication solely because latency (RTT) is high.
 * - Respects both the profile requested max and VPS-advertised max.
 * - Uses consecutive-window hysteresis and cooldown to prevent rapid oscillation.
 */
class AdaptiveDuplicationController(
    private val lossIncreaseThresholdPercent: Double = 4.0,
    private val retransmitIncreaseThresholdPercent: Double = 6.0,
    private val lossRecoverThresholdPercent: Double = 1.0,
    private val retransmitRecoverThresholdPercent: Double = 2.0,
    private val requiredHighWindows: Int = 3,
    private val requiredRecoveryWindows: Int = 5,
    private val cooldownMs: Long = 15_000L,
) {
    private var highPressureStreak = 0
    private var recoveryStreak = 0
    private var lastChangeEpochMs = 0L

    fun reset() {
        highPressureStreak = 0
        recoveryStreak = 0
        lastChangeEpochMs = 0L
    }

    fun evaluate(
        currentLevel: Int,
        minLevel: Int,
        profileRequestedMax: Int,
        serverAdvertisedMax: Int?,
        sample: AdaptiveSample,
    ): AdaptiveDecision {
        val ceiling = listOfNotNull(
            profileRequestedMax.coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION),
            serverAdvertisedMax?.coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION),
        ).min()
        val floor = minLevel.coerceIn(VpnConstants.MIN_DUPLICATION, ceiling)
        val clampedCurrent = currentLevel.coerceIn(floor, ceiling)

        if (clampedCurrent != currentLevel) {
            lastChangeEpochMs = sample.timestampEpochMs
            return AdaptiveDecision(
                previousLevel = currentLevel,
                nextLevel = clampedCurrent,
                changed = true,
                reason = "Clamped duplication to active bounds [$floor, $ceiling].",
            )
        }

        val isHighPressure = sample.packetLossPercent >= lossIncreaseThresholdPercent ||
            sample.retransmissionPercent >= retransmitIncreaseThresholdPercent
        val isRecovered = sample.packetLossPercent <= lossRecoverThresholdPercent &&
            sample.retransmissionPercent <= retransmitRecoverThresholdPercent

        if (isHighPressure) {
            highPressureStreak++
            recoveryStreak = 0
        } else if (isRecovered) {
            recoveryStreak++
            highPressureStreak = 0
        } else {
            highPressureStreak = 0
            recoveryStreak = 0
        }

        val inCooldown = lastChangeEpochMs > 0L && (sample.timestampEpochMs - lastChangeEpochMs) < cooldownMs
        if (inCooldown) {
            return AdaptiveDecision(clampedCurrent, clampedCurrent, false, "Cooldown active; avoiding oscillation.")
        }

        if (highPressureStreak >= requiredHighWindows && clampedCurrent < ceiling) {
            highPressureStreak = 0
            lastChangeEpochMs = sample.timestampEpochMs
            val next = (clampedCurrent + 1).coerceAtMost(ceiling)
            return AdaptiveDecision(
                previousLevel = clampedCurrent,
                nextLevel = next,
                changed = true,
                reason = "Sustained loss (${"%.1f".format(sample.packetLossPercent)}%) / retransmit (${"%.1f".format(sample.retransmissionPercent)}%) detected.",
            )
        }

        if (recoveryStreak >= requiredRecoveryWindows && clampedCurrent > floor) {
            recoveryStreak = 0
            lastChangeEpochMs = sample.timestampEpochMs
            val next = (clampedCurrent - 1).coerceAtLeast(floor)
            return AdaptiveDecision(
                previousLevel = clampedCurrent,
                nextLevel = next,
                changed = true,
                reason = "Sustained network recovery (loss ${"%.1f".format(sample.packetLossPercent)}%, retransmit ${"%.1f".format(sample.retransmissionPercent)}%).",
            )
        }

        val stableReason = if (sample.rttMs > 250 && !isHighPressure) {
            "High latency (${"%.0f".format(sample.rttMs)} ms) alone does not raise duplication."
        } else {
            "Holding effective duplication at $clampedCurrent."
        }
        return AdaptiveDecision(clampedCurrent, clampedCurrent, false, stableReason)
    }
}
