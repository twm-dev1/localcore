package com.localcore.app.engine

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Decodes WAV or Android-supported compressed audio (M4A, MP3, OGG, FLAC, AAC) into
 * mono 16 kHz float32 samples in [-1.0, 1.0] for sherpa-onnx ASR & Silero VAD.
 */
object AudioDecoder {
    const val TARGET_SAMPLE_RATE = 16_000

    fun decodeTo16kMonoFloat(file: File): FloatArray {
        val wav = runCatching { tryDecodeWav(file) }.getOrNull()
        if (wav != null) return wav
        return decodeViaMediaCodec(file)
    }

    fun pcm16LeBytesTo16kFloat(bytes: ByteArray, sampleRate: Int): FloatArray {
        val count = bytes.size / 2
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val mono = FloatArray(count) { i -> bb.getShort(i * 2) / 32768f }
        return resampleLinear(mono, sampleRate, TARGET_SAMPLE_RATE)
    }

    fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || srcRate == dstRate) return input
        val outLen = ((input.size.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        return FloatArray(outLen) { i ->
            val srcPos = i * ratio
            val idx = srcPos.toInt()
            val frac = (srcPos - idx).toFloat()
            val a = input[min(idx, input.lastIndex)]
            val b = input[min(idx + 1, input.lastIndex)]
            a + (b - a) * frac
        }
    }

    private fun tryDecodeWav(file: File): FloatArray? {
        val bytes = file.readBytes()
        if (bytes.size < 44) return null
        if (String(bytes, 0, 4) != "RIFF" || String(bytes, 8, 4) != "WAVE") return null

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var audioFormat = 1
        var channels = 1
        var sampleRate = 16_000
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4)
            val chunkSize = bb.getInt(pos + 4)
            val payloadStart = pos + 8
            if (chunkId == "fmt " && chunkSize >= 16 && payloadStart + 16 <= bytes.size) {
                audioFormat = bb.getShort(payloadStart).toInt() and 0xFFFF
                channels = bb.getShort(payloadStart + 2).toInt() and 0xFFFF
                sampleRate = bb.getInt(payloadStart + 4)
                bitsPerSample = bb.getShort(payloadStart + 14).toInt() and 0xFFFF
            } else if (chunkId == "data") {
                dataOffset = payloadStart
                dataSize = min(chunkSize, bytes.size - payloadStart)
                break
            }
            pos = payloadStart + chunkSize + (chunkSize and 1)
        }

        if (dataOffset < 0 || channels <= 0 || sampleRate <= 0) return null
        if (audioFormat != 1 && audioFormat != 3) return null

        val bytesPerSample = bitsPerSample / 8
        if (bytesPerSample <= 0) return null
        val frameSize = bytesPerSample * channels
        val numFrames = dataSize / frameSize
        val mono = FloatArray(numFrames)

        for (frame in 0 until numFrames) {
            var sum = 0f
            val base = dataOffset + frame * frameSize
            for (ch in 0 until channels) {
                val off = base + ch * bytesPerSample
                val sample = when {
                    audioFormat == 3 && bitsPerSample == 32 -> bb.getFloat(off)
                    audioFormat == 1 && bitsPerSample == 16 -> bb.getShort(off) / 32768f
                    audioFormat == 1 && bitsPerSample == 8 -> ((bytes[off].toInt() and 0xFF) - 128) / 128f
                    else -> 0f
                }
                sum += sample
            }
            mono[frame] = sum / channels
        }
        return resampleLinear(mono, sampleRate, TARGET_SAMPLE_RATE)
    }

    private fun decodeViaMediaCodec(file: File): FloatArray {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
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
            error("No audio track found in file")
        }

        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmChunks = ArrayList<ShortArray>()
        var totalSamples = 0
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val read = extractor.readSampleData(inBuf, 0)
                        if (read < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortCount = info.size / 2
                            val arr = ShortArray(shortCount)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(arr)
                            pcmChunks.add(arr)
                            totalSamples += shortCount
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { extractor.release() }
        }

        val ch = channels.coerceAtLeast(1)
        val numFrames = totalSamples / ch
        val mono = FloatArray(numFrames)
        var frameIdx = 0
        var chIdx = 0
        var accum = 0f
        for (chunk in pcmChunks) {
            for (s in chunk) {
                accum += s / 32768f
                chIdx++
                if (chIdx == ch) {
                    if (frameIdx < numFrames) mono[frameIdx++] = accum / ch
                    accum = 0f
                    chIdx = 0
                }
            }
        }
        return resampleLinear(mono, sampleRate, TARGET_SAMPLE_RATE)
    }
}
