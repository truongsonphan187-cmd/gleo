// SPDX-License-Identifier: GPL-3.0-only
package dev.son.gleo.playback

import android.media.AudioDeviceInfo
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Active Android audio output route used by **Gleo HFR-X** to automatically run on
 * Bluetooth / wired headphones / USB DACs and cleanly auto-bypass on the phone's built-in
 * speaker (avoiding speaker shrillness and saving power).
 */
enum class AudioOutputRoute(val allowHfrx: Boolean) {
    BLUETOOTH(allowHfrx = true),
    HEADSET(allowHfrx = true),
    SPEAKER(allowHfrx = false),
    OTHER(allowHfrx = true);

    companion object {
        fun fromDeviceType(deviceType: Int): AudioOutputRoute = when (deviceType) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_HEARING_AID,
            26, // TYPE_BLE_HEADSET (API 31+)
            27, // TYPE_BLE_SPEAKER (API 31+)
            30, // TYPE_BLE_BROADCAST (API 33+)
            -> BLUETOOTH

            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_DOCK,
            31, // TYPE_DOCK_ANALOG (API 34+)
            -> HEADSET

            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            24, // TYPE_BUILTIN_SPEAKER_SAFE (API 29+)
            -> SPEAKER

            else -> OTHER
        }
    }
}

/**
 * Source stream quality profile used by **Gleo HFR-X** to adapt reconstruction strength
 * automatically based on the active YouTube Music stream bitrate/codec.
 */
enum class HfrxSourceProfile(
    val airIntensity: Float,
    val transientIntensity: Float,
    val shortLabel: String,
) {
    /** 48 kbps AAC (itag 139 / HLS 233) — aggressive high-frequency roll-off. */
    LOW_BITRATE(airIntensity = 1.00f, transientIntensity = 1.00f, shortLabel = "AAC 48k"),

    /** 128 kbps AAC (itag 140 / HLS 234) — typical ~15.5-16 kHz encoder low-pass. */
    STANDARD_AAC(airIntensity = 1.00f, transientIntensity = 1.00f, shortLabel = "AAC 128k"),

    /** 130-160 kbps Opus 48 kHz (itag 251) — cleaner highs, gently smoothed transients. */
    STANDARD_OPUS(airIntensity = 0.55f, transientIntensity = 0.80f, shortLabel = "Opus"),

    /** 256 kbps Premium Opus/AAC (itag 774 / 141 / HLS 235) — light studio polish only. */
    HIGH_BITRATE(airIntensity = 0.25f, transientIntensity = 0.45f, shortLabel = "256k HQ");

    companion object {
        fun fromItag(itag: Int): HfrxSourceProfile = when (itag) {
            774, 141, 235 -> HIGH_BITRATE
            251 -> STANDARD_OPUS
            140, 234 -> STANDARD_AAC
            139, 233 -> LOW_BITRATE
            else -> STANDARD_OPUS
        }
    }
}

/**
 * Lightweight live audio pipeline telemetry published to UI (Now Playing & Settings)
 * so the user can directly verify 32-bit float output, sample rate, and active HFR-X state.
 */
data class AudioPipelineInfo(
    val sampleRateHz: Int = 48_000,
    val floatOutput: Boolean = true,
    val hfrxEnabled: Boolean = false,
    val sourceProfile: HfrxSourceProfile = HfrxSourceProfile.STANDARD_OPUS,
    val outputRoute: AudioOutputRoute = AudioOutputRoute.BLUETOOTH,
) {
    /** True when the user enabled HFR-X AND the current audio route supports it (non-speaker). */
    val hfrxActive: Boolean get() = hfrxEnabled && outputRoute.allowHfrx

    fun badgeText(speakerLabel: String = "Speaker"): String {
        val khz = if (sampleRateHz % 1000 == 0) "${sampleRateHz / 1000} kHz"
        else "%.1f kHz".format(sampleRateHz / 1000.0)
        val depth = if (floatOutput) "32-bit" else "16-bit"
        return when {
            hfrxActive -> "HFR-X · $depth · $khz"
            hfrxEnabled && !outputRoute.allowHfrx -> "HFR-X ($speakerLabel) · $depth · $khz"
            else -> "$depth · $khz"
        }
    }
}

