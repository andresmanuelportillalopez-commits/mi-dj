package com.midj.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Íconos vectoriales de trazo limpio y alta precisión (v1.1) sobre fondo AMOLED:
 * coherentes entre sí (viewport 24dp, trazo redondeado 1.9f).
 */
object MiDjIcons {

    private val stroke = SolidColor(Color.White)

    /** Rueda radial DJ de 5 radios con anillo exterior y núcleo. */
    val RadialWheel: ImageVector by lazy {
        ImageVector.Builder("MiDjRadialWheel", 24.dp, 24.dp, 24f, 24f).apply {
            // Anillo exterior
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 2.5f)
                arcTo(9.5f, 9.5f, 0f, true, true, 11.99f, 2.5f)
                close()
            }
            // Núcleo central
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 8.8f)
                arcTo(3.2f, 3.2f, 0f, true, true, 11.99f, 8.8f)
                close()
            }
            // 5 radios simétricos (0°, 72°, 144°, 216°, 288°)
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 8.8f); lineTo(12f, 2.7f)
                moveTo(15.0f, 11.0f); lineTo(20.9f, 9.1f)
                moveTo(13.9f, 14.6f); lineTo(17.5f, 19.6f)
                moveTo(10.1f, 14.6f); lineTo(6.5f, 19.6f)
                moveTo(9.0f, 11.0f); lineTo(3.1f, 9.1f)
            }
        }.build()
    }

    /** Ordenar y agrupar (barras escalonadas + flecha direccional limpia). */
    val SortGroup: ImageVector by lazy {
        ImageVector.Builder("MiDjSortGroup", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                // Barras horizontales
                moveTo(3.5f, 6.5f); lineTo(13.5f, 6.5f)
                moveTo(3.5f, 12f); lineTo(11f, 12f)
                moveTo(3.5f, 17.5f); lineTo(8.5f, 17.5f)
                // Flecha vertical doble / dirección
                moveTo(17.5f, 5.5f); lineTo(17.5f, 18.5f)
                moveTo(14.5f, 15.5f); lineTo(17.5f, 18.5f); lineTo(20.5f, 15.5f)
            }
        }.build()
    }

    /** Ecualizador DSP (3 faders verticales minimalistas con perillas). */
    val DspSliders: ImageVector by lazy {
        ImageVector.Builder("MiDjDspSliders", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                // Fader 1
                moveTo(5.5f, 4f); lineTo(5.5f, 8.5f)
                moveTo(5.5f, 12.5f); lineTo(5.5f, 20f)
                moveTo(3.5f, 10.5f); lineTo(7.5f, 10.5f)
                // Fader 2
                moveTo(12f, 4f); lineTo(12f, 13.5f)
                moveTo(12f, 17.5f); lineTo(12f, 20f)
                moveTo(10f, 15.5f); lineTo(14f, 15.5f)
                // Fader 3
                moveTo(18.5f, 4f); lineTo(18.5f, 6.5f)
                moveTo(18.5f, 10.5f); lineTo(18.5f, 20f)
                moveTo(16.5f, 8.5f); lineTo(20.5f, 8.5f)
            }
        }.build()
    }

    /** Reproducir (triángulo limpio de precisión). */
    val PlayMinimal: ImageVector by lazy {
        ImageVector.Builder("MiDjPlayMinimal", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = stroke,
                pathFillType = PathFillType.NonZero,
            ) {
                moveTo(7.2f, 4.9f)
                curveTo(6.3f, 4.4f, 5.2f, 5.0f, 5.2f, 6.0f)
                verticalLineTo(18.0f)
                curveTo(5.2f, 19.0f, 6.3f, 19.6f, 7.2f, 19.1f)
                lineTo(18.2f, 13.1f)
                curveTo(19.1f, 12.6f, 19.1f, 11.4f, 18.2f, 10.9f)
                close()
            }
        }.build()
    }

    /** Guardar lista (marcador de trazo fino con signo +). */
    val SavePlaylist: ImageVector by lazy {
        ImageVector.Builder("MiDjSavePlaylist", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6f, 4f); lineTo(18f, 4f); lineTo(18f, 20f)
                lineTo(12f, 16.2f); lineTo(6f, 20f); close()
                moveTo(12f, 7.5f); lineTo(12f, 12.5f)
                moveTo(9.5f, 10f); lineTo(14.5f, 10f)
            }
        }.build()
    }

    /** Limpiar filtros (embudo limpio con marca X). */
    val ClearFilters: ImageVector by lazy {
        ImageVector.Builder("MiDjClearFilters", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.5f, 5f); lineTo(19.5f, 5f)
                lineTo(13.5f, 12f); lineTo(13.5f, 18.5f)
                lineTo(9.5f, 16.5f); lineTo(9.5f, 12f); close()
                moveTo(16.5f, 14.5f); lineTo(21f, 19f)
                moveTo(21f, 14.5f); lineTo(16.5f, 19f)
            }
        }.build()
    }

    /** Pestaña Mi DJ (consola / ondas limpias). */
    val TabDj: ImageVector by lazy {
        ImageVector.Builder("MiDjTabDj", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 13f); lineTo(4f, 11f)
                moveTo(8f, 16.5f); lineTo(8f, 7.5f)
                moveTo(12f, 19.5f); lineTo(12f, 4.5f)
                moveTo(16f, 16f); lineTo(16f, 8f)
                moveTo(20f, 13.5f); lineTo(20f, 10.5f)
            }
        }.build()
    }

    /** Pestaña Biblioteca (discos / nota minimalista). */
    val TabLibrary: ImageVector by lazy {
        ImageVector.Builder("MiDjTabLibrary", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(9f, 18f); lineTo(9f, 5.5f); lineTo(20f, 3.8f); lineTo(20f, 16f)
                moveTo(9f, 9.5f); lineTo(20f, 7.8f)
                moveTo(6.5f, 16.2f); arcTo(2.4f, 2.4f, 0f, true, true, 6.49f, 16.2f)
                moveTo(17.5f, 14.2f); arcTo(2.4f, 2.4f, 0f, true, true, 17.49f, 14.2f)
            }
        }.build()
    }

    /** Pestaña Por revisar (lista verificada minimalista). */
    val TabReview: ImageVector by lazy {
        ImageVector.Builder("MiDjTabReview", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 7.5f); lineTo(6f, 9.5f); lineTo(9.5f, 5.5f)
                moveTo(12.5f, 7.5f); lineTo(20f, 7.5f)
                moveTo(4f, 15.5f); lineTo(6f, 17.5f); lineTo(9.5f, 13.5f)
                moveTo(12.5f, 15.5f); lineTo(20f, 15.5f)
            }
        }.build()
    }

    /** Pestaña Ajustes (hexágono técnico + centro circular). */
    val TabSettings: ImageVector by lazy {
        ImageVector.Builder("MiDjTabSettings", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f); lineTo(19.5f, 7.3f); lineTo(19.5f, 16.7f)
                lineTo(12f, 21f); lineTo(4.5f, 16.7f); lineTo(4.5f, 7.3f); close()
                moveTo(12f, 9f); arcTo(3f, 3f, 0f, true, true, 11.99f, 9f); close()
            }
        }.build()
    }

    /** Letras / Karaoke (líneas de texto sincronizadas con comillas / micrófono minimalista). */
    val Lyrics: ImageVector by lazy {
        ImageVector.Builder("MiDjLyrics", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = stroke, strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(4f, 6.5f); lineTo(15f, 6.5f)
                moveTo(4f, 11.5f); lineTo(20f, 11.5f)
                moveTo(4f, 16.5f); lineTo(13f, 16.5f)
                // Pequeña corchea a la derecha
                moveTo(17.5f, 18.5f); lineTo(17.5f, 13.5f); lineTo(20.5f, 12.8f)
                moveTo(16f, 18.5f); arcTo(1.5f, 1.5f, 0f, true, true, 15.99f, 18.5f)
            }
        }.build()
    }
}
