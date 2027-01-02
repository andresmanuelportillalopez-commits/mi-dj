package com.midj.app.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.midj.app.data.TrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import java.io.File

data class QueueEntry(val index: Int, val mediaId: String, val title: String, val artist: String)

data class PlayerUiState(
    val connected: Boolean = false,
    val hasMedia: Boolean = false,
    val isPlaying: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artworkUri: Uri? = null,
    val durationMs: Long = 0,
    val currentIndex: Int = -1,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val musicVolume: Float = 1f,
    val queue: List<QueueEntry> = emptyList(),
)

fun TrackEntity.toMediaItem(): MediaItem {
    val u = Uri.parse(uri)
    val extras = Bundle().apply {
        putString(PlaybackService.EXTRA_ORIGINAL_URI, uri)
    }
    return MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(u)
        .setRequestMetadata(
            MediaItem.RequestMetadata.Builder()
                .setMediaUri(u)
                .setExtras(extras)
                .build()
        )
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artistDisplay)
                .setAlbumTitle(album)
                .setArtworkUri(artPath?.let { Uri.fromFile(File(it)) })
                .setIsPlayable(true)
                .setIsBrowsable(false)
                .build()
        )
        .build()
}

/** Conexión de la interfaz con el servicio de reproducción. */
class PlayerConnection(private val context: Context, scope: CoroutineScope) {

    private var controller: MediaController? = null
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }

    init {
        scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val c = MediaController.Builder(context, token).buildAsync().await()
            controller = c
            c.addListener(listener)
            refresh()
        }
    }

    val positionMs: Long get() = controller?.currentPosition ?: 0L

    private fun refresh() {
        val c = controller ?: return
        val md = c.mediaMetadata
        val queue = (0 until c.mediaItemCount).map { i ->
            val item = c.getMediaItemAt(i)
            QueueEntry(i, item.mediaId, item.mediaMetadata.title?.toString() ?: "",
                item.mediaMetadata.artist?.toString() ?: "")
        }
        _state.value = PlayerUiState(
            connected = true,
            hasMedia = c.mediaItemCount > 0,
            isPlaying = c.isPlaying,
            title = md.title?.toString() ?: "",
            artist = md.artist?.toString() ?: "",
            album = md.albumTitle?.toString() ?: "",
            artworkUri = md.artworkUri,
            durationMs = c.duration.coerceAtLeast(0),
            currentIndex = c.currentMediaItemIndex,
            shuffle = c.shuffleModeEnabled,
            repeatMode = c.repeatMode,
            musicVolume = c.volume.coerceIn(0f, 1f),
            queue = queue,
        )
    }

    fun play(tracks: List<TrackEntity>, startIndex: Int = 0, shuffle: Boolean = false) {
        val c = controller ?: return
        if (tracks.isEmpty()) return
        val start = if (shuffle) tracks.indices.random() else startIndex.coerceIn(tracks.indices)
        c.shuffleModeEnabled = shuffle
        c.setMediaItems(tracks.map { it.toMediaItem() }, start, 0L)
        c.prepare()
        c.play()
    }

    fun playNext(track: TrackEntity) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(listOf(track))
        c.addMediaItem(c.currentMediaItemIndex + 1, track.toMediaItem())
    }

    fun addToQueue(track: TrackEntity) {
        val c = controller ?: return
        if (c.mediaItemCount == 0) return play(listOf(track))
        c.addMediaItem(track.toMediaItem())
    }

    fun togglePlay() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            c.play()
        }
    }

    fun next() { controller?.seekToNext() }
    fun previous() { controller?.seekToPrevious() }
    fun seekTo(ms: Long) { controller?.seekTo(ms) }
    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        controller?.volume = clamped
        _state.value = _state.value.copy(musicVolume = clamped)
    }

    /** Alterna entre la pista original y el flujo dual sincronizado de stems en el mismo segundo. */
    fun setKaraokeStemMode(
        trackId: Long,
        enabled: Boolean,
        vocalGain: Float? = null,
        instrumentalGain: Float? = null,
    ) {
        val c = controller ?: return
        val args = Bundle().apply {
            putLong(PlaybackService.EXTRA_TRACK_ID, trackId)
            putBoolean(PlaybackService.EXTRA_STEM_ENABLED, enabled)
            if (vocalGain != null) putFloat(PlaybackService.EXTRA_VOCAL_GAIN, vocalGain.coerceIn(0f, 1f))
            if (instrumentalGain != null) putFloat(PlaybackService.EXTRA_INSTRUMENTAL_GAIN, instrumentalGain.coerceIn(0f, 1f))
        }
        c.sendCustomCommand(
            SessionCommand(PlaybackService.ACTION_SET_KARAOKE_STEM_MODE, Bundle.EMPTY),
            args,
        )
    }

    /** Actualiza en vivo las ganancias independientes de voz e instrumental (`0f..1f`). */
    fun setKaraokeStemMix(vocalGain: Float, instrumentalGain: Float) {
        val c = controller ?: return
        val args = Bundle().apply {
            putFloat(PlaybackService.EXTRA_VOCAL_GAIN, vocalGain.coerceIn(0f, 1f))
            putFloat(PlaybackService.EXTRA_INSTRUMENTAL_GAIN, instrumentalGain.coerceIn(0f, 1f))
        }
        c.sendCustomCommand(
            SessionCommand(PlaybackService.ACTION_SET_KARAOKE_STEM_MIX, Bundle.EMPTY),
            args,
        )
    }

    fun jumpTo(index: Int) { controller?.run { seekTo(index, 0L); play() } }
    fun move(from: Int, to: Int) {
        val c = controller ?: return
        if (from in 0 until c.mediaItemCount && to in 0 until c.mediaItemCount) c.moveMediaItem(from, to)
    }
    fun remove(index: Int) {
        val c = controller ?: return
        if (index in 0 until c.mediaItemCount) c.removeMediaItem(index)
    }
    fun clearQueue() { controller?.clearMediaItems() }
    fun toggleShuffle() { controller?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled } }
    fun cycleRepeat() {
        controller?.let {
            it.repeatMode = when (it.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
        }
    }

    fun release() {
        controller?.removeListener(listener)
        controller?.release()
        controller = null
    }
}
