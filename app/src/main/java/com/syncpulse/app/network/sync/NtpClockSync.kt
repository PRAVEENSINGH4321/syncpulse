package com.syncpulse.app.network.sync

import java.util.ArrayDeque

/**
 * Lightweight NTP-style 4-timestamp clock synchronization estimator.
 *
 * All timestamps are monotonic microseconds (e.g. SystemClock.elapsedRealtimeNanos() / 1000L):
 *   t1 = client send time
 *   t2 = host receive time
 *   t3 = host send time
 *   t4 = client receive time
 *
 *   rttUs         = (t4 - t1) - (t3 - t2)
 *   oneWayDelayUs = rttUs / 2
 *   clockOffsetUs = ((t2 - t1) + (t3 - t4)) / 2
 *
 * Mapping: estimatedHostTimeUs = clientTimeUs + clockOffsetUs
 */
class NtpClockSync(private val windowSize: Int = 12) {

    data class Sample(
        val rttUs: Long,
        val oneWayDelayUs: Long,
        val clockOffsetUs: Long
    )

    private val lock = Any()
    private val history = ArrayDeque<Sample>(windowSize)

    @Volatile
    var clockOffsetUs: Double = 0.0
        private set

    @Volatile
    var oneWayDelayUs: Long = 0L
        private set

    @Volatile
    var rttUs: Long = 0L
        private set

    @Volatile
    var sampleCount: Int = 0
        private set

    val clockOffsetMs: Double
        get() = clockOffsetUs / 1_000.0

    val oneWayDelayMs: Int
        get() = (oneWayDelayUs / 1_000L).toInt().coerceAtLeast(0)

    val rttMs: Int
        get() = (rttUs / 1_000L).toInt().coerceAtLeast(0)

    val isSynced: Boolean
        get() = sampleCount >= 3

    fun reset() {
        synchronized(lock) {
            history.clear()
            clockOffsetUs = 0.0
            oneWayDelayUs = 0L
            rttUs = 0L
            sampleCount = 0
        }
    }

    /**
     * Seeds an immediate rough offset from JOIN_ACK.nowHostUs so the very first
     * audio chunks don't get dropped before the NTP burst finishes converging.
     */
    fun seedInitialOffset(hostNowUs: Long, clientNowUs: Long) {
        synchronized(lock) {
            if (sampleCount == 0 && hostNowUs > 0L) {
                clockOffsetUs = (hostNowUs - clientNowUs).toDouble()
            }
        }
    }

    fun recordPong(t1Us: Long, t2Us: Long, t3Us: Long, t4Us: Long): Sample {
        val rawRtt = (t4Us - t1Us) - (t3Us - t2Us)
        val rtt = rawRtt.coerceAtLeast(0L)
        val oneWay = rtt / 2L
        val offset = ((t2Us - t1Us) + (t3Us - t4Us)) / 2L
        val sample = Sample(rttUs = rtt, oneWayDelayUs = oneWay, clockOffsetUs = offset)

        synchronized(lock) {
            if (history.size >= windowSize) {
                history.removeFirst()
            }
            history.addLast(sample)
            sampleCount++

            // Choose the lowest-RTT sample in the sliding window to reject asymmetric Wi-Fi jitter
            val best = history.minByOrNull { it.rttUs } ?: sample
            rttUs = best.rttUs
            oneWayDelayUs = best.oneWayDelayUs

            clockOffsetUs = if (sampleCount == 1) {
                best.clockOffsetUs.toDouble()
            } else if (sampleCount <= 6) {
                // Fast initial convergence during join burst
                clockOffsetUs * 0.35 + best.clockOffsetUs * 0.65
            } else {
                // Gentle smoothing to resist sudden spikes while tracking crystal drift
                val delta = best.clockOffsetUs - clockOffsetUs
                val alpha = if (kotlin.math.abs(delta) > 50_000.0) 0.5 else 0.18
                clockOffsetUs + delta * alpha
            }
        }
        return sample
    }

    fun clientToHostUs(clientUs: Long): Long = clientUs + clockOffsetUs.toLong()

    fun hostToClientUs(hostUs: Long): Long = hostUs - clockOffsetUs.toLong()

    companion object {
        fun computeSample(t1Us: Long, t2Us: Long, t3Us: Long, t4Us: Long): Sample {
            val rtt = ((t4Us - t1Us) - (t3Us - t2Us)).coerceAtLeast(0L)
            val offset = ((t2Us - t1Us) + (t3Us - t4Us)) / 2L
            return Sample(rttUs = rtt, oneWayDelayUs = rtt / 2L, clockOffsetUs = offset)
        }
    }
}