/**
 * **Gleo HFR-X v3** — *High-Frequency Reconstruction eXtended*
 *
 * Pure 32-bit IEEE float, zero-allocation, zero-latency (`0.00 ms`) real-time psychoacoustic
 * reconstruction engine running inside [AudioMasteringSink] (directly before the -0.20 dBFS
 * Bluetooth true-peak soft-limiter and Android's 32-bit float AudioFlinger mixer).
 *
 * Grounded in Larsen & Aarts (*Audio Bandwidth Extension*) + adaptive mastering DSP:
 * 1. **Low-IMD 2nd-Harmonic Reconstruction + Natural Spectral Rolloff:** Narrower `6.8 kHz`
 *    (`Q = 1.65`) driver band minimizes polyphonic intermodulation; amplitude-linear 2nd-harmonic
 *    synthesis (`driver^2 / env`) with quadratic silence gating (`0.0f` during silence, zero hiss)
 *    feeds an `11.5 kHz` high-pass + `15.5 kHz` `-6 dB/oct` natural acoustic rolloff filter,
 *    rebuilding compressed `16-20 kHz` air to match natural wideband decay.
 * 2. **Dual 1-Way Protection Guards (`0 ms` latency, smooth `25 ms` down / `300 ms` up — zero pumping):**
 *    - *1-Way Bright Guard:* measures `> 12.2 kHz` vs `6.8 kHz` ratio and strictly scales DOWN
 *      (`0.18..1.0`, never amplifies) on already-bright mixes so cymbals/EDM never over-brighten.
 *    - *Warm / Lo-Fi Intent Gate:* measures `6.8 kHz` vs full-band level and tapers smoothly
 *      toward `0` on artistically dark/warm/lo-fi tracks (`< 4.5 kHz`), preserving melancholic mood.
 * 3. **Subtle Guard-Controlled Studio Air Shelf:** max `+1.1 dB` on 128k AAC (`+0.6 dB` on Opus),
 *    continuously attenuated by the dual guards so clean bright tracks remain virtually flat.
 * 4. **Time-Domain Micro-Transient Clarity (`> 6.2 kHz`):** fast (`0.8/6 ms`) vs slow (`18/45 ms`)
 *    envelope lifts only `~6-8 ms` percussive/plucked attacks; `0 dB` on sustained vocals/notes.
 * 5. **Time-Domain Dynamic De-Harsh (`7.4 kHz, Q = 2.4`):** rests at `0.0 dB` normally and notches
 *    up to `-2.4 dB` only during sharp digital/Bluetooth sibilance spikes.
 * 6. **Click-free 30 ms Wet/Dry Ramp:** smooth transitions on live A/B toggle and on Android
 *    Bluetooth <-> Phone Speaker route switches.
 */
class HfrxAudioEngine {

    @Volatile
    private var userEnabled: Boolean = false

    @Volatile
    private var outputRoute: AudioOutputRoute = AudioOutputRoute.BLUETOOTH

    @Volatile
    private var targetWetMix: Float = 0f

    @Volatile
    private var sourceProfile: HfrxSourceProfile = HfrxSourceProfile.STANDARD_OPUS

    @Volatile
    private var lastGuardSample: Float = 1f

    // Audio-thread state only (zero allocations during processSample)
    private var sampleRate: Int = 48_000
    private var channelCount: Int = 2
    private var activeForRate: Boolean = true
    private var currentWetMix: Float = 0f
    private var wetMixStep: Float = 1f / (48_000f * 0.030f)
    private var configuredShelfProfile: HfrxSourceProfile? = null

    // Envelope & 1-pole filter coefficients
    private var envDriverAtk = 0f
    private var envDriverRel = 0f
    private var envSlowSpecAtk = 0f
    private var envSlowSpecRel = 0f
    private var guardDownCoeff = 0f
    private var guardUpCoeff = 0f
    private var airRolloffAlpha = 0f
    private var envFastAtk = 0f
    private var envFastRel = 0f
    private var envSlowAtk = 0f
    private var envSlowRel = 0f
    private var envHarshAtk = 0f
    private var envHarshRel = 0f
    private var envRefAtk = 0f
    private var envRefRel = 0f
    private var deHarshSmoothCoeff = 0f

    private var channels: Array<ChannelState> = Array(2) { ChannelState() }

    init {
        configure(48_000, 2)
    }

