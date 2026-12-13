package com.puremusic.player.ui

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.puremusic.player.data.LocalMusicScanner
import com.puremusic.player.data.LyricsRepository
import com.puremusic.player.model.LyricsResult
import com.puremusic.player.model.Song
import com.puremusic.player.service.PlaybackService
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUiState(
    val songs: List<Song> = emptyList(),
    val selectedFolder: String = "全部歌曲",
    val searchQuery: String = "",
    val currentSong: Song? = null,
    val currentAlbumArt: Bitmap? = null,
    val isPlaying: Boolean = false,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_ALL,
    val lyrics: LyricsResult? = null,
    val isLoadingLyrics: Boolean = false,
    val isScanning: Boolean = false,
    val statusMessage: String? = null
)

class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    private val scanner = LocalMusicScanner(application)
    private val lyricsRepo = LyricsRepository(application)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private var controller: MediaController? = null

    init {
        viewModelScope.launch {
            val saved = scanner.loadLibrary()
            _uiState.value = _uiState.value.copy(songs = saved)
            connectMediaController()
        }
        startPositionUpdater()
    }

    private suspend fun connectMediaController() {
        val context = getApplication<Application>()
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val mc = MediaController.Builder(context, token).buildAsync().await()
        controller = mc
        mc.repeatMode = _uiState.value.repeatMode
        mc.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _uiState.value = _uiState.value.copy(isPlaying = isPlaying)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val id = mediaItem?.mediaId ?: return
                val matched = _uiState.value.songs.find { it.id == id }
                if (matched != null) {
                    onSongActivated(matched)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = mc.duration.takeIf { it > 0 } ?: _uiState.value.currentSong?.durationMs ?: 0L
                _uiState.value = _uiState.value.copy(durationMs = dur)
            }
        })
    }

    private fun startPositionUpdater() {
        viewModelScope.launch {
            while (isActive) {
                val mc = controller
                if (mc != null && mc.isPlaying) {
                    _uiState.value = _uiState.value.copy(
                        currentPositionMs = mc.currentPosition.coerceAtLeast(0L),
                        durationMs = mc.duration.takeIf { it > 0 } ?: _uiState.value.durationMs
                    )
                }
                delay(300)
            }
        }
    }

    fun importFolder(treeUri: Uri) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isScanning = true, statusMessage = "正在扫描文件夹...")
            val scanned = scanner.scanFolder(treeUri)
            mergeSongs(scanned)
        }
    }

    fun importFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isScanning = true, statusMessage = "正在导入歌曲...")
            val imported = scanner.importSingleFiles(uris)
            mergeSongs(imported)
        }
    }

    private suspend fun mergeSongs(newSongs: List<Song>) {
        val existingMap = _uiState.value.songs.associateBy { it.id }.toMutableMap()
        newSongs.forEach { existingMap[it.id] = it }
        val merged = existingMap.values.sortedBy { it.title.lowercase() }
        scanner.saveLibrary(merged)
        _uiState.value = _uiState.value.copy(
            songs = merged,
            isScanning = false,
            statusMessage = "已导入 ${newSongs.size} 首歌曲"
        )
    }

    fun selectFolder(folder: String) {
        _uiState.value = _uiState.value.copy(selectedFolder = folder)
    }

    fun updateSearchQuery(query: String) {
        _uiState.value = _uiState.value.copy(searchQuery = query)
    }

    fun playSong(song: Song, queue: List<Song>) {
        val mc = controller ?: return
        val mediaItems = queue.map { s ->
            MediaItem.Builder()
                .setMediaId(s.id)
                .setUri(Uri.parse(s.uriString))
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(s.title)
                        .setArtist(s.artist)
                        .setAlbumTitle(s.album)
                        .build()
                )
                .build()
        }
        val startIndex = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
        mc.setMediaItems(mediaItems, startIndex, 0L)
        mc.prepare()
        mc.play()
        onSongActivated(song)
    }

    private fun onSongActivated(song: Song) {
        _uiState.value = _uiState.value.copy(
            currentSong = song,
            currentPositionMs = 0L,
            durationMs = song.durationMs,
            lyrics = null,
            isLoadingLyrics = true
        )
        viewModelScope.launch {
            val art = scanner.loadAlbumArt(song.uriString)
            if (_uiState.value.currentSong?.id == song.id) {
                _uiState.value = _uiState.value.copy(currentAlbumArt = art)
            }
        }
        viewModelScope.launch {
            val lrc = lyricsRepo.getLyricsForSong(song)
            if (_uiState.value.currentSong?.id == song.id) {
                _uiState.value = _uiState.value.copy(lyrics = lrc, isLoadingLyrics = false)
            }
        }
    }

    fun refreshLyrics(customQuery: String? = null) {
        val song = _uiState.value.currentSong ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingLyrics = true)
            val lrc = if (!customQuery.isNullOrBlank()) {
                lyricsRepo.searchLyricsManually(customQuery)
            } else {
                lyricsRepo.getLyricsForSong(song, forceRefresh = true)
            }
            if (_uiState.value.currentSong?.id == song.id) {
                _uiState.value = _uiState.value.copy(lyrics = lrc, isLoadingLyrics = false)
            }
        }
    }

    fun togglePlayPause() {
        val mc = controller ?: return
        if (mc.isPlaying) mc.pause() else mc.play()
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs)
        _uiState.value = _uiState.value.copy(currentPositionMs = positionMs)
    }

    fun skipNext() {
        controller?.seekToNextMediaItem()
    }

    fun skipPrevious() {
        controller?.seekToPreviousMediaItem()
    }

    fun toggleShuffle() {
        val mc = controller ?: return
        val next = !mc.shuffleModeEnabled
        mc.shuffleModeEnabled = next
        _uiState.value = _uiState.value.copy(shuffleEnabled = next)
    }

    fun cycleRepeatMode() {
        val mc = controller ?: return
        val next = when (mc.repeatMode) {
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
            else -> Player.REPEAT_MODE_ALL
        }
        mc.repeatMode = next
        _uiState.value = _uiState.value.copy(repeatMode = next)
    }

    fun clearStatusMessage() {
        _uiState.value = _uiState.value.copy(statusMessage = null)
    }

    override fun onCleared() {
        controller?.release()
        super.onCleared()
    }
}
