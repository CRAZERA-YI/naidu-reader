package com.lingoreader.app.tts

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class DecodedMonoAudio(
    val samples: FloatArray,
    val sampleRate: Int
) {
    val durationSec: Float
        get() = if (sampleRate > 0) samples.size.toFloat() / sampleRate.toFloat() else 0f
}

data class AcousticVoiceAnalysis(
    val embedding256: FloatArray,
    val pitchHz: Float,
    val pitchMultiplier: Float,
    val recommendedKokoroSid: Int
)

/**
 * Real-time 24kHz/16kHz 16-bit PCM microphone recorder with live waveform bars for Voice Cloning Studio.
 */
class MicVoiceRecorder(private val scope: CoroutineScope) {

    private var recordJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private val pcmBuffer = ArrayList<Short>(24000 * 20)
    private var activeSampleRate = 24000

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _elapsedSec = MutableStateFlow(0f)
    val elapsedSec: StateFlow<Float> = _elapsedSec.asStateFlow()

    private val _waveformBars = MutableStateFlow(List(28) { 0.08f })
    val waveformBars: StateFlow<List<Float>> = _waveformBars.asStateFlow()

    @SuppressLint("MissingPermission")
    fun startRecording(): Boolean {
        if (_isRecording.value) return true
        val candidateRates = intArrayOf(24000, 16000, 44100)
        var created: AudioRecord? = null
        var chosenRate = 24000
        var minBufBytes = 4096

        for (rate in candidateRates) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue
            val rec = runCatching {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf * 2, rate)
                )
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                created = rec
                chosenRate = rate
                minBufBytes = minBuf
                break
            } else {
                rec?.release()
            }
        }

        val recorder = created ?: return false
        audioRecord = recorder
        activeSampleRate = chosenRate
        synchronized(pcmBuffer) { pcmBuffer.clear() }
        _elapsedSec.value = 0f
        _isRecording.value = true

        recordJob = scope.launch(Dispatchers.IO) {
            val readShorts = ShortArray(max(1024, minBufBytes / 2))
            val rollingBars = ArrayDeque<Float>(28).apply { repeat(28) { addLast(0.08f) } }
            val startMs = System.currentTimeMillis()
            try {
                recorder.startRecording()
                while (isActive && _isRecording.value) {
                    val read = recorder.read(readShorts, 0, readShorts.size)
                    if (read > 0) {
                        var sumSq = 0.0
                        synchronized(pcmBuffer) {
                            for (i in 0 until read) {
                                val s = readShorts[i]
                                pcmBuffer.add(s)
                                val norm = s / 32768.0
                                sumSq += norm * norm
                            }
                        }
                        val rms = sqrt(sumSq / read).toFloat()
                        val level = (rms * 4.2f).coerceIn(0.06f, 1.0f)
                        if (rollingBars.size >= 28) rollingBars.removeFirst()
                        rollingBars.addLast(level)
                        _waveformBars.value = rollingBars.toList()
                        _elapsedSec.value = (System.currentTimeMillis() - startMs) / 1000f

                        if (_elapsedSec.value >= 30f) {
                            _isRecording.value = false
                            break
                        }
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                audioRecord = null
                _isRecording.value = false
            }
        }
        return true
    }

    suspend fun stopAndCollect(): DecodedMonoAudio? = withContext(Dispatchers.IO) {
        _isRecording.value = false
        recordJob?.join()
        recordJob = null
        val floats: FloatArray
        synchronized(pcmBuffer) {
            if (pcmBuffer.size < activeSampleRate / 2) return@withContext null
            floats = FloatArray(pcmBuffer.size) { idx ->
                (pcmBuffer[idx] / 32768f).coerceIn(-1f, 1f)
            }
            pcmBuffer.clear()
        }
        val resampled = if (activeSampleRate != VoiceAudioUtils.TARGET_SAMPLE_RATE) {
            VoiceAudioUtils.resampleLinear(floats, activeSampleRate, VoiceAudioUtils.TARGET_SAMPLE_RATE)
        } else {
            floats
        }
        VoiceAudioUtils.trimSilenceAndNormalize(DecodedMonoAudio(samples = resampled, sampleRate = VoiceAudioUtils.TARGET_SAMPLE_RATE))
    }

    fun cancel() {
        _isRecording.value = false
        recordJob?.cancel()
        recordJob = null
        synchronized(pcmBuffer) { pcmBuffer.clear() }
    }
}