    val isEnabled: Boolean get() = userEnabled
    val isActive: Boolean get() = targetWetMix > 0f
    val currentProfile: HfrxSourceProfile get() = sourceProfile
    val currentOutputRoute: AudioOutputRoute get() = outputRoute
    internal val lastGuard: Float get() = lastGuardSample

    fun setEnabled(enabled: Boolean) {
        userEnabled = enabled
        recomputeTargetWetMix()
    }

    fun setOutputRoute(route: AudioOutputRoute) {
        outputRoute = route
        recomputeTargetWetMix()
    }

    private fun recomputeTargetWetMix() {
        targetWetMix = if (userEnabled && outputRoute.allowHfrx) 1f else 0f
    }

    fun setSourceProfile(profile: HfrxSourceProfile) {
        sourceProfile = profile
    }

    fun configure(sampleRateHz: Int, numChannels: Int) {
        sampleRate = sampleRateHz.coerceAtLeast(8_000)
        channelCount = numChannels.coerceIn(1, 8)
        if (channels.size < channelCount) {
            channels = Array(channelCount) { ChannelState() }
        } else {
            for (ch in channels) ch.reset()
        }

        // Only run ultrasonic reconstruction when Nyquist >= 16 kHz (all 32 / 44.1 / 48 / 96 kHz streams).
        activeForRate = sampleRate >= MIN_ACTIVE_SAMPLE_RATE
        wetMixStep = 1f / (sampleRate * (TOGGLE_RAMP_MS / 1000f)).coerceAtLeast(1f)
        configuredShelfProfile = null
        lastGuardSample = 1f

        val fs = sampleRate.toDouble()
        envDriverAtk = coeff(fs, 2.0)
        envDriverRel = coeff(fs, 25.0)
        envSlowSpecAtk = coeff(fs, 15.0)
        envSlowSpecRel = coeff(fs, 180.0)
        guardDownCoeff = coeff(fs, 25.0)
        guardUpCoeff = coeff(fs, 300.0)
        val rolloffFc = AIR_ROLLOFF_HZ.coerceAtMost(fs * 0.42)
        airRolloffAlpha = (1.0 - exp(-2.0 * PI * rolloffFc / fs)).toFloat()
        envFastAtk = coeff(fs, 0.8)
        envFastRel = coeff(fs, 6.0)
        envSlowAtk = coeff(fs, 18.0)
        envSlowRel = coeff(fs, 45.0)
        envHarshAtk = coeff(fs, 1.5)
        envHarshRel = coeff(fs, 35.0)
        envRefAtk = coeff(fs, 5.0)
        envRefRel = coeff(fs, 80.0)
        deHarshSmoothCoeff = coeff(fs, 8.0)

        if (activeForRate) {
            // Clamp all cutoffs strictly below 0.44 * fs for unconditional biquad stability.
            val maxF = fs * 0.44
            val driverF0 = DRIVER_CENTER_HZ.coerceAtMost(maxF * 0.50)
            val airFc = AIR_HIGHPASS_HZ.coerceAtMost(maxF)
            val airRefFc = AIR_REF_HIGHPASS_HZ.coerceAtMost(maxF)
            val transFc = TRANSIENT_HIGHPASS_HZ.coerceAtMost(maxF * 0.65)
            val harshF0 = DEHARSH_CENTER_HZ.coerceAtMost(maxF * 0.70)

            for (i in 0 until channelCount) {
                channels[i].bpDriver.setBandPass(fs, driverF0, DRIVER_Q)
                channels[i].hpAir.setHighPass(fs, airFc, BUTTERWORTH_Q)
                channels[i].hpAirRef.setHighPass(fs, airRefFc, BUTTERWORTH_Q)
                channels[i].hpTrans.setHighPass(fs, transFc, BUTTERWORTH_Q)
                channels[i].bpHarsh.setBandPass(fs, harshF0, DEHARSH_Q)
            }
            updateAirShelfLocked(sourceProfile)
        }
    }

    private fun updateAirShelfLocked(profile: HfrxSourceProfile) {
        if (!activeForRate || configuredShelfProfile == profile) return
        val fs = sampleRate.toDouble()
        val shelfFc = AIR_SHELF_HZ.coerceAtMost(fs * 0.42)
        val gainDb = AIR_SHELF_MAX_DB * profile.airIntensity
        for (i in 0 until channelCount) {
            channels[i].shAir.setHighShelf(fs, shelfFc, gainDb, BUTTERWORTH_Q)
        }
        configuredShelfProfile = profile
    }

