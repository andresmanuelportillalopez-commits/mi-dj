package com.midj.app.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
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
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.midj.app.MainActivity
import com.midj.app.MiDjApp
import com.midj.app.R
import com.midj.core.audio.ShufflePlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Servicio de reproducción de Pulsar (v1.6):
 *  - Segundo plano, notificación Media3 con ícono monocromático `ic_pulsar_notification` y
 *    botones personalizados Aleatorio y Repetir (configurables desde Ajustes).
 *  - Cadena de audio: KaraokeStemMixAudioProcessor (bypass 0% en pistas normales; mezcla 4ch->2ch en Modo Karaoke IA)
 *    → PulsarAudioTapProcessor → DspAudioProcessor (15 bandas 32-bit Float) → VisualizerAudioProcessor.
 *  - ShuffleAwarePlayer: recorre el 100 % de la cola sin truncarse y mantiene «Siguiente» disponible.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var showExtraNotifControls: Boolean = true

    companion object {
        const val ACTION_TOGGLE_SHUFFLE = "com.midj.app.ACTION_TOGGLE_SHUFFLE"
        const val ACTION_CYCLE_REPEAT = "com.midj.app.ACTION_CYCLE_REPEAT"
        const val ACTION_SET_KARAOKE_STEM_MODE = "com.midj.app.ACTION_SET_KARAOKE_STEM_MODE"
        const val ACTION_SET_KARAOKE_STEM_MIX = "com.midj.app.ACTION_SET_KARAOKE_STEM_MIX"
        const val EXTRA_TRACK_ID = "track_id"
        const val EXTRA_STEM_ENABLED = "stem_enabled"
        const val EXTRA_VOCAL_GAIN = "vocal_gain"
        const val EXTRA_INSTRUMENTAL_GAIN = "instrumental_gain"
        const val EXTRA_ORIGINAL_URI = "original_uri"

        private val CMD_TOGGLE_SHUFFLE = SessionCommand(ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY)
        private val CMD_CYCLE_REPEAT = SessionCommand(ACTION_CYCLE_REPEAT, Bundle.EMPTY)
        private val CMD_SET_KARAOKE_STEM_MODE = SessionCommand(ACTION_SET_KARAOKE_STEM_MODE, Bundle.EMPTY)
        private val CMD_SET_KARAOKE_STEM_MIX = SessionCommand(ACTION_SET_KARAOKE_STEM_MIX, Bundle.EMPTY)
    }

    override fun onCreate() {
        super.onCreate()
        val app = application as MiDjApp

        // Notificación profesional Media3 con el ícono minimalista de Pulsar
        val notifProvider = DefaultMediaNotificationProvider(this).apply {
            setSmallIcon(R.drawable.ic_pulsar_notification)
        }
        setMediaNotificationProvider(notifProvider)

        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                // Mezclador dual de stems (bypass 0% en pistas normales) → Tap DSP → EQ 15 bandas → Visualizador
                .setAudioProcessors(arrayOf(app.stemMixer, app.audioTap, app.dspProcessor, app.visualizer))
                .build()
        }

        val mediaSourceFactory = DefaultMediaSourceFactory(DualStemDataSourceFactory(this))

        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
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

        app.equalizer.markServiceActive(true)

        val shufflePlayer = ShuffleAwarePlayer(exoPlayer)

        fun refreshNotificationButtons() {
            val s = session ?: return
            s.setCustomLayout(
                buildNotificationButtons(
                    shuffleEnabled = shufflePlayer.shuffleModeEnabled,
                    repeatMode = shufflePlayer.repeatMode,
                    showExtras = showExtraNotifControls,
                )
            )
        }

        fun syncStemFlagForItem(item: MediaItem?) {
            val uri = item?.localConfiguration?.uri ?: item?.requestMetadata?.mediaUri
            val stemSongId = DualStemWavDataSource.parseSongId(uri)
            if (stemSongId != null) {
                app.stemMixer.setDualStemStreamActive(true, stemSongId)
            } else {
                app.stemMixer.setDualStemStreamActive(false, -1L)
            }
        }

        exoPlayer.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Al pasar a una canción sin procesar vuelve automáticamente al archivo original sin cortes
                syncStemFlagForItem(mediaItem)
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

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                refreshNotificationButtons()
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                refreshNotificationButtons()
            }
        })

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        session = MediaSession.Builder(this, shufflePlayer)
            .setSessionActivity(openApp)
            .setCustomLayout(
                buildNotificationButtons(
                    shuffleEnabled = shufflePlayer.shuffleModeEnabled,
                    repeatMode = shufflePlayer.repeatMode,
                    showExtras = showExtraNotifControls,
                )
            )
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(CMD_TOGGLE_SHUFFLE)
                        .add(CMD_CYCLE_REPEAT)
                        .add(CMD_SET_KARAOKE_STEM_MODE)
                        .add(CMD_SET_KARAOKE_STEM_MIX)
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(sessionCommands)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        ACTION_TOGGLE_SHUFFLE -> {
                            shufflePlayer.shuffleModeEnabled = !shufflePlayer.shuffleModeEnabled
                            refreshNotificationButtons()
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_CYCLE_REPEAT -> {
                            shufflePlayer.repeatMode = when (shufflePlayer.repeatMode) {
                                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                else -> Player.REPEAT_MODE_OFF
                            }
                            refreshNotificationButtons()
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SET_KARAOKE_STEM_MIX -> {
                            val vg = args.getFloat(EXTRA_VOCAL_GAIN, app.stemMixer.vocalGain.value)
                            val ig = args.getFloat(EXTRA_INSTRUMENTAL_GAIN, app.stemMixer.instrumentalGain.value)
                            app.stemMixer.setStemMix(vocalGain = vg, instrumentalGain = ig)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        ACTION_SET_KARAOKE_STEM_MODE -> {
                            val trackId = args.getLong(EXTRA_TRACK_ID, -1L)
                            val enableStem = args.getBoolean(EXTRA_STEM_ENABLED, false)
                            if (args.containsKey(EXTRA_VOCAL_GAIN) || args.containsKey(EXTRA_INSTRUMENTAL_GAIN)) {
                                val vg = args.getFloat(EXTRA_VOCAL_GAIN, app.stemMixer.vocalGain.value)
                                val ig = args.getFloat(EXTRA_INSTRUMENTAL_GAIN, app.stemMixer.instrumentalGain.value)
                                app.stemMixer.setStemMix(vocalGain = vg, instrumentalGain = ig)
                            }
                            val idx = exoPlayer.currentMediaItemIndex
                            if (idx in 0 until exoPlayer.mediaItemCount) {
                                val current = exoPlayer.getMediaItemAt(idx)
                                if (current.mediaId == trackId.toString()) {
                                    val existingOrig = current.requestMetadata.extras?.getString(EXTRA_ORIGINAL_URI)
                                        ?: current.localConfiguration?.uri?.toString()
                                            ?.takeUnless { it.startsWith("${DualStemWavDataSource.SCHEME}://") }
                                    val targetUri = if (enableStem && app.aiModels.hasReadyStems(trackId)) {
                                        app.aiModels.touchStems(trackId)
                                        DualStemWavDataSource.buildUri(trackId)
                                    } else {
                                        existingOrig?.let { android.net.Uri.parse(it) }
                                    }
                                    if (targetUri != null && targetUri != current.localConfiguration?.uri) {
                                        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                                        val wasPlaying = exoPlayer.playWhenReady
                                        val newExtras = Bundle(current.requestMetadata.extras ?: Bundle.EMPTY).apply {
                                            if (existingOrig != null) putString(EXTRA_ORIGINAL_URI, existingOrig)
                                        }
                                        val updated = current.buildUpon()
                                            .setUri(targetUri)
                                            .setRequestMetadata(
                                                MediaItem.RequestMetadata.Builder()
                                                    .setMediaUri(targetUri)
                                                    .setExtras(newExtras)
                                                    .build()
                                            )
                                            .build()
                                        app.stemMixer.setDualStemStreamActive(
                                            active = (targetUri.scheme == DualStemWavDataSource.SCHEME),
                                            trackId = trackId,
                                        )
                                        exoPlayer.replaceMediaItem(idx, updated)
                                        exoPlayer.seekTo(idx, pos)
                                        exoPlayer.prepare()
                                        if (wasPlaying) exoPlayer.play()
                                    }
                                }
                            }
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }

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

        // Observa en vivo el interruptor de Ajustes «Controles extra en notificación (Aleatorio / Repetir)»
        serviceScope.launch {
            app.settings.notificationExtraControls.distinctUntilChanged().collect { enabled ->
                showExtraNotifControls = enabled
                refreshNotificationButtons()
            }
        }
    }

    private fun buildNotificationButtons(
        shuffleEnabled: Boolean,
        repeatMode: Int,
        showExtras: Boolean,
    ): List<CommandButton> {
        if (!showExtras) return emptyList()

        val shuffleBtn = CommandButton.Builder(
            if (shuffleEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF
        )
            .setSessionCommand(CMD_TOGGLE_SHUFFLE)
            .setCustomIconResId(
                if (shuffleEnabled) R.drawable.ic_notif_shuffle_on else R.drawable.ic_notif_shuffle_off
            )
            .setDisplayName(if (shuffleEnabled) "Aleatorio activo" else "Aleatorio")
            .build()

        val (repeatIconConst, repeatIconRes, repeatLabel) = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> Triple(
                CommandButton.ICON_REPEAT_ONE,
                R.drawable.ic_notif_repeat_one,
                "Repetir una canción",
            )
            Player.REPEAT_MODE_ALL -> Triple(
                CommandButton.ICON_REPEAT_ALL,
                R.drawable.ic_notif_repeat_all,
                "Repetir lista",
            )
            else -> Triple(
                CommandButton.ICON_REPEAT_OFF,
                R.drawable.ic_notif_repeat_off,
                "Repetir",
            )
        }
        val repeatBtn = CommandButton.Builder(repeatIconConst)
            .setSessionCommand(CMD_CYCLE_REPEAT)
            .setCustomIconResId(repeatIconRes)
            .setDisplayName(repeatLabel)
            .build()

        return listOf(shuffleBtn, repeatBtn)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        (application as MiDjApp).equalizer.markServiceActive(false)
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
