package com.example.radioapplication

import RecordingEntity
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.radioapplication.databinding.ActivityRecordingBinding
import com.google.android.material.button.MaterialButton
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class RecordingActivity : BaseActivity() {

    private lateinit var binding: ActivityRecordingBinding
    private lateinit var tvMeta: TextView
    private lateinit var tvSmallTimer: TextView
    private lateinit var tvBigTimer: TextView
    private lateinit var tvTranscript: TextView

    private var audioRecord: AudioRecord? = null
    private var writerThread: Thread? = null
    private val isRecording = AtomicBoolean(false)

    private var startUptimeMs: Long = 0L
    private var timerThread: Thread? = null

    private var pcmFile: File? = null
    private var outFile: File? = null

    @Volatile private var totalBytesWritten: Long = 0L

    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizerIntent: Intent? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val finalTranscript = StringBuilder()
    private var partialTranscript: String = ""

    private val requestMic = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording() else tvMeta.text = "Microphone permission denied"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityRecordingBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        binding.btnBack.setOnClickListener { finish() }

        tvMeta = findViewById(R.id.tvMeta)
        tvSmallTimer = findViewById(R.id.tvSmallTimer)
        tvBigTimer = findViewById(R.id.tvBigTimer)
        tvTranscript = findViewById(R.id.tvTranscriptHint)

        findViewById<MaterialButton>(R.id.btnStop).setOnClickListener {
            binding.btnChat1.visibility = View.VISIBLE
            binding.btnChat.visibility = View.GONE
            binding.pillTimer.visibility = View.GONE

            stopRecording()

            val intent = Intent(this, AudioDataActivity::class.java).apply {
                putExtra("audio_path", outFile?.absolutePath ?: "")
                putExtra("transcript_text", finalTranscript.toString().trim())
            }
            startActivity(intent)
        }

        binding.clTranscript.setOnClickListener {
            startActivity(Intent(this, AudioDataActivity::class.java))
        }

        findViewById<MaterialButton>(R.id.btnChat).setOnClickListener {
        }

        ensureMicPermissionAndStart()
    }

    private fun ensureMicPermissionAndStart() {
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) startRecording() else requestMic.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun insertRecordingToRoom(wavFile: File, transcript: String) {
        val dao = AppDatabase.get(this).recordingDao()
        CoroutineScope(Dispatchers.IO).launch {
            dao.insert(
                RecordingEntity(
                    filePath = wavFile.absolutePath,
                    fileName = wavFile.name,
                    createdAt = System.currentTimeMillis(),
                    transcript = transcript
                )
            )
        }
    }

    private fun startRecording() {
        if (isRecording.get()) return

        finalTranscript.clear()
        partialTranscript = ""
        tvTranscript.text = ""

        val sampleRate = 16000
        totalBytesWritten = 0L
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT

        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        if (minBuffer == AudioRecord.ERROR || minBuffer == AudioRecord.ERROR_BAD_VALUE) {
            tvMeta.text = "AudioRecord init failed: bad buffer size"
            return
        }

        audioRecord = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            channelConfig,
            audioFormat,
            minBuffer * 2
        )

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            tvMeta.text = "AudioRecord not initialized"
            audioRecord?.release()
            audioRecord = null
            return
        }

        val dir = File(filesDir, "recordings").apply { mkdirs() }

        val ts = System.currentTimeMillis()
        pcmFile = File(dir, "rec_$ts.pcm")
        outFile = File(dir, "rec_$ts.wav")

        tvMeta.text =
            "Recording started\n" +
                    "SampleRate: $sampleRate Hz\n" +
                    "Channel: MONO\n" +
                    "Format: PCM_16BIT\n" +
                    "File: ${outFile!!.absolutePath}"

        isRecording.set(true)
        audioRecord?.startRecording()

        writerThread = Thread {
            val localPcm = pcmFile ?: return@Thread
            FileOutputStream(localPcm).use { fos ->
                val buffer = ByteArray(minBuffer)
                while (isRecording.get()) {
                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                    if (read > 0) {
                        fos.write(buffer, 0, read)
                        totalBytesWritten += read
                    }
                }
            }
        }.apply { start() }

        startTimer()
        startLiveTranscription()
    }

    private fun stopRecording() {
        if (!isRecording.getAndSet(false)) return

        try { audioRecord?.stop() } catch (_: Exception) {}
        stopLiveTranscription()
        audioRecord?.release()
        audioRecord = null

        try { writerThread?.join() } catch (_: Exception) {}
        writerThread = null

        val pcm = pcmFile
        val wav = outFile

        if (pcm != null && wav != null && pcm.exists() && pcm.length() > 0) {
            try {
                writeWavFile(
                    pcmFile = pcm,
                    wavFile = wav,
                    sampleRate = 16000,
                    channels = 1,
                    bitsPerSample = 16
                )
            } catch (_: Exception) { }
            try { pcm.delete() } catch (_: Exception) { }
        }

        stopTimer()

        val wavSize = wav?.length() ?: 0L
        tvMeta.text = "Stopped\nSaved: ${wav?.absolutePath ?: "-"}\nSize: $wavSize"

        tvTranscript.text =
            if (finalTranscript.isBlank() && partialTranscript.isBlank()) "No transcript available"
            else buildString {
                append(finalTranscript)
                if (partialTranscript.isNotBlank()) append(partialTranscript)
            }

        if (wav != null && wav.exists() && wav.length() > 44) {
            insertRecordingToRoom(wav, finalTranscript.toString().trim())
        }
    }

    private fun startTimer() {
        startUptimeMs = SystemClock.elapsedRealtime()

        timerThread = Thread {
            while (isRecording.get()) {
                val elapsed = SystemClock.elapsedRealtime() - startUptimeMs
                val totalSeconds = (elapsed / 1000).toInt()
                val mm = totalSeconds / 60
                val ss = totalSeconds % 60
                val text = String.format("%d:%02d", mm, ss)

                runOnUiThread {
                    tvSmallTimer.text = text
                    tvBigTimer.text = text
                }

                Thread.sleep(1000)
            }
        }.apply { start() }
    }

    private fun stopTimer() {
        try { timerThread?.join(300) } catch (_: Exception) {}
        timerThread = null
    }

    private fun startLiveTranscription() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvTranscript.text = "Speech recognition not available"
            return
        }

        speechRecognizer?.destroy()
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)

        recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }

        speechRecognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                if (isRecording.get()) {
                    mainHandler.postDelayed({
                        speechRecognizer?.startListening(recognizerIntent)
                    }, 500)
                }
            }

            override fun onResults(results: Bundle?) {
                val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = texts?.firstOrNull().orEmpty()

                if (best.isNotBlank()) {
                    finalTranscript.append(best).append("\n")
                    tvTranscript.text = finalTranscript.toString()
                }

                if (isRecording.get()) {
                    mainHandler.postDelayed({
                        speechRecognizer?.startListening(recognizerIntent)
                    }, 200)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val texts = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                partialTranscript = texts?.firstOrNull().orEmpty()

                tvTranscript.text = buildString {
                    append(finalTranscript)
                    append(partialTranscript)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        speechRecognizer?.startListening(recognizerIntent)
    }

    private fun stopLiveTranscription() {
        try {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) { }
        speechRecognizer = null
    }

    private fun writeWavFile(
        pcmFile: File,
        wavFile: File,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int
    ) {
        val pcmData = pcmFile.readBytes()
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize

        FileOutputStream(wavFile).use { out ->

            out.write(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()))
            out.write(intToLittleEndian(chunkSize))
            out.write(byteArrayOf('W'.code.toByte(), 'A'.code.toByte(), 'V'.code.toByte(), 'E'.code.toByte()))

            out.write(byteArrayOf('f'.code.toByte(), 'm'.code.toByte(), 't'.code.toByte(), ' '.code.toByte()))
            out.write(intToLittleEndian(16))
            out.write(shortToLittleEndian(1))
            out.write(shortToLittleEndian(channels.toShort()))
            out.write(intToLittleEndian(sampleRate))
            out.write(intToLittleEndian(byteRate))
            out.write(shortToLittleEndian(blockAlign))
            out.write(shortToLittleEndian(bitsPerSample.toShort()))

            out.write(byteArrayOf('d'.code.toByte(), 'a'.code.toByte(), 't'.code.toByte(), 'a'.code.toByte()))
            out.write(intToLittleEndian(dataSize))
            out.write(pcmData)
        }
    }

    private fun intToLittleEndian(value: Int): ByteArray =
        byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte()
        )

    private fun shortToLittleEndian(value: Short): ByteArray =
        byteArrayOf(
            (value.toInt() and 0xFF).toByte(),
            ((value.toInt() shr 8) and 0xFF).toByte()
        )

    override fun onDestroy() {
        stopRecording()
        stopLiveTranscription()
        super.onDestroy()
    }
}