    fun resetState() {
        for (i in 0 until channels.size) {
            channels[i].reset()
        }
        currentWetMix = targetWetMix
        lastGuardSample = 1f
    }

    /**
     * Fast check before entering per-sample DSP loops: returns true only when HFR-X is active
     * (enabled AND route allows it) or smoothly ramping out, and the stream sample rate supports
     * ultrasonic reconstruction.
     */
    fun isProcessingNeeded(): Boolean =
        activeForRate && (targetWetMix > 0f || currentWetMix > 0f)

    /**
     * Advances the smooth 30 ms wet/dry toggle ramp once per audio frame (shared identically
     * across L/R channels to preserve stereo imaging during A/B switching or route changes).
     */
    fun advanceFrameMix(): Float {
        val profile = sourceProfile
        if (configuredShelfProfile != profile) {
            updateAirShelfLocked(profile)
        }
        val target = targetWetMix
        val cur = currentWetMix
        if (cur != target) {
            val diff = target - cur
            currentWetMix = if (abs(diff) <= wetMixStep) {
                target
            } else {
                cur + if (diff > 0f) wetMixStep else -wetMixStep
            }
        }
        return currentWetMix
    }

    /**
     * Processes one 32-bit float sample for [channelIndex] with current frame [wetMix] (0..1).
     */
    fun processSample(channelIndex: Int, x: Float, wetMix: Float): Float {
        if (!x.isFinite()) return 0f
        if (wetMix <= 0f || channelIndex >= channels.size) return x

        val st = channels[channelIndex]
        val profile = sourceProfile
        val absFull = abs(x)

        // 1. Driver band (6.8 kHz, Q=1.65) + Full-band & >12.2 kHz spectral monitors (0 ms latency)
        val driver = st.bpDriver.process(x)
        val absDriver = abs(driver)
        st.envDriver += (absDriver - st.envDriver) * (if (absDriver > st.envDriver) envDriverAtk else envDriverRel)
        st.envDriverSlow += (absDriver - st.envDriverSlow) * (if (absDriver > st.envDriverSlow) envSlowSpecAtk else envSlowSpecRel)

        val airRef = st.hpAirRef.process(x)
        val absAirRef = abs(airRef)
        st.envAirRef += (absAirRef - st.envAirRef) * (if (absAirRef > st.envAirRef) envSlowSpecAtk else envSlowSpecRel)
        st.envRef += (absFull - st.envRef) * (if (absFull > st.envRef) envRefAtk else envRefRel)

        // 2. Dual 1-Way Protection Guards (strictly <= 1.0, never boosts dark/sad tracks):
        //    (a) Bright Guard: backs off to 0.18x when >12.2 kHz is already bright vs 6.8 kHz.
        //    (b) Warm/Lo-Fi Intent Gate: tapers toward 0 when artist intentionally filtered >4.5 kHz.
        val brightRatio = if (st.envDriverSlow > BRIGHT_MIN_DRIVER) {
            st.envAirRef / (st.envDriverSlow + BRIGHT_MIN_DRIVER)
        } else {
            0f
        }
        val brightNorm = ((brightRatio - BRIGHT_RATIO_START) / BRIGHT_RATIO_SPAN).coerceIn(0f, 1f)
        val rawBrightGuard = 1f - brightNorm * (1f - BRIGHT_GUARD_MIN)

        val presenceRatio = st.envDriverSlow / (st.envRef + WARM_REF_FLOOR)
        val rawWarmGate = ((presenceRatio - WARM_PRESENCE_START) / WARM_PRESENCE_SPAN).coerceIn(0f, 1f)

        val rawGuard = rawBrightGuard * rawWarmGate
        st.guard += (rawGuard - st.guard) * (if (rawGuard < st.guard) guardDownCoeff else guardUpCoeff)
        val guard = st.guard
        if (channelIndex == 0) lastGuardSample = guard

        // 3. Larsen & Aarts 2nd-harmonic synthesis + natural -6 dB/oct upper acoustic rolloff
        val airDenom = maxOf(st.envDriver, absDriver * 0.65f) + SILENCE_GATE_FLOOR
        val normH2 = (driver * driver) / airDenom
        val airHp = st.hpAir.process(normH2)
        st.lpAirState += (airHp - st.lpAirState) * airRolloffAlpha
        val airHarm = st.lpAirState * (AIR_MIX_MAX * profile.airIntensity * guard)

        // 4. Subtle guard-controlled studio air shelf (drops near 0 dB on bright or lo-fi tracks)
        val shelfDelta = (st.shAir.process(x) - x) * guard

        // 5. Time-Domain Micro-Transient Clarity (> 6.2 kHz fast percussive attacks only; 0 dB on sustains)
        val hi = st.hpTrans.process(x)
        val absHi = abs(hi)
        st.envFast += (absHi - st.envFast) * (if (absHi > st.envFast) envFastAtk else envFastRel)
        st.envSlow += (absHi - st.envSlow) * (if (absHi > st.envSlow) envSlowAtk else envSlowRel)
        val transDelta = (st.envFast - st.envSlow).coerceAtLeast(0f)
        val transRatio = (transDelta / (st.envSlow + TRANSIENT_NOISE_FLOOR)).coerceIn(0f, 1f)
        val transScale = 0.45f + 0.55f * guard
        val transOut = hi * (transRatio * TRANSIENT_BOOST_MAX * profile.transientIntensity * transScale)

        // 6. Time-Domain Dynamic De-Harsh (6.5-8.5 kHz zero-phase dynamic bell; 0 dB unless harsh spike occurs)
        val harsh = st.bpHarsh.process(x)
        val absHarsh = abs(harsh)
        st.envHarsh += (absHarsh - st.envHarsh) * (if (absHarsh > st.envHarsh) envHarshAtk else envHarshRel)

        val rawCut = if (st.envHarsh > DEHARSH_MIN_LEVEL) {
            val ratio = st.envHarsh / (st.envRef + 0.02f)
            val excess = (ratio - DEHARSH_RATIO_THRESHOLD).coerceIn(0f, DEHARSH_RATIO_SPAN)
            (excess / DEHARSH_RATIO_SPAN) * DEHARSH_MAX_CUT
        } else {
            0f
        }
        st.deHarshCut += (rawCut - st.deHarshCut) * deHarshSmoothCoeff
        val deHarshOut = harsh * st.deHarshCut

        val wet = x + shelfDelta + airHarm + transOut - deHarshOut
        return x + wetMix * (wet - x)
    }

