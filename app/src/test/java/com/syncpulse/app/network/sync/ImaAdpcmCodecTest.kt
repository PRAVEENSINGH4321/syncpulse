package com.syncpulse.app.network.sync

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

class ImaAdpcmCodecTest {

    @Test
    fun stereoSineRoundTripFitsInSingleUdpDatagramWithHighSnr() {
        val frames = 960 // 20 ms at 48 kHz
        val pcm = ShortArray(frames * 2)
        for (f in 0 until frames) {
            val l = (sin(2.0 * PI * 440.0 * f / 48_000.0) * 18_000.0).toInt().toShort()
            val r = (sin(2.0 * PI * 660.0 * f / 48_000.0) * 18_000.0).toInt().toShort()
            pcm[f * 2] = l
            pcm[f * 2 + 1] = r
        }

        val encoded = ImaAdpcmCodec.encodeStereo(pcm, frames)
        assertEquals(8 + (frames - 1), encoded.size) // 967 bytes (~4:1 compression vs 3840 bytes)
        assertTrue(encoded.size < 1200)

        val decoded = ImaAdpcmCodec.decodeStereo(encoded, frames)
        assertEquals(pcm.size, decoded.size)

        var signalEnergy = 0.0
        var errorEnergy = 0.0
        for (i in pcm.indices) {
            val orig = pcm[i].toDouble()
            val err = orig - decoded[i].toDouble()
            signalEnergy += orig * orig
            errorEnergy += err * err
        }
        val snrDb = 10.0 * log10(signalEnergy / errorEnergy.coerceAtLeast(1.0))
        assertTrue("Expected SNR > 25 dB for IMA-ADPCM music signal, got $snrDb dB", snrDb > 25.0)
    }

    @Test
    fun pcmByteShortConversionIsExact() {
        val samples = shortArrayOf(-32768, -1234, 0, 1, 12345, 32767)
        val bytes = ImaAdpcmCodec.shortsToPcm16Bytes(samples)
        val roundTrip = ImaAdpcmCodec.pcm16BytesToShorts(bytes)
        assertArrayEquals(samples, roundTrip)
    }
}
