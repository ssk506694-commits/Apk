package com.sohel.tubemagic

import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import com.sohel.tubemagic.databinding.ActivityMainBinding
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var player: ExoPlayer? = null
    private lateinit var adapter: VideoAdapter
    private var currentVideoUrl: String = ""
    private var currentSpeedIndex = 1
    private val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        initPlayer()
        initRecyclerView()
        initYoutubeDL()
        setupListeners()
    }

    private fun initPlayer() {
        player = ExoPlayer.Builder(this).build()
        binding.playerView.player = player
    }

    private fun initRecyclerView() {
        adapter = VideoAdapter(
            items = mutableListOf(),
            onPlayClick = { item ->
                currentVideoUrl = item.videoUrl
                extractAndPlay(item.videoUrl, item.title)
            },
            onDownloadClick = { item ->
                downloadVideo(item.videoUrl, item.title)
            }
        )
        binding.rvVideos.layoutManager = LinearLayoutManager(this)
        binding.rvVideos.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnSearch.setOnClickListener { handleSearchOrUrl() }
        binding.etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                handleSearchOrUrl()
                true
            } else false
        }

        binding.btnSpeed.setOnClickListener {
            currentSpeedIndex = (currentSpeedIndex + 1) % speeds.size
            val speed = speeds[currentSpeedIndex]
            player?.playbackParameters = PlaybackParameters(speed)
            binding.btnSpeed.text = "⚡ SPEED: ${speed}x"
        }

        binding.btnDownloadCurrent.setOnClickListener {
            if (currentVideoUrl.isNotEmpty()) {
                downloadVideo(currentVideoUrl, "Video")
            } else {
                Toast.makeText(this, "Play or select a video first", Toast.LENGTH_SHORT).show()
            }
        }

        binding.chipAll.setOnClickListener { searchYouTube("trending bangla hindi videos") }
        binding.chipMagic.setOnClickListener { searchYouTube("tarek magic ultajas") }
        binding.chipMusic.setOnClickListener { searchYouTube("hindi bengali hit songs") }
        binding.chipComedy.setOnClickListener { searchYouTube("funny comedy videos bangla") }
        binding.chipShorts.setOnClickListener { searchYouTube("viral trending shorts") }
    }

    private fun initYoutubeDL() {
        Thread {
            try {
                YoutubeDL.getInstance().init(this)
                FFmpeg.getInstance().init(this)
                runOnUiThread {
                    binding.tvStatus.text = "Ready! Updating yt-dlp engine..."
                }
                // Auto-update yt-dlp to prevent HTTP 400 / Sign-in errors
                try {
                    YoutubeDL.getInstance().updateYoutubeDL(this)
                } catch (_: Exception) { }

                runOnUiThread {
                    binding.tvStatus.text = "TubeMagic Ready! Loading feed..."
                }
                searchYouTube("tarek magic ultajas")
            } catch (e: Exception) {
                runOnUiThread {
                    binding.tvStatus.text = "Init Error: ${e.message}"
                }
            }
        }.start()
    }

    private fun handleSearchOrUrl() {
        val query = binding.etSearch.text.toString().trim()
        if (query.isEmpty()) return

        if (query.startsWith("http://") || query.startsWith("https://")) {
            currentVideoUrl = query
            extractAndPlay(query, "Direct Link")
        } else {
            searchYouTube(query)
        }
    }

    private fun searchYouTube(query: String) {
        binding.tvStatus.text = "Searching: $query ..."
        binding.progressBar.visibility = View.VISIBLE
        binding.progressBar.isIndeterminate = true

        Thread {
            try {
                val request = YoutubeDLRequest("ytsearch12:$query")
                request.addOption("--flat-playlist")
                request.addOption("-j")
                request.addOption("--no-warnings")

                val response = YoutubeDL.getInstance().execute(request)
                val out = response.out ?: ""
                val results = mutableListOf<VideoItem>()

                for (line in out.split("\n")) {
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("{")) continue
                    try {
                        val obj = JSONObject(trimmed)
                        val id = obj.optString("id", "")
                        if (id.isEmpty()) continue
                        val title = obj.optString("title", "Untitled")
                        val channel = obj.optString("channel", obj.optString("uploader", "YouTube"))
                        val durSec = obj.optInt("duration", 0)
                        val durText = if (durSec > 0) {
                            String.format("%02d:%02d", durSec / 60, durSec % 60)
                        } else "LIVE"
                        val thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                        val url = "https://www.youtube.com/watch?v=$id"
                        results.add(VideoItem(id, title, channel, durText, thumb, url))
                    } catch (_: Exception) { }
                }

                runOnUiThread {
                    binding.progressBar.isIndeterminate = false
                    binding.progressBar.visibility = View.GONE
                    adapter.updateData(results)
                    binding.tvStatus.text = if (results.isNotEmpty()) {
                        "Found ${results.size} videos for '$query'"
                    } else {
                        "No results found for '$query'"
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    binding.progressBar.isIndeterminate = false
                    binding.progressBar.visibility = View.GONE
                    binding.tvStatus.text = "Search error: ${e.message}"
                }
            }
        }.start()
    }

    private fun extractAndPlay(url: String, title: String) {
        binding.tvStatus.text = "Loading stream: $title..."
        binding.progressBar.visibility = View.VISIBLE
        binding.progressBar.isIndeterminate = true

        Thread {
            try {
                val request = YoutubeDLRequest(url)
                // Use android/tv client fallback to bypass YouTube HTTP 400 / sign-in block
                request.addOption("--extractor-args", "youtube:player_client=android,web")
                request.addOption("-f", "best[ext=mp4]/best")
                val streamInfo = YoutubeDL.getInstance().getInfo(request)
                val streamUrl = streamInfo.url

                runOnUiThread {
                    binding.progressBar.isIndeterminate = false
                    binding.progressBar.visibility = View.GONE
                    if (!streamUrl.isNullOrEmpty()) {
                        val mediaItem = MediaItem.fromUri(Uri.parse(streamUrl))
                        player?.setMediaItem(mediaItem)
                        player?.prepare()
                        player?.play()
                        binding.tvStatus.text = "Playing: ${streamInfo.title}"
                    } else {
                        binding.tvStatus.text = "Could not extract stream URL."
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    binding.progressBar.isIndeterminate = false
                    binding.progressBar.visibility = View.GONE
                    binding.tvStatus.text = "Play error: ${e.message}"
                }
            }
        }.start()
    }

    private fun downloadVideo(url: String, title: String) {
        binding.progressBar.isIndeterminate = false
        binding.progressBar.visibility = View.VISIBLE
        binding.progressBar.progress = 0
        binding.tvStatus.text = "Starting download: $title..."

        Thread {
            try {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "TubeMagicDownloads"
                )
                if (!dir.exists()) dir.mkdirs()

                val request = YoutubeDLRequest(url)
                request.addOption("--extractor-args", "youtube:player_client=android,web")
                request.addOption("-o", "${dir.absolutePath}/%(title)s.%(ext)s")
                request.addOption("-f", "bestvideo[ext=mp4]+bestaudio[ext=m4a]/best[ext=mp4]/best")

                YoutubeDL.getInstance().execute(request) { progress, etaInSeconds, _ ->
                    runOnUiThread {
                        binding.progressBar.progress = progress.toInt()
                        binding.tvStatus.text = "Downloading: ${progress.toInt()}% (ETA: ${etaInSeconds}s)"
                    }
                }

                runOnUiThread {
                    binding.progressBar.visibility = View.GONE
                    binding.tvStatus.text = "Saved to Downloads/TubeMagicDownloads"
                    Toast.makeText(this, "Download Complete!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    binding.progressBar.visibility = View.GONE
                    binding.tvStatus.text = "Download failed: ${e.message}"
                }
            }
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }
}
