package com.hilalsameer.videoaistudio.media

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Platform-decoder audio extraction (0.14.7, TD-047) — the
 * rescue rung that replaces the FFmpeg pan rescue.
 *
 * Why: on the owner's phone a corrupt AAC frame made FFmpeg
 * report 13 channels with no layout. The plain command died
 * at the rematrix wall with an error card (0.14.4); the pan
 * rescue (0.14.5) and its discard-corrupt hardening
 * (0.14.6) both got past that wall and then the whole app
 * died ~3 s after the tap — a native crash inside FFmpeg's
 * decoder, which no Kotlin catch can hold. Host-side, even
 * FFmpeg 6.0.1 (the shipped FFmpegKit's version) survives
 * every synthetic corruption we built, so the fault is in
 * that file's specific corruption and cannot be reproduced
 * or patched blind.
 *
 * The way out is to not decode that stream with FFmpeg at
 * all: Android's own decoder (MediaCodec, running in the
 * media server process) decodes the audio track to PCM.
 * A corrupt frame there surfaces as a codec error we can
 * catch and report — the app process survives. The PCM is
 * written as a WAV, and FFmpeg then only encodes that clean
 * WAV to MP3, a path with no corrupt input left.
 *
 * Pure helpers (WAV header, channel downmix) are separate
 * so they are unit-testable without a device.
 */
object PlatformAudioExtract {

    /** 44-byte canonical WAV header for 16-bit PCM. */
    fun wavHeader(sampleRate: Int, channels: Int, dataBytes: Long): ByteArray {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt((36 + dataBytes).toInt())
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)                 // fmt chunk size
        buf.putShort(1)                // PCM
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(16)               // bits per sample
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataBytes.toInt())
        return buf.array()
    }

    /**
     * Interleaved 16-bit PCM with [channels] channels -> the
     * first two channels only (mono passes through untouched).
     * A corrupt stream can claim any channel count; the WAV
     * we hand to the MP3 encoder must be mono or stereo.
     */
    fun downmixToStereo(pcm: ByteArray, length: Int, channels: Int): ByteArray {
        if (channels <= 2) return pcm.copyOf(length)
        val frameBytes = channels * 2
        val frames = length / frameBytes
        val out = ByteArray(frames * 4)
        var src = 0
        var dst = 0
        repeat(frames) {
            out[dst] = pcm[src]; out[dst + 1] = pcm[src + 1]
            out[dst + 2] = pcm[src + 2]; out[dst + 3] = pcm[src + 3]
            src += frameBytes
            dst += 4
        }
        return out
    }

    /**
     * Decode [input]'s first audio track to a 16-bit PCM WAV
     * at [wavOut] with the platform decoder. Returns null on
     * success, else a short error description. [onProgress]
     * receives decoded media time in milliseconds, the same
     * contract as MediaEngine.run. Never throws: codec and
     * extractor failures come back as the error string, and
     * a partial WAV is deleted on failure or cancel.
     */
    fun decodeToWav(
        input: File,
        wavOut: File,
        isCancelled: () -> Boolean,
        onProgress: (Long) -> Unit
    ): String? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var raf: RandomAccessFile? = null
        try {
            extractor.setDataSource(input.absolutePath)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    trackFormat = format
                    break
                }
            }
            val format = trackFormat ?: return "no audio track in file"
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: return "audio track has no mime type"
            extractor.selectTrack(trackIndex)

            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE))
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT))
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            if (sampleRate <= 0) sampleRate = 44100
            if (channels <= 0) channels = 2

            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            wavOut.parentFile?.mkdirs()
            val out = RandomAccessFile(wavOut, "rw")
            raf = out
            out.setLength(0)
            // Placeholder header; rewritten with real sizes at
            // the end once the decoded length is known.
            out.write(wavHeader(sampleRate, minOf(channels, 2), 0))

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var dataBytes = 0L
            var stallRounds = 0
            while (!outputDone) {
                if (isCancelled()) {
                    out.close(); raf = null
                    wavOut.delete()
                    return "cancelled"
                }
                var progressed = false
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        progressed = true
                        val inBuf = decoder.getInputBuffer(inIndex)
                        val size = if (inBuf != null)
                            extractor.readSampleData(inBuf, 0) else -1
                        if (size < 0) {
                            decoder.queueInputBuffer(
                                inIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(
                                inIndex, 0, size,
                                extractor.sampleTime, 0
                            )
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex >= 0 -> {
                        progressed = true
                        val outBuf = decoder.getOutputBuffer(outIndex)
                        if (info.size > 0 && outBuf != null) {
                            val pcm = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.get(pcm)
                            val stereo = downmixToStereo(pcm, info.size, channels)
                            out.write(stereo)
                            dataBytes += stereo.size
                            onProgress(info.presentationTimeUs / 1000)
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val outFormat = decoder.outputFormat
                        if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            val sr = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (sr > 0) sampleRate = sr
                        }
                        if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            val ch = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (ch > 0) channels = ch
                        }
                    }
                }
                // A decoder wedged by corruption must fail the
                // job, not hang it: ~30 s without any buffer
                // movement is a dead end.
                if (progressed) stallRounds = 0 else {
                    stallRounds++
                    if (stallRounds > 3000) {
                        out.close(); raf = null
                        wavOut.delete()
                        return "platform decoder stalled"
                    }
                }
            }
            if (dataBytes == 0L) {
                out.close(); raf = null
                wavOut.delete()
                return "platform decoder produced no audio"
            }
            out.seek(0)
            out.write(wavHeader(sampleRate, minOf(channels, 2), dataBytes))
            out.close(); raf = null
            return null
        } catch (e: Exception) {
            try { raf?.close() } catch (_: Exception) { }
            wavOut.delete()
            return "platform decoder: ${e.javaClass.simpleName}: ${e.message}"
        } finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            extractor.release()
        }
    }
}