    private class ChannelState {
        val shAir = Biquad()
        val bpDriver = Biquad()
        val hpAir = Biquad()
        val hpAirRef = Biquad()
        val hpTrans = Biquad()
        val bpHarsh = Biquad()

        var lpAirState = 0f
        var envDriver = 0f
        var envDriverSlow = 0f
        var envAirRef = 0f
        var guard = 1f
        var envFast = 0f
        var envSlow = 0f
        var envHarsh = 0f
        var envRef = 0f
        var deHarshCut = 0f

        fun reset() {
            shAir.reset()
            bpDriver.reset()
            hpAir.reset()
            hpAirRef.reset()
            hpTrans.reset()
            bpHarsh.reset()
            lpAirState = 0f
            envDriver = 0f
            envDriverSlow = 0f
            envAirRef = 0f
            guard = 1f
            envFast = 0f
            envSlow = 0f
            envHarsh = 0f
            envRef = 0f
            deHarshCut = 0f
        }
    }

    /**
     * Direct Form II Transposed 2nd-order RBJ biquad with denormal protection.
     */
    private class Biquad {
        private var b0 = 1f
        private var b1 = 0f
        private var b2 = 0f
        private var a1 = 0f
        private var a2 = 0f
        private var z1 = 0f
        private var z2 = 0f

        fun setHighPass(fs: Double, fc: Double, q: Double) {
            val w0 = 2.0 * PI * fc / fs
            val cosW = cos(w0)
            val sinW = sin(w0)
            val alpha = sinW / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = (((1.0 + cosW) * 0.5) / a0).toFloat()
            b1 = (-(1.0 + cosW) / a0).toFloat()
            b2 = (((1.0 + cosW) * 0.5) / a0).toFloat()
            a1 = ((-2.0 * cosW) / a0).toFloat()
            a2 = ((1.0 - alpha) / a0).toFloat()
        }

