package com.example.radioapplication

import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.enableEdgeToEdge
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.radioapplication.Adapter.RecordingsAdapter
import com.example.radioapplication.databinding.ActivityAudioDataBinding
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AudioDataActivity : BaseActivity() {

    private lateinit var binding: ActivityAudioDataBinding
    private lateinit var adapter: RecordingsAdapter

    private var mediaPlayer: MediaPlayer? = null
    private var currentFile: File? = null

    private val uiHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        binding = ActivityAudioDataBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        binding.btnClose.setOnClickListener { finish() }

        binding.rvRecordings.layoutManager = LinearLayoutManager(this)

        binding.btnPlayPause.setOnClickListener {
            val mp = mediaPlayer ?: return@setOnClickListener
            if (mp.isPlaying) {
                mp.pause()
                binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
            } else {
                mp.start()
                binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
            }
        }

        binding.btnStop.setOnClickListener { stopPlayer() }

        loadRecordings()

        intent.getStringExtra("audio_path")?.takeIf { it.isNotBlank() }?.let { path ->
            val f = File(path)
            Log.d("AudioDataActivity", "Intent audio_path=$path exists=${f.exists()} size=${f.length()}")
            if (f.exists() && f.isFile && f.length() > 44) { // > WAV header
                playFile(f)
            } else {
                uiHandler.postDelayed({
                    loadRecordings()
                    if (f.exists() && f.isFile && f.length() > 44) playFile(f)
                }, 600)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadRecordings()
    }

    private fun loadRecordings() {
        val dao = AppDatabase.get(this).recordingDao()

        CoroutineScope(Dispatchers.IO).launch {
            val rows = dao.getAll()

            withContext(Dispatchers.Main) {
                // If your adapter expects File list
                val files = rows.map { File(it.filePath) }.filter { it.exists() }

                adapter = RecordingsAdapter(files) { file -> playFile(file) }
                binding.rvRecordings.adapter = adapter

                binding.tvNowPlaying.text =
                    if (files.isEmpty()) "No recordings found" else "Select a recording to play"
            }
        }
    }

    private fun playFile(file: File) {
        stopPlayer()
        currentFile = file
        binding.tvNowPlaying.text = "Playing: ${file.name}"

        val mp = MediaPlayer()
        mediaPlayer = mp

        mp.setOnErrorListener { _, what, extra ->
            binding.tvNowPlaying.text = "Play error: $what / $extra"
            true
        }

        try {
            mp.setDataSource(file.absolutePath)
            mp.prepare()
            mp.start()
            binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)

            mp.setOnCompletionListener { stopPlayer() }
        } catch (e: Exception) {
            stopPlayer()
            binding.tvNowPlaying.text = "Failed to play: ${file.name}"
        }
    }

    private fun stopPlayer() {
        mediaPlayer?.run {
            try { stop() } catch (_: IllegalStateException) {}
            release()
        }
        mediaPlayer = null
        currentFile = null
        binding.btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
        binding.tvNowPlaying.text = "Select a recording to play"
    }

    override fun onStop() {
        stopPlayer()
        super.onStop()
    }

    override fun onDestroy() {
        stopPlayer()
        super.onDestroy()
    }
}