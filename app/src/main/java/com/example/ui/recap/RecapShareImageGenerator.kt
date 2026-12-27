package com.example.ui.recap

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.example.R
import com.example.data.model.YearlyRecapPresentation
import com.example.data.repository.IdelisRepository
import com.example.ui.components.IdelisLineIconCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

/**
 * Génère une image PNG haute résolution (1080 x 1440) de la carte récapitulative annuelle
 * et lance la feuille de partage système Android via FileProvider (sans aucune permission stockage).
 */
object RecapShareImageGenerator {

    private const val WIDTH = 1080
    private const val HEIGHT = 1440

    suspend fun generateAndShare(
        context: Context,
        presentation: YearlyRecapPresentation
    ): Result<File> {
        return try {
            val file = generatePosterFile(context, presentation)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val snapshot = presentation.snapshot
            val linePart = snapshot.favoriteLine?.let { " • Ligne favorite : ${it.lineName}" }.orEmpty()
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Mon Récap ${snapshot.year} sur Mon Fébus : ${snapshot.totalOpenings} ouvertures$linePart"
                )
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(
                shareIntent,
                context.getString(R.string.recap_share_chooser_title)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            withContext(Dispatchers.Main) {
                context.startActivity(chooser)
            }
            Result.success(file)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun generatePosterFile(
        context: Context,
        presentation: YearlyRecapPresentation
    ): File = withContext(Dispatchers.IO) {
        val snapshot = presentation.snapshot
        val lineIconBitmap = loadFavoriteLineBitmap(context, snapshot.favoriteLine?.lineRef, snapshot.favoriteLine?.iconUrl)
        val bitmap = renderPosterBitmap(context, presentation, lineIconBitmap)
        val recapsDir = File(context.cacheDir, "recaps").apply {
            if (!exists()) mkdirs()
        }
        val outFile = File(recapsDir, "mon_febus_recap_${snapshot.year}.png")
        FileOutputStream(outFile).use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        bitmap.recycle()
        outFile
    }

    private suspend fun loadFavoriteLineBitmap(
        context: Context,
        lineRef: String?,
        iconUrl: String?
    ): Bitmap? {
        if (lineRef.isNullOrBlank() && iconUrl.isNullOrBlank()) return null
        if (lineRef != null && com.example.data.remote.GtfsScheduleIndex.isOvaligneLineCode(lineRef)) {
            return com.example.ui.widget.IdelisWidgetHelper.createOvaligneBadgeBitmap(
                context = context,
                isLightTheme = false,
                targetSize = 256
            )
        }
        val resolvedUrl = iconUrl?.takeIf { it.isNotBlank() }
            ?: lineRef?.let { IdelisRepository.resolveLineIconUrl(it) }
            ?: return null
        // Assure que l'icône est en cache disque
        runCatching { IdelisLineIconCache.getOrLoadIcon(context, resolvedUrl) }
        val file = IdelisLineIconCache.urlCacheFile(context, resolvedUrl)
        return if (file.exists() && file.length() > 0L) {
            runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        } else {
            null
        }
    }

    internal fun renderPosterBitmap(
        context: Context,
        presentation: YearlyRecapPresentation,
        lineIconBitmap: Bitmap? = null
    ): Bitmap {
        val snapshot = presentation.snapshot
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val exo2 = runCatching { ResourcesCompat.getFont(context, R.font.exo_2) }.getOrNull()
            ?: Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val ubuntu = runCatching { ResourcesCompat.getFont(context, R.font.ubuntu) }.getOrNull()
            ?: Typeface.DEFAULT

        val accentInt = parseColorInt(snapshot.favoriteLine?.colorHex, android.graphics.Color.parseColor("#8C935D"))
        val accentTextInt = parseColorInt(snapshot.favoriteLine?.textColorHex, android.graphics.Color.WHITE)
        val bgTop = ColorUtils.blendARGB(android.graphics.Color.parseColor("#0B1120"), accentInt, 0.28f)
        val bgBottom = android.graphics.Color.parseColor("#080B13")

        // 1. Fond dégradé atmosphérique
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                intArrayOf(bgTop, android.graphics.Color.parseColor("#111827"), bgBottom),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

        // Halo radial couleur de la ligne favorite
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                WIDTH * 0.85f,
                HEIGHT * 0.18f,
                520f,
                intArrayOf(
                    ColorUtils.setAlphaComponent(accentInt, 110),
                    ColorUtils.setAlphaComponent(accentInt, 0)
                ),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(WIDTH * 0.85f, HEIGHT * 0.18f, 520f, glowPaint)

        // Ligne décorative façon tracé de bus
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(accentInt, 45)
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        val arcPath = Path().apply {
            moveTo(-40f, 1260f)
            cubicTo(280f, 1180f, 640f, 1370f, 1120f, 1210f)
        }
        canvas.drawPath(arcPath, arcPaint)

        // 2. En-tête
        val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(accentInt, 55)
        }
        val pillRect = RectF(72f, 76f, 480f, 134f)
        canvas.drawRoundRect(pillRect, 29f, 29f, badgeBgPaint)

        val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(accentInt, 160)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        canvas.drawRoundRect(pillRect, 29f, 29f, pillStrokePaint)

        val pillTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(exo2, Typeface.BOLD)
            textSize = 26f
            color = android.graphics.Color.WHITE
            letterSpacing = 0.08f
        }
        canvas.drawText("MON FÉBUS WRAPPED", 104f, 115f, pillTextPaint)

        val yearPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(exo2, Typeface.BOLD)
            textSize = 92f
            color = android.graphics.Color.WHITE
        }
        canvas.drawText("Mon Récap ${snapshot.year}", 72f, 248f, yearPaint)

