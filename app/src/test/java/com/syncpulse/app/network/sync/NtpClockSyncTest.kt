package com.syncpulse.app.network.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NtpClockSyncTest {

    @Test
    fun computesExactOffsetAndOneWayDelayWhenHostIsAhead() {
        // Host clock is +1,000,000 us (+1000 ms) ahead; one-way delay = 10,000 us (10 ms)
        val sample = NtpClockSync.computeSample(
            t1Us = 5_000_000L,
            t2Us = 6_010_000L,
            t3Us = 6_012_000L,
            t4Us = 5_022_000L
        )
        assertEquals(20_000L, sample.rttUs)
        assertEquals(10_000L, sample.oneWayDelayUs)
        assertEquals(1_000_000L, sample.clockOffsetUs)
    }

    @Test
    fun computesExactNegativeOffsetWhenHostIsBehind() {
        // Host clock is -250,000 us (-250 ms) behind; one-way delay = 8,000 us (8 ms)
        val sample = NtpClockSync.computeSample(
            t1Us = 1_000_000L,
            t2Us = 758_000L,
            t3Us = 759_000L,
            t4Us = 1_017_000L
        )
        assertEquals(16_000L, sample.rttUs)
        assertEquals(8_000L, sample.oneWayDelayUs)
        assertEquals(-250_000L, sample.clockOffsetUs)
    }

    @Test
    fun slidingWindowMinRttRejectsJitterSpike() {
        val sync = NtpClockSync(windowSize = 6)
        // Clean baseline: host +500 ms ahead, 10 ms one-way delay
        repeat(4) { i ->
            val base = (i + 1) * 1_000_000L
            sync.recordPong(base, base + 510_000L, base + 511_000L, base + 21_000L)
        }
        // Inject huge asymmetric outdoor Wi-Fi spike (+180 ms downlink delay)
        sync.recordPong(5_000_000L, 5_510_000L, 5_511_000L, 5_201_000L)

        assertTrue(sync.isSynced)
        assertEquals(10, sync.oneWayDelayMs)
        assertEquals(500.0, sync.clockOffsetMs, 1.0)
        assertEquals(1_000_000L, sync.hostToClientUs(1_500_000L))
    }

    @Test
    fun seedInitialOffsetAlignsBeforeFirstNtpSample() {
        val sync = NtpClockSync()
        sync.seedInitialOffset(hostNowUs = 10_000_000L, clientNowUs = 2_000_000L)
        assertEquals(8_000.0, sync.clockOffsetMs, 0.01)
        // Once NTP samples arrive, seedInitialOffset does not overwrite calibrated offset
        sync.recordPong(2_000_000L, 10_010_000L, 10_011_000L, 2_021_000L)
        sync.seedInitialOffset(hostNowUs = 99_000_000L, clientNowUs = 0L)
        assertEquals(8_000.0, sync.clockOffsetMs, 5.0)
    }
}