        /** Constant-0-dB-peak Band-Pass (exact 1.0 gain and 0 deg phase shift at f0). */
        fun setBandPass(fs: Double, f0: Double, q: Double) {
            val w0 = 2.0 * PI * f0 / fs
            val cosW = cos(w0)
            val sinW = sin(w0)
            val alpha = sinW / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = (alpha / a0).toFloat()
            b1 = 0f
            b2 = (-alpha / a0).toFloat()
            a1 = ((-2.0 * cosW) / a0).toFloat()
            a2 = ((1.0 - alpha) / a0).toFloat()
        }

        /** Minimum-phase RBJ High-Shelf (0.00 dB flat passband below shelf corner, zero phase dip). */
        fun setHighShelf(fs: Double, f0: Double, gainDb: Double, q: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * f0 / fs
            val cosW = cos(w0)
            val sinW = sin(w0)
            val alpha = sinW / (2.0 * q)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0 = (a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha
            b0 = ((a * ((a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha)) / a0).toFloat()
            b1 = ((-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW)) / a0).toFloat()
            b2 = ((a * ((a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha)) / a0).toFloat()
            a1 = ((2.0 * ((a - 1.0) - (a + 1.0) * cosW)) / a0).toFloat()
            a2 = (((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha) / a0).toFloat()
        }

        fun reset() {
            z1 = 0f
            z2 = 0f
        }

        fun process(x: Float): Float {
            val y = b0 * x + z1
            var nz1 = b1 * x - a1 * y + z2
            var nz2 = b2 * x - a2 * y
            if (abs(nz1) < 1e-20f) nz1 = 0f
            if (abs(nz2) < 1e-20f) nz2 = 0f
            z1 = nz1
            z2 = nz2
            return y
        }
    }

    companion object {
        internal const val MIN_ACTIVE_SAMPLE_RATE = 32_000
        internal const val AIR_SHELF_HZ = 12_500.0
        internal const val AIR_SHELF_MAX_DB = 1.1
        internal const val DRIVER_CENTER_HZ = 6_800.0
        internal const val DRIVER_Q = 1.65
        internal const val AIR_HIGHPASS_HZ = 11_500.0
        internal const val AIR_ROLLOFF_HZ = 15_500.0
        internal const val AIR_REF_HIGHPASS_HZ = 12_200.0
        internal const val TRANSIENT_HIGHPASS_HZ = 6_200.0
        internal const val DEHARSH_CENTER_HZ = 7_400.0
        internal const val DEHARSH_Q = 2.4
        private const val BUTTERWORTH_Q = 0.7071067811865476

        internal const val AIR_MIX_MAX = 0.27f           // Larsen & Aarts 2nd harmonics + natural -6 dB/oct rolloff
        internal const val TRANSIENT_BOOST_MAX = 0.36f   // Crisp ~6-8 ms percussive attack lift >6.2 kHz
        internal const val DEHARSH_MAX_CUT = 0.24f       // Up to -2.4 dB smooth bell ONLY on harsh spikes
        private const val BRIGHT_MIN_DRIVER = 0.002f
        private const val BRIGHT_RATIO_START = 0.24f
        private const val BRIGHT_RATIO_SPAN = 0.26f
        private const val BRIGHT_GUARD_MIN = 0.18f
        private const val WARM_REF_FLOOR = 0.015f
        private const val WARM_PRESENCE_START = 0.065f
        private const val WARM_PRESENCE_SPAN = 0.070f
        private const val SILENCE_GATE_FLOOR = 0.0015f   // -56 dBFS quadratic silence gate (zero hiss)
        private const val TRANSIENT_NOISE_FLOOR = 0.003f
        private const val DEHARSH_MIN_LEVEL = 0.015f     // Never touches quiet passages
        private const val DEHARSH_RATIO_THRESHOLD = 0.18f
        private const val DEHARSH_RATIO_SPAN = 0.35f
        private const val TOGGLE_RAMP_MS = 30f

        private fun coeff(fs: Double, timeMs: Double): Float {
            val samples = (fs * (timeMs / 1000.0)).coerceAtLeast(1.0)
            return (1.0 - exp(-1.0 / samples)).toFloat()
        }
    }
}