        val subHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = ubuntu
            textSize = 30f
            color = android.graphics.Color.parseColor("#CBD5E1")
        }
        canvas.drawText("Réseau Idelis • Pau Béarn Pyrénées", 74f, 298f, subHeaderPaint)

        // 3. Carte vedette : Ligne favorite
        val favLineCard = RectF(72f, 356f, WIDTH - 72f, 578f)
        val favCardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                favLineCard.left, favLineCard.top, favLineCard.right, favLineCard.bottom,
                ColorUtils.blendARGB(accentInt, android.graphics.Color.parseColor("#111827"), 0.55f),
                ColorUtils.blendARGB(accentInt, android.graphics.Color.parseColor("#0F172A"), 0.72f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRoundRect(favLineCard, 36f, 36f, favCardPaint)
        val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(accentInt, 170)
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(favLineCard, 36f, 36f, cardBorderPaint)

        // Badge de ligne (128x128)
        val iconRect = RectF(112f, 404f, 240f, 532f)
        if (lineIconBitmap != null) {
            val clipPath = Path().apply { addRoundRect(iconRect, 36f, 36f, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(lineIconBitmap, null, iconRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
        } else {
            val lineBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentInt }
            canvas.drawRoundRect(iconRect, 36f, 36f, lineBadgePaint)
            val badgeText = snapshot.favoriteLine?.lineRef ?: "BUS"
            val badgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(exo2, Typeface.BOLD)
                textSize = if (badgeText.length > 3) 34f else 52f
                color = accentTextInt
                textAlign = Paint.Align.CENTER
            }
            val bounds = Rect()
            badgePaint.getTextBounds(badgeText, 0, badgeText.length, bounds)
            canvas.drawText(badgeText, iconRect.centerX(), iconRect.centerY() - bounds.exactCenterY(), badgePaint)
        }

        val sectionLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(exo2, Typeface.BOLD)
            textSize = 24f
            color = ColorUtils.blendARGB(accentInt, android.graphics.Color.WHITE, 0.5f)
            letterSpacing = 0.08f
        }
        canvas.drawText("MA LIGNE FAVORITE", 276f, 434f, sectionLabelPaint)

        val favLineTitle = snapshot.favoriteLine?.lineName ?: "En attente de trajets"
        val favLineTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(exo2, Typeface.BOLD)
            textSize = 48f
            color = android.graphics.Color.WHITE
        }
        val ellipsizedLineTitle = TextUtils.ellipsize(favLineTitle, favLineTitlePaint, 690f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(ellipsizedLineTitle, 276f, 492f, favLineTitlePaint)

        val favLineSub = snapshot.favoriteLine?.let {
            "${it.count} passage${if (it.count > 1) "s" else ""} consulté${if (it.count > 1) "s" else ""}"
        } ?: "Ouvrez vos arrêts pour alimenter vos stats"
        val mutedTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = ubuntu
            textSize = 28f
            color = android.graphics.Color.parseColor("#CBD5E1")
        }
        canvas.drawText(favLineSub, 276f, 536f, mutedTextPaint)

        // 4. Grille 2x2 des métriques clés
        val tileGap = 24f
        val tileWidth = (WIDTH - 144f - tileGap) / 2f
        val tileHeight = 228f
        val row1Top = 612f
        val row2Top = row1Top + tileHeight + tileGap

        val formattedCumulativeDelay = formatSignedMinutes(snapshot.cumulativeDelayMinutes)
        val topStopName = snapshot.topStops.firstOrNull()?.stopName ?: "Aucun arrêt"
        val topStopCount = snapshot.topStops.firstOrNull()?.count ?: 0

        drawMetricTile(
            canvas = canvas,
            rect = RectF(72f, row1Top, 72f + tileWidth, row1Top + tileHeight),
            label = "OUVERTURES",
            value = snapshot.totalOpenings.toString(),
            subtitle = "consultations de l'appli",
            accentInt = accentInt,
            exo2 = exo2,
            ubuntu = ubuntu
        )

        drawMetricTile(
            canvas = canvas,
            rect = RectF(72f + tileWidth + tileGap, row1Top, WIDTH - 72f, row1Top + tileHeight),
            label = "CRÉNEAU FAVORI",
            value = snapshot.favoriteTimeSlot.shortLabel,
            subtitle = snapshot.favoriteTimeSlot.peakDayLabel ?: "Moment le plus actif",
            accentInt = accentInt,
            exo2 = exo2,
            ubuntu = ubuntu
        )

        drawMetricTile(
            canvas = canvas,
            rect = RectF(72f, row2Top, 72f + tileWidth, row2Top + tileHeight),
            label = "ARRÊT NUMÉRO 1",
            value = topStopName,
            subtitle = if (topStopCount > 0) "$topStopCount visite${if (topStopCount > 1) "s" else ""}" else "Aucune visite",
            accentInt = accentInt,
            exo2 = exo2,
            ubuntu = ubuntu,
            smallerValueIfLong = true
        )

        drawMetricTile(
            canvas = canvas,
            rect = RectF(72f + tileWidth + tileGap, row2Top, WIDTH - 72f, row2Top + tileHeight),
            label = "RETARD CUMULÉ",
            value = formattedCumulativeDelay,
            subtitle = "Retard max : +${snapshot.maxDelayMinutes} min",
            accentInt = accentInt,
            exo2 = exo2,
            ubuntu = ubuntu
        )

        // 5. Top 3 arrêts en bas
        val podiumTop = row2Top + tileHeight + 30f
        val podiumRect = RectF(72f, podiumTop, WIDTH - 72f, 1300f)
        val tileBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#161F33")
        }
        val tileBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#2A3856")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(podiumRect, 32f, 32f, tileBgPaint)
        canvas.drawRoundRect(podiumRect, 32f, 32f, tileBorderPaint)

        canvas.drawText("TOP 3 DES ARRÊTS", 108f, podiumTop + 54f, sectionLabelPaint)

        val stopsToDraw = snapshot.topStops.take(3)
        if (stopsToDraw.isEmpty()) {
            canvas.drawText("Aucun arrêt enregistré pour cette année", 108f, podiumTop + 124f, mutedTextPaint)
        } else {
            val rankColors = listOf("#FACC15", "#38BDF8", "#FB923C")
            stopsToDraw.forEachIndexed { idx, stop ->
                val yBase = podiumTop + 108f + idx * 54f
                val rankPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create(exo2, Typeface.BOLD)
                    textSize = 30f
                    color = android.graphics.Color.parseColor(rankColors.getOrElse(idx) { "#94A3B8" })
                }
                canvas.drawText("#${idx + 1}", 108f, yBase, rankPaint)

                val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create(ubuntu, Typeface.BOLD)
                    textSize = 30f
                    color = android.graphics.Color.WHITE
                }
                val clippedName = TextUtils.ellipsize(stop.stopName, namePaint, 620f, TextUtils.TruncateAt.END).toString()
                canvas.drawText(clippedName, 176f, yBase, namePaint)

                val countPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = Typeface.create(exo2, Typeface.BOLD)
                    textSize = 26f
                    color = android.graphics.Color.parseColor("#CBD5E1")
                    textAlign = Paint.Align.RIGHT
                }
                canvas.drawText("${stop.count}×", WIDTH - 108f, yBase, countPaint)
            }
        }

        // 6. Pied de carte
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = ubuntu
            textSize = 24f
            color = android.graphics.Color.parseColor("#94A3B8")
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(
            "Réseau Idelis • Mon Fébus",
            WIDTH / 2f,
            1376f,
            footerPaint
        )

        return bitmap
    }

    private fun drawMetricTile(
        canvas: Canvas,
        rect: RectF,
        label: String,
        value: String,
        subtitle: String,
        accentInt: Int,
        exo2: Typeface,
        ubuntu: Typeface,
        smallerValueIfLong: Boolean = false
    ) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#161F33")
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#2A3856")
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        canvas.drawRoundRect(rect, 30f, 30f, bgPaint)
        canvas.drawRoundRect(rect, 30f, 30f, borderPaint)

        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(exo2, Typeface.BOLD)
            textSize = 22f
            color = ColorUtils.blendARGB(accentInt, android.graphics.Color.WHITE, 0.5f)
            letterSpacing = 0.06f
        }
        canvas.drawText(label, rect.left + 30f, rect.top + 48f, labelPaint)

        val valueTextSize = when {
            smallerValueIfLong && value.length > 14 -> 34f
            value.length > 10 -> 44f
            else -> 58f
        }
        val valuePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(exo2, Typeface.BOLD)
            textSize = valueTextSize
            color = android.graphics.Color.WHITE
        }
        val maxValWidth = rect.width() - 60f
        val clippedValue = TextUtils.ellipsize(value, valuePaint, maxValWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(clippedValue, rect.left + 30f, rect.top + 128f, valuePaint)

        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = ubuntu
            textSize = 24f
            color = android.graphics.Color.parseColor("#94A3B8")
        }
        val clippedSub = TextUtils.ellipsize(subtitle, subPaint, maxValWidth, TextUtils.TruncateAt.END).toString()
        canvas.drawText(clippedSub, rect.left + 30f, rect.top + 186f, subPaint)
    }

    internal fun formatSignedMinutes(minutes: Int): String {
        return when {
            minutes > 0 -> "+$minutes min"
            minutes < 0 -> "$minutes min"
            else -> "0 min"
        }
    }

    private fun parseColorInt(rawHex: String?, fallback: Int): Int {
        if (rawHex.isNullOrBlank()) return fallback
        return try {
            val clean = rawHex.trim().removePrefix("#")
            android.graphics.Color.parseColor("#$clean")
        } catch (_: Exception) {
            fallback
        }
    }
}
