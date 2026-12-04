package com.example.wave

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

enum class SoundType(val label: String) {
    // SILENCE("Silence"),
    HUM("Hum / 60Hz"),
    VOICE_TONAL("Tonal / Voice"),
    IMPACT("Impact / Transient"),
    AMBIENT("Ambient")
}

data class WaveFrame(
    val timestampMs: Long,
    val dbFs: Float,
    val dominantHz: Float,
    val typeScores: Map<SoundType, Float>,
    val primaryType: SoundType,
    val wittyNote: String? = null
)

class WaveAudioAnalyzer(
    private val sampleRate: Int = 48000,
    private val fftSize: Int = 4096,
    private val hopSize: Int = 4096 //1024을 4096으로..
) {
    private var job: Job? = null
    private var audioRecord: AudioRecord? = null

    private val hannWindow = FloatArray(fftSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))).toFloat()
    }
    private val ringBuffer = FloatArray(fftSize)
    private var writePos = 0
    private var samplesSinceHop = 0
    private var prevDbFs = -80f

    @SuppressLint("MissingPermission")
    fun start(
        scope: CoroutineScope,
        onError: (String) -> Unit = {},
        onFrame: (WaveFrame) -> Unit
    ) {
        if (job?.isActive == true) return

        job = scope.launch(Dispatchers.Default) {
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            )
            if (minBuf <= 0) {
                withContext(Dispatchers.Main) {
                    onError("오디오 버퍼 크기 조회 실패(minBuf=$minBuf, rate=$sampleRate)")
                }
                return@launch
            }

            val bufferSize = max(minBuf, fftSize * 4)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT,
                bufferSize
            )

            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                withContext(Dispatchers.Main) {
                    onError("AudioRecord 초기화 실패(단말 마이크/포맷 확인 필요)")
                }
                return@launch
            }

            audioRecord = recorder
            try {
                recorder.startRecording()
            } catch (e: Exception) {
                recorder.release()
                audioRecord = null
                withContext(Dispatchers.Main) {
                    onError("녹음 시작 실패: ${e.message}")
                }
                return@launch
            }

            val readBuf = FloatArray(hopSize)

            try {
                while (isActive && recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    val readCount = recorder.read(readBuf, 0, readBuf.size, AudioRecord.READ_BLOCKING)
                    if (readCount > 0) {
                        pushSamples(readBuf, readCount) { frame ->
                            launch(Dispatchers.Main) {
                                if (isActive) onFrame(frame)
                            }
                        }
                    } else if (readCount < 0) {
                        withContext(Dispatchers.Main) {
                            onError("오디오 읽기 오류 코드: $readCount")
                        }
                        break
                    }
                }
            } finally {
                try {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                } catch (_: Exception) {
                }
                recorder.release()
                if (audioRecord === recorder) {
                    audioRecord = null
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        audioRecord?.run {
            try {
                if (recordingState == AudioRecord.RECORDSTATE_RECORDING) stop()
            } catch (_: Exception) {
            }
            release()
        }
        audioRecord = null
    }

    private fun pushSamples(input: FloatArray, count: Int, onFrame: (WaveFrame) -> Unit) {
        for (i in 0 until count) {
            ringBuffer[writePos] = input[i]
            writePos = (writePos + 1) % fftSize
            samplesSinceHop++

            if (samplesSinceHop >= hopSize) {
                samplesSinceHop = 0
                onFrame(analyzeCurrentWindow())
            }
        }
    }

    private fun analyzeCurrentWindow(): WaveFrame {
        val real = FloatArray(fftSize)
        val imag = FloatArray(fftSize)

        var sumSq = 0.0
        for (i in 0 until fftSize) {
            val idx = (writePos + i) % fftSize
            val s = ringBuffer[idx]
            sumSq += s * s
            real[i] = s * hannWindow[i]
        }

        val rms = sqrt(sumSq / fftSize)
        val dbFs = if (rms > 1e-7) (20.0 * log10(rms)).toFloat().coerceIn(-90f, 0f) else -90f
        val deltaDb = dbFs - prevDbFs
        prevDbFs = dbFs

        fft(real, imag)

        val binHz = sampleRate.toFloat() / fftSize
        val halfBins = fftSize / 2
        val mag = FloatArray(halfBins) { bin ->
            hypot(real[bin].toDouble(), imag[bin].toDouble()).toFloat()
        }

        var maxMag = 0f
        var maxBin = 1
        for (bin in 1 until halfBins) {
            if (mag[bin] > maxMag) {
                maxMag = mag[bin]
                maxBin = bin
            }
        }
        val dominantHz = maxBin * binHz

        fun bandEnergy(lowHz: Float, highHz: Float): Float {
            val start = max(1, (lowHz / binHz).toInt())
            val end = minOf(halfBins - 1, (highHz / binHz).toInt())
            var acc = 0f
            for (b in start..end) acc += mag[b] * mag[b]
            return acc
        }

        val totalE = max(1e-9f, bandEnergy(20f, 20000f))
        val humE = bandEnergy(55f, 65f) + bandEnergy(115f, 125f) + bandEnergy(175f, 185f)
        val tonalE = bandEnergy(120f, 3500f)
        val highE = bandEnergy(3500f, 18000f)

        val humRatio = (humE / totalE).coerceIn(0f, 1f)
        val tonalRatio = (tonalE / totalE).coerceIn(0f, 1f)
        val highRatio = (highE / totalE).coerceIn(0f, 1f)

        // val silenceScore = if (dbFs < -52f) 1f else ((-35f - dbFs) / 17f).coerceIn(0f, 1f)
        val humScore = /*if (silenceScore > 0.8f) 0f else*/ (humRatio * 4.5f).coerceIn(0f, 1f)
        val impactScore = if (deltaDb > 7f && highRatio > 0.15f) (deltaDb / 18f).coerceIn(0f, 1f) else 0f
        val tonalScore = /*if (silenceScore > 0.8f) 0f else*/ (tonalRatio * (1f - humScore * 0.6f)).coerceIn(0f, 1f)
        val ambientScore = /*if (silenceScore > 0.8f) 0f else*/ max(0.15f, 1f - max(humScore, tonalScore))

        val scores = mapOf(
        //    SoundType.SILENCE to silenceScore,
            SoundType.HUM to humScore,
            SoundType.IMPACT to impactScore,
            SoundType.VOICE_TONAL to tonalScore,
            SoundType.AMBIENT to ambientScore
        )

        val primaryType = scores.maxByOrNull { it.value }?.key ?: SoundType.AMBIENT
        val wittyNote = when {
            primaryType == SoundType.HUM && humScore > 0.55f -> "60Hz 윙~ 주변 전기/전원이 인사하는 중"
            primaryType == SoundType.IMPACT -> "탁! 방금 뭔가가 훅 치고 지나감"
            dbFs > -18f -> "오 꽤 큰 신호 입력! 웨이브 출렁임 주의"
            else -> null
        }

        return WaveFrame(
            timestampMs = System.currentTimeMillis(),
            dbFs = dbFs,
            dominantHz = dominantHz,
            typeScores = scores,
            primaryType = primaryType,
            wittyNote = wittyNote
        )
    }

    private fun fft(real: FloatArray, imag: FloatArray) {
        val n = real.size
        var j = 0
        for (i in 0 until n) {
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
            var m = n shr 1
            while (m >= 1 && j >= m) {
                j -= m
                m = m shr 1
            }
            j += m
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val ang = -2.0 * PI / len
            val wLenR = cos(ang)
            val wLenI = sin(ang)
            var i = 0
            while (i < n) {
                var wR = 1.0
                var wI = 0.0
                for (k in 0 until half) {
                    val uR = real[i + k].toDouble()
                    val uI = imag[i + k].toDouble()
                    val vR = real[i + k + half].toDouble() * wR - imag[i + k + half].toDouble() * wI
                    val vI = real[i + k + half].toDouble() * wI + imag[i + k + half].toDouble() * wR
                    real[i + k] = (uR + vR).toFloat()
                    imag[i + k] = (uI + vI).toFloat()
                    real[i + k + half] = (uR - vR).toFloat()
                    imag[i + k + half] = (uI - vI).toFloat()
                    val nextWR = wR * wLenR - wI * wLenI
                    wI = wR * wLenI + wI * wLenR
                    wR = nextWR
                }
                i += len
            }
            len = len shl 1
        }
    }
}