object VoiceAudioUtils {

    const val TARGET_SAMPLE_RATE = 24000
    private const val EMBEDDING_DIM = 256

    fun trimSilenceAndNormalize(audio: DecodedMonoAudio): DecodedMonoAudio {
        val src = audio.samples
        if (src.isEmpty()) return audio
        val sr = audio.sampleRate.coerceAtLeast(8000)

        val window = (sr * 0.02f).toInt().coerceAtLeast(64)
        val silenceThresh = 0.014f
        var startIdx = 0
        while (startIdx + window < src.size) {
            if (rmsRange(src, startIdx, startIdx + window) > silenceThresh) break
            startIdx += window / 2
        }
        var endIdx = src.size
        while (endIdx - window > startIdx) {
            if (rmsRange(src, endIdx - window, endIdx) > silenceThresh) break
            endIdx -= window / 2
        }

        val pad = (sr * 0.08f).toInt()
        val finalStart = (startIdx - pad).coerceAtLeast(0)
        val maxSamples = sr * 16
        val finalEnd = min((endIdx + pad).coerceAtMost(src.size), finalStart + maxSamples)

        val sliced = if (finalEnd - finalStart >= sr / 2) {
            src.copyOfRange(finalStart, finalEnd)
        } else {
            src.copyOfRange(0, min(src.size, maxSamples))
        }

        var mean = 0.0
        for (v in sliced) mean += v
        mean /= sliced.size.coerceAtLeast(1)

        var peak = 0.001f
        for (i in sliced.indices) {
            val centered = (sliced[i] - mean).toFloat()
            sliced[i] = centered
            val a = abs(centered)
            if (a > peak) peak = a
        }
        val gain = (0.92f / peak).coerceIn(0.25f, 8.0f)
        for (i in sliced.indices) {
            sliced[i] = (sliced[i] * gain).coerceIn(-1f, 1f)
        }
        return DecodedMonoAudio(sliced, sr)
    }

