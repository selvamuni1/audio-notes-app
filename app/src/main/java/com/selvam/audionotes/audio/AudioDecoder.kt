package com.selvam.audionotes.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Decodes any audio (or the audio track of a video) that Android can play
 * into 16 kHz mono 16-bit PCM, which is what whisper expects.
 * Works in a streaming way so a 2-hour file does not need 2 hours of audio in RAM.
 */
object AudioDecoder {

    const val TARGET_RATE = 16000

    /** @return duration of the decoded audio in milliseconds. */
    fun decodeToPcm16k(
        context: Context,
        uri: Uri,
        out: File,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
        } catch (e: Exception) {
            extractor.release()
            throw IOException("This file can't be opened: ${e.message}")
        }

        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        if (trackIndex < 0 || format == null) {
            extractor.release()
            throw IOException("No audio track found in this file")
        }
        extractor.selectTrack(trackIndex)

        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = max(1, format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

        val codec = try {
            MediaCodec.createDecoderByType(mime).also {
                it.configure(format, null, null, 0)
                it.start()
            }
        } catch (e: Exception) {
            extractor.release()
            throw IOException("This audio format ($mime) is not supported on this phone")
        }

        var resampler = Resampler(sampleRate, TARGET_RATE)
        var mono = FloatArray(0)
        var outBytes = ByteArray(0)
        var writtenSamples = 0L
        val info = MediaCodec.BufferInfo()

        try {
            BufferedOutputStream(FileOutputStream(out), 1 shl 16).use { os ->
                fun writeSamples(samples: FloatArray, n: Int) {
                    if (n <= 0) return
                    if (outBytes.size < n * 2) outBytes = ByteArray(n * 2)
                    for (i in 0 until n) {
                        val v = (samples[i] * 32767f).roundToInt().coerceIn(-32768, 32767)
                        outBytes[2 * i] = (v and 0xFF).toByte()
                        outBytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
                    }
                    os.write(outBytes, 0, n * 2)
                    writtenSamples += n
                }

                var inputDone = false
                var outputDone = false
                var lastReported = -1
                while (!outputDone) {
                    if (isCancelled()) throw CancellationException("cancelled")

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val size = extractor.readSampleData(buf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIdx >= 0) {
                        val ob = codec.getOutputBuffer(outIdx)
                        if (ob != null && info.size > 0) {
                            ob.position(info.offset)
                            ob.limit(info.offset + info.size)
                            val bb = ob.slice().order(ByteOrder.LITTLE_ENDIAN)
                            val frames: Int
                            if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                val fb = bb.asFloatBuffer()
                                frames = fb.remaining() / channels
                                if (mono.size < frames) mono = FloatArray(frames)
                                for (f in 0 until frames) {
                                    var s = 0f
                                    for (c in 0 until channels) s += fb.get(f * channels + c)
                                    mono[f] = s / channels
                                }
                            } else {
                                val sb = bb.asShortBuffer()
                                frames = sb.remaining() / channels
                                if (mono.size < frames) mono = FloatArray(frames)
                                for (f in 0 until frames) {
                                    var s = 0f
                                    for (c in 0 until channels) s += sb.get(f * channels + c)
                                    mono[f] = s / (channels * 32768f)
                                }
                            }
                            val res = resampler.process(mono, frames)
                            writeSamples(res, resampler.lastCount)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true

                        if (durationUs > 0) {
                            val p = (info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f)
                            val pct = (p * 100).toInt()
                            if (pct != lastReported) {
                                lastReported = pct
                                onProgress(p)
                            }
                        }
                    } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val of = codec.outputFormat
                        sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = max(1, of.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        resampler = Resampler(sampleRate, TARGET_RATE)
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            extractor.release()
        }

        if (writtenSamples == 0L) throw IOException("No audio could be decoded from this file")
        onProgress(1f)
        return writtenSamples * 1000 / TARGET_RATE
    }
}

/**
 * Streaming resampler: 4th-order low-pass (to avoid aliasing) + linear interpolation.
 * Plenty good for speech recognition.
 */
class Resampler(inRate: Int, private val outRate: Int) {
    private val passthrough = inRate == outRate
    private val step = inRate.toDouble() / outRate
    private var pos = 1.0
    private var prev = 0f
    private var out = FloatArray(0)
    var lastCount = 0
        private set

    private val filters: Array<Biquad> =
        if (inRate > outRate) {
            val cutoff = minOf(7200.0, inRate * 0.45)
            arrayOf(Biquad.lowPass(inRate, cutoff, 0.5412), Biquad.lowPass(inRate, cutoff, 1.3066))
        } else emptyArray()

    /** Returns a buffer whose first [lastCount] values are the output samples. */
    fun process(input: FloatArray, n: Int): FloatArray {
        if (n <= 0) { lastCount = 0; return out }
        if (passthrough) {
            if (out.size < n) out = FloatArray(n)
            System.arraycopy(input, 0, out, 0, n)
            lastCount = n
            return out
        }
        for (f in filters) f.process(input, n)

        val maxOut = (n / step).toInt() + 3
        if (out.size < maxOut) out = FloatArray(maxOut)
        var count = 0
        // virtual sequence: s[0] = prev, s[k] = input[k-1] for k in 1..n
        while (pos < n) {
            val k = pos.toInt()
            val frac = (pos - k).toFloat()
            val a = if (k == 0) prev else input[k - 1]
            val b = input[k]
            out[count++] = a + (b - a) * frac
            pos += step
        }
        pos -= n
        prev = input[n - 1]
        lastCount = count
        return out
    }
}

class Biquad(
    private val b0: Double, private val b1: Double, private val b2: Double,
    private val a1: Double, private val a2: Double,
) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(buf: FloatArray, n: Int) {
        for (i in 0 until n) {
            val x = buf[i].toDouble()
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            buf[i] = y.toFloat()
        }
    }

    companion object {
        fun lowPass(rate: Int, cutoff: Double, q: Double): Biquad {
            val w0 = 2 * PI * cutoff / rate
            val alpha = sin(w0) / (2 * q)
            val c = cos(w0)
            val a0 = 1 + alpha
            return Biquad(
                b0 = (1 - c) / 2 / a0,
                b1 = (1 - c) / a0,
                b2 = (1 - c) / 2 / a0,
                a1 = -2 * c / a0,
                a2 = (1 - alpha) / a0,
            )
        }
    }
}
