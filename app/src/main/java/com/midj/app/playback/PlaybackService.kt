package com.midj.app.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.midj.app.MainActivity
import com.midj.app.MiDjApp
import com.midj.core.audio.ShufflePlan

/**
 * Servicio de reproducción (v1.1):
 *  - Segundo plano, notificación, pantalla de bloqueo y Bluetooth vía MediaSession.
 *  - Motor DSP de 15 bandas (DynamicsProcessing) + Visualizador AudioProcessor pass-through.
 *  - ShuffleAwarePlayer: reconstruye DefaultShuffleOrder colocando la canción actual al principio
 *    para recorrer el 100 % de las pistas sin truncarse, y mantiene el botón «Siguiente» siempre
 *    disponible en notificaciones y controles Bluetooth regenerando ciclos sin repetir la última pista.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as MiDjApp
        val audioSessionId = getSystemService(AudioManager::class.java).generateAudioSessionId()

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(app.visualizer))
                .build()
        }

        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pausa al desconectar auriculares
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()

        exoPlayer.audioSessionId = audioSessionId
        app.equalizer.attach(audioSessionId)

        val shufflePlayer = ShuffleAwarePlayer(exoPlayer)

        exoPlayer.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(newSessionId: Int) {
                if (newSessionId != C.AUDIO_SESSION_ID_UNSET && newSessionId != 0) {
                    app.equalizer.attach(newSessionId)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                // Al terminar el último tema de un ciclo aleatorio, regeneramos nuevo ciclo sin repetir inmediatamente.
                if (playbackState == Player.STATE_ENDED &&
                    exoPlayer.shuffleModeEnabled &&
                    exoPlayer.mediaItemCount > 1 &&
                    exoPlayer.repeatMode == Player.REPEAT_MODE_OFF
                ) {
                    shufflePlayer.startFreshShuffleCycleAvoidingCurrent()
                }
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        session = MediaSession.Builder(this, shufflePlayer)
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    val resolved = mediaItems.map { item ->
                        val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
                        if (uri == null) item else item.buildUpon().setUri(uri).build()
                    }.toMutableList()
                    return Futures.immediateFuture(resolved)
                }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        (application as MiDjApp).equalizer.release()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/**
 * Envoltorio sobre ExoPlayer para garantizar un modo Aleatorio impecable y botones
 * «Siguiente» / «Anterior» siempre visibles en la notificación mientras haya > 1 canción.
 */
@OptIn(UnstableApi::class)
private class ShuffleAwarePlayer(private val exo: ExoPlayer) : ForwardingPlayer(exo) {

    private fun shouldKeepShuffleLoop(): Boolean =
        exo.shuffleModeEnabled && exo.mediaItemCount > 1

    private fun rebuildShuffleStartingAt(startIndex: Int) {
        val count = exo.mediaItemCount
        if (count <= 1) return
        val order = ShufflePlan.buildStartingWith(count, startIndex.coerceIn(0, count - 1))
        exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, System.nanoTime()))
    }

    fun startFreshShuffleCycleAvoidingCurrent() {
        val count = exo.mediaItemCount
        if (count <= 1) return
        val avoid = exo.currentMediaItemIndex.coerceIn(0, count - 1)
        val nextOrder = ShufflePlan.buildNextCycle(count, avoidFirst = avoid)
        exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(nextOrder, System.nanoTime()))
        exo.seekTo(nextOrder[0], 0L)
        exo.prepare()
        exo.play()
    }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        super.setShuffleModeEnabled(shuffleModeEnabled)
        if (shuffleModeEnabled && exo.mediaItemCount > 1) {
            rebuildShuffleStartingAt(exo.currentMediaItemIndex)
        }
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
        if (exo.shuffleModeEnabled && exo.mediaItemCount > 1) {
            rebuildShuffleStartingAt(startIndex)
        }
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        super.setMediaItems(mediaItems, resetPosition)
        if (exo.shuffleModeEnabled && exo.mediaItemCount > 1) {
            rebuildShuffleStartingAt(exo.currentMediaItemIndex)
        }
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        super.setMediaItems(mediaItems)
        if (exo.shuffleModeEnabled && exo.mediaItemCount > 1) {
            rebuildShuffleStartingAt(exo.currentMediaItemIndex)
        }
    }

    override fun hasNextMediaItem(): Boolean =
        if (shouldKeepShuffleLoop()) true else super.hasNextMediaItem()

    override fun isCommandAvailable(command: Int): Boolean {
        if (shouldKeepShuffleLoop() && (
                command == COMMAND_SEEK_TO_NEXT ||
                command == COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ||
                command == COMMAND_SEEK_TO_PREVIOUS ||
                command == COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
            )
        ) {
            return true
        }
        return super.isCommandAvailable(command)
    }

    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        if (!shouldKeepShuffleLoop()) return base
        return base.buildUpon()
            .add(COMMAND_SEEK_TO_NEXT)
            .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(COMMAND_SEEK_TO_PREVIOUS)
            .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .build()
    }

    override fun seekToNext() {
        if (shouldKeepShuffleLoop() && !exo.hasNextMediaItem() && exo.repeatMode == Player.REPEAT_MODE_OFF) {
            startFreshShuffleCycleAvoidingCurrent()
        } else {
            super.seekToNext()
        }
    }

    override fun seekToNextMediaItem() {
        if (shouldKeepShuffleLoop() && !exo.hasNextMediaItem() && exo.repeatMode == Player.REPEAT_MODE_OFF) {
            startFreshShuffleCycleAvoidingCurrent()
        } else {
            super.seekToNextMediaItem()
        }
    }
}