    suspend fun decodeAudioUri(context: Context, uri: Uri): DecodedMonoAudio = withContext(Dispatchers.IO) {
        val tempIn = File(context.cacheDir, "import_voice_${System.currentTimeMillis()}.tmp")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempIn).use { out -> input.copyTo(out) }
            } ?: throw IllegalStateException("无法读取所选音频文件")

            val head = ByteArray(12)
            FileInputStream(tempIn).use { it.read(head) }
            if (head[0] == 'R'.code.toByte() && head[1] == 'I'.code.toByte() &&
                head[2] == 'F'.code.toByte() && head[3] == 'F'.code.toByte()
            ) {
                readWavFile(tempIn)?.let { wav ->
                    val resampled = if (wav.sampleRate != TARGET_SAMPLE_RATE) {
                        resampleLinear(wav.samples, wav.sampleRate, TARGET_SAMPLE_RATE)
                    } else {
                        wav.samples
                    }
                    return@withContext trimSilenceAndNormalize(DecodedMonoAudio(resampled, TARGET_SAMPLE_RATE))
                }
            }

            val decoded = decodeWithMediaCodec(tempIn)
            val resampled = if (decoded.sampleRate != TARGET_SAMPLE_RATE) {
                resampleLinear(decoded.samples, decoded.sampleRate, TARGET_SAMPLE_RATE)
            } else {
                decoded.samples
            }
            trimSilenceAndNormalize(DecodedMonoAudio(resampled, TARGET_SAMPLE_RATE))
        } finally {
            tempIn.delete()
        }
    }

    private fun decodeWithMediaCodec(file: File): DecodedMonoAudio {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        require(trackIndex >= 0 && format != null) { "未在文件中检测到有效音轨" }
        extractor.selectTrack(trackIndex)

        val mime = format.getString(MediaFormat.KEY_MIME)!!
        var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else 24000
        var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else 1

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmOut = ByteArrayOutputStream(sampleRate * 2 * 15)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        val maxMonoBytes = sampleRate * 2 * 24

        try {
            while (!outputDone && pcmOut.size() < maxMonoBytes * channels) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val pts = extractor.sampleTime
                            codec.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val chunk = ByteArray(info.size)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { extractor.release() }
        }

        val rawBytes = pcmOut.toByteArray()
        require(rawBytes.size >= 1024) { "音频过短或解码失败" }
        val shortCount = rawBytes.size / 2
        val frameCount = shortCount / channels.coerceAtLeast(1)
        val bb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
        val mono = FloatArray(frameCount)
        for (f in 0 until frameCount) {
            var sum = 0f
            for (c in 0 until channels) {
                sum += bb.short / 32768f
            }
            mono[f] = (sum / channels).coerceIn(-1f, 1f)
        }
        return DecodedMonoAudio(mono, sampleRate)
    }

    fun analyzeVoiceAndBuildEmbedding(audio: DecodedMonoAudio): AcousticVoiceAnalysis {
        val samples = audio.samples
        val sr = audio.sampleRate.coerceAtLeast(8000)

        val frameSize = (sr * 0.032f).toInt().coerceAtLeast(256)
        val hop = frameSize / 2
        val minLag = (sr / 360).coerceAtLeast(16)
        val maxLag = (sr / 75).coerceAtLeast(minLag + 16)
        val f0List = ArrayList<Float>()

        var pos = 0
        while (pos + frameSize < samples.size && f0List.size < 120) {
            val energy = rmsRange(samples, pos, pos + frameSize)
            if (energy > 0.035f) {
                var bestLag = -1
                var bestCorr = 0f
                var zeroLagEnergy = 0f
                for (i in 0 until frameSize) {
                    val v = samples[pos + i]
                    zeroLagEnergy += v * v
                }
                if (zeroLagEnergy > 1e-5f) {
                    for (lag in minLag..min(maxLag, frameSize - 16)) {
                        var corr = 0f
                        val limit = frameSize - lag
                        var i = 0
                        while (i < limit) {
                            corr += samples[pos + i] * samples[pos + i + lag]
                            i += 2
                        }
                        val normCorr = (corr * 2f) / zeroLagEnergy
                        if (normCorr > bestCorr) {
                            bestCorr = normCorr
                            bestLag = lag
                        }
                    }
                    if (bestLag > 0 && bestCorr > 0.32f) {
                        f0List.add(sr.toFloat() / bestLag.toFloat())
                    }
                }
            }
            pos += hop
        }

        f0List.sort()
        val medianPitchHz = if (f0List.isNotEmpty()) f0List[f0List.size / 2] else 168f
        val pitchMult = (medianPitchHz / 168f).coerceIn(0.78f, 1.26f)

        val vec = FloatArray(EMBEDDING_DIM)
        val analysisFrames = min(48, (samples.size / frameSize).coerceAtLeast(1))
        val step = max(1, (samples.size - frameSize) / analysisFrames.coerceAtLeast(1))
        val windowWeights = FloatArray(256) { n ->
            (0.54 - 0.46 * cos(2.0 * PI * n / 255.0)).toFloat()
        }

        var validFrames = 0
        for (fIdx in 0 until analysisFrames) {
            val base = (fIdx * step).coerceAtMost((samples.size - 256).coerceAtLeast(0))
            if (base + 256 > samples.size) break
            if (rmsRange(samples, base, base + 256) < 0.02f) continue
            validFrames++
            for (k in 0 until 128) {
                val omega = (2.0 * PI * (k + 1) / 256.0)
                var re = 0.0
                var im = 0.0
                var n = 0
                while (n < 256) {
                    val s = samples[base + n] * windowWeights[n]
                    val ang = omega * n
                    re += s * cos(ang)
                    im -= s * sin(ang)
                    n += 2
                }
                val mag = sqrt(re * re + im * im).toFloat()
                vec[k] += ln(1f + mag * 4f)
                vec[128 + k] += (re.toFloat() * 0.05f)
            }
        }

        val denom = validFrames.coerceAtLeast(1).toFloat()
        var l2 = 0f
        for (i in 0 until EMBEDDING_DIM) {
            vec[i] /= denom
            l2 += vec[i] * vec[i]
        }
        val norm = sqrt(l2).coerceAtLeast(1e-5f)
        for (i in 0 until EMBEDDING_DIM) {
            vec[i] = (vec[i] / norm) * 2.5f
        }
        vec[254] = medianPitchHz / 200f
        vec[255] = pitchMult

        val kokoroSid = when {
            medianPitchHz >= 172f -> 0 // 晓晓 (温婉女声)
            medianPitchHz >= 132f -> 1 // 云希 (清朗男声)
            else -> 2                  // 云健 (浑厚低沉男声)
        }

        return AcousticVoiceAnalysis(
            embedding256 = vec,
            pitchHz = medianPitchHz,
            pitchMultiplier = pitchMult,
            recommendedKokoroSid = kokoroSid
        )
    }

    fun writeFloatEmbeddingBin(file: File, vector: FloatArray) {
        file.parentFile?.mkdirs()
        val bb = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vector) bb.putFloat(v)
        FileOutputStream(file).use { it.write(bb.array()) }
    }

    fun readFloatEmbeddingBin(file: File): FloatArray? {
        if (!file.exists() || file.length() < 16L) return null
        val bytes = file.readBytes()
        val count = (bytes.size / 4).coerceAtMost(1024)
        val bb = ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(count) { bb.float }
    }

    fun writeWavFile(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        val pcmBytes = ByteArray(samples.size * 2)
        val pcmBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val clamped = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            pcmBuf.putShort(clamped)
        }
        writeWavBytes(file, pcmBytes, sampleRate, channels = 1)
    }

    private fun writeWavBytes(file: File, pcmBytes: ByteArray, sampleRate: Int, channels: Int) {
        val byteRate = sampleRate * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmBytes.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmBytes.size)
        }
        FileOutputStream(file).use { out ->
            out.write(header.array())
            out.write(pcmBytes)
        }
    }

    fun readWavFile(file: File): DecodedMonoAudio? {
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size < 44) return null
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val riff = String(bytes, 0, 4, Charsets.US_ASCII)
            val wave = String(bytes, 8, 4, Charsets.US_ASCII)
            if (riff != "RIFF" || wave != "WAVE") return null

            var channels = 1
            var sampleRate = 24000
            var bitsPerSample = 16
            var audioFmt = 1
            var dataOffset = -1
            var dataSize = 0

            var offset = 12
            while (offset + 8 <= bytes.size) {
                val chunkId = String(bytes, offset, 4, Charsets.US_ASCII)
                val chunkSize = bb.getInt(offset + 4)
                if (chunkSize < 0) break
                if (chunkId == "fmt " && offset + 24 <= bytes.size) {
                    audioFmt = bb.getShort(offset + 8).toInt() and 0xFFFF
                    channels = bb.getShort(offset + 10).toInt().coerceAtLeast(1)
                    sampleRate = bb.getInt(offset + 12).coerceAtLeast(8000)
                    bitsPerSample = bb.getShort(offset + 22).toInt()
                } else if (chunkId == "data") {
                    dataOffset = offset + 8
                    dataSize = min(chunkSize, bytes.size - dataOffset)
                    break
                }
                offset += 8 + chunkSize + (chunkSize and 1)
            }
            if (dataOffset < 0 || dataSize <= 0) return null

            val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(2)
            val frameSize = bytesPerSample * channels
            val frames = dataSize / frameSize
            val mono = FloatArray(frames)
            for (f in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) {
                    val p = dataOffset + f * frameSize + c * bytesPerSample
                    val v = when {
                        audioFmt == 3 && bitsPerSample == 32 -> bb.getFloat(p)
                        bitsPerSample == 16 -> bb.getShort(p) / 32768f
                        bitsPerSample == 24 -> {
                            val b0 = bytes[p].toInt() and 0xFF
                            val b1 = bytes[p + 1].toInt() and 0xFF
                            val b2 = bytes[p + 2].toInt()
                            ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
                        }
                        bitsPerSample == 32 -> bb.getInt(p) / 2147483648f
                        else -> 0f
                    }
                    sum += v
                }
                mono[f] = (sum / channels).coerceIn(-1f, 1f)
            }
            DecodedMonoAudio(mono, sampleRate)
        }.getOrNull()
    }

    fun resampleLinear(src: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || src.isEmpty()) return src
        val ratio = fromRate.toDouble() / toRate.toDouble()
        val outLen = max(1, (src.size / ratio).toInt())
        val out = FloatArray(outLen)
        for (i in 0 until outLen) {
            val srcPos = i * ratio
            val idx = srcPos.toInt().coerceIn(0, src.lastIndex)
            val next = min(idx + 1, src.lastIndex)
            val frac = (srcPos - idx).toFloat()
            out[i] = src[idx] * (1f - frac) + src[next] * frac
        }
        return out
    }

    private fun rmsRange(arr: FloatArray, start: Int, end: Int): Float {
        val len = (end - start).coerceAtLeast(1)
        var sum = 0.0
        for (i in start until min(end, arr.size)) {
            val v = arr[i]
            sum += v * v
        }
        return sqrt(sum / len).toFloat()
    }
}
