package com.midj.app

import android.app.Application
import com.midj.app.classify.AnalysisRunLog
import com.midj.app.classify.ClassificationRepository
import com.midj.app.data.AppDatabase
import com.midj.app.data.SettingsRepository
import com.midj.app.lyrics.LyricsRepository
import com.midj.app.playback.DspAudioProcessor
import com.midj.app.playback.EqualizerController
import com.midj.app.playback.PulsarAudioTapProcessor
import com.midj.app.playback.VisualizerAudioProcessor
import com.midj.app.scan.LibraryScanner

/** Contenedor simple de dependencias (sin frameworks de inyección). */
class MiDjApp : Application() {
    val db: AppDatabase by lazy { AppDatabase.build(this) }
    val settings: SettingsRepository by lazy { SettingsRepository(this) }
    val scanner: LibraryScanner by lazy { LibraryScanner(this, db) }
    val classifier: ClassificationRepository by lazy { ClassificationRepository(db) }
    val lyrics: LyricsRepository by lazy { LyricsRepository(this, db) }
    val runLog: AnalysisRunLog by lazy { AnalysisRunLog(this) }
    val dspProcessor: DspAudioProcessor by lazy { DspAudioProcessor() }
    val equalizer: EqualizerController by lazy { EqualizerController(settings, dspProcessor) }
    val audioTap: PulsarAudioTapProcessor by lazy { PulsarAudioTapProcessor(this) }
    val visualizer: VisualizerAudioProcessor by lazy { VisualizerAudioProcessor() }
}
