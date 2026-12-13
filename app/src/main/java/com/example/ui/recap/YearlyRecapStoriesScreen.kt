package com.example.ui.recap

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.RankedLineStat
import com.example.data.model.RankedStopStat
import com.example.data.model.YearComparisonSummary
import com.example.data.model.YearlyRecapPresentation
import com.example.data.model.YearlyRecapSnapshot
import com.example.ui.components.IdelisLineIconBadge
import com.example.ui.theme.IdelisGold
import com.example.ui.theme.IdelisL5Cyan
import com.example.ui.theme.IdelisT1Blue
import com.example.ui.theme.IdelisT2Orange
import com.example.ui.theme.IdelisT3Green
import com.example.ui.theme.IdelisT4Purple
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

enum class RecapSlideType {
    OPENINGS_AND_TIME_SLOT,
    TOP_STOPS,
    FAVORITE_LINE,
    CUMULATIVE_DELAY,
    YEAR_COMPARISON,
    FINAL_SUMMARY_CARD
}

private const val STORY_DURATION_MS = 6500L

@Composable
fun YearlyRecapStoriesScreen(
    presentation: YearlyRecapPresentation,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snapshot = presentation.snapshot
    val comparison = presentation.comparison

    val slides = remember(comparison != null) {
        buildList {
            add(RecapSlideType.OPENINGS_AND_TIME_SLOT)
            add(RecapSlideType.TOP_STOPS)
            add(RecapSlideType.FAVORITE_LINE)
            add(RecapSlideType.CUMULATIVE_DELAY)
            if (comparison != null) {
                add(RecapSlideType.YEAR_COMPARISON)
            }
            add(RecapSlideType.FINAL_SUMMARY_CARD)
        }
    }

    var currentIndex by remember(snapshot.year) { mutableIntStateOf(0) }
    var navigationDirection by remember { mutableIntStateOf(1) }
    var isHolding by remember { mutableStateOf(false) }
    var isSharingImage by remember { mutableStateOf(false) }
    var shareFeedback by remember { mutableStateOf<String?>(null) }

    val progressAnim = remember { Animatable(0f) }

    BackHandler {
        onDismiss()
    }

    val favoriteLineColor = remember(snapshot.favoriteLine?.colorHex) {
        parseComposeColor(snapshot.favoriteLine?.colorHex, IdelisGold)
    }

    val activeSlide = slides[currentIndex.coerceIn(0, slides.lastIndex)]

    val slidePrimaryAccent by animateColorAsState(
        targetValue = when (activeSlide) {
            RecapSlideType.OPENINGS_AND_TIME_SLOT -> IdelisT1Blue
            RecapSlideType.TOP_STOPS -> IdelisT3Green
            RecapSlideType.FAVORITE_LINE -> favoriteLineColor
            RecapSlideType.CUMULATIVE_DELAY -> when {
                snapshot.cumulativeDelayMinutes > 0 -> IdelisT2Orange
                snapshot.cumulativeDelayMinutes < 0 -> IdelisL5Cyan
                else -> IdelisT3Green
            }
            RecapSlideType.YEAR_COMPARISON -> IdelisT4Purple
            RecapSlideType.FINAL_SUMMARY_CARD -> favoriteLineColor
        },
        animationSpec = tween(durationMillis = 480),
        label = "recap_slide_accent"
    )

    val slideSecondaryAccent by animateColorAsState(
        targetValue = when (activeSlide) {
            RecapSlideType.OPENINGS_AND_TIME_SLOT -> IdelisL5Cyan
            RecapSlideType.TOP_STOPS -> IdelisGold
            RecapSlideType.FAVORITE_LINE -> IdelisT1Blue
            RecapSlideType.CUMULATIVE_DELAY -> IdelisT4Purple
            RecapSlideType.YEAR_COMPARISON -> IdelisT1Blue
            RecapSlideType.FINAL_SUMMARY_CARD -> IdelisT1Blue
        },
        animationSpec = tween(durationMillis = 480),
        label = "recap_slide_secondary_accent"
    )

    fun goNext() {
        if (currentIndex < slides.lastIndex) {
            navigationDirection = 1
            currentIndex += 1
        }
    }

    fun goPrevious() {
        if (currentIndex > 0) {
            navigationDirection = -1
            currentIndex -= 1
        } else {
            scope.launch {
                progressAnim.snapTo(0f)
            }
        }
    }

    // Réinitialise et lance la barre de progression de la slide active
    LaunchedEffect(currentIndex, activeSlide, isHolding, isSharingImage) {
        if (activeSlide == RecapSlideType.FINAL_SUMMARY_CARD) {
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing)
            )
            return@LaunchedEffect
        }
        if (progressAnim.value >= 1f || progressAnim.value < 0f) {
            progressAnim.snapTo(0f)
        }
        while (isActive && !isHolding && !isSharingImage && currentIndex < slides.lastIndex) {
            val remainingFraction = (1f - progressAnim.value).coerceIn(0f, 1f)
            val duration = (STORY_DURATION_MS * remainingFraction).toInt().coerceAtLeast(100)
            progressAnim.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = duration, easing = LinearEasing)
            )
            if (progressAnim.value >= 0.999f && !isHolding && currentIndex < slides.lastIndex) {
                navigationDirection = 1
                currentIndex += 1
                progressAnim.snapTo(0f)
            }
        }
    }

    LaunchedEffect(currentIndex) {
        progressAnim.snapTo(0f)
        shareFeedback = null
    }

    var dragAccumulated by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("yearly_recap_stories_screen")
            .drawBehind {
                // Fond sombre profond teinté par la couleur de la slide / ligne de bus
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF0A0E17),
                            Color(0xFF0F172A),
                            Color(0xFF080B12)
                        )
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            slidePrimaryAccent.copy(alpha = 0.34f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.85f, size.height * 0.16f),
                        radius = size.maxDimension * 0.55f
                    )
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            slideSecondaryAccent.copy(alpha = 0.22f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.12f, size.height * 0.82f),
                        radius = size.maxDimension * 0.50f
                    )
                )
                // Courbe graphique façon tracé de réseau de bus
                val path = Path().apply {
                    moveTo(-40f, size.height * 0.78f)
                    cubicTo(
                        size.width * 0.28f, size.height * 0.70f,
                        size.width * 0.68f, size.height * 0.90f,
                        size.width + 40f, size.height * 0.75f
                    )
                }
                drawPath(
                    path = path,
                    color = slidePrimaryAccent.copy(alpha = 0.20f),
                    style = Stroke(width = 6f, cap = StrokeCap.Round)
                )
            }
    ) {
        // Couche interactive plein écran : tap gauche / tap droite + glissement horizontal + appui prolongé pour pause
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag("recap_story_stage")
                .pointerInput(currentIndex, slides.size) {
                    detectTapGestures(
                        onPress = {
                            isHolding = true
                            try {
                                tryAwaitRelease()
                            } finally {
                                isHolding = false
                            }
                        },
                        onTap = { offset ->
                            if (offset.x < size.width * 0.35f) {
                                goPrevious()
                            } else {
                                goNext()
                            }
                        }
                    )
                }
                .pointerInput(currentIndex, slides.size) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragAccumulated = 0f },
                        onHorizontalDrag = { _, dragAmount -> dragAccumulated += dragAmount },
                        onDragEnd = {
                            if (dragAccumulated > 90f) {
                                goPrevious()
                            } else if (dragAccumulated < -90f) {
                                goNext()
                            }
                            dragAccumulated = 0f
                        }
                    )
                }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
            // 1. Barres de progression en haut
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .testTag("recap_progress_bars"),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                slides.forEachIndexed { index, _ ->
                    val fillFraction = when {
                        index < currentIndex -> 1f
                        index == currentIndex -> progressAnim.value.coerceIn(0f, 1f)
                        else -> 0f
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.26f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(fillFraction)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 2. En-tête : titre année + bouton fermer (>= 48dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(slidePrimaryAccent.copy(alpha = 0.28f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "MON FÉBUS WRAPPED • ${snapshot.year}",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp
                            )
                        )
                        Text(
                            text = if (presentation.isCurrentYear) {
                                "Année en cours"
                            } else {
                                "Récapitulatif archivé"
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Color.White.copy(alpha = 0.68f)
                            )
                        )
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("recap_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Fermer le récap",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }

            // 3. Contenu animé de la slide active
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .widthIn(max = 620.dp),
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = activeSlide,
                    transitionSpec = {
                        val slideIn = slideInHorizontally(tween(280)) { fullWidth ->
                            if (navigationDirection >= 0) fullWidth / 4 else -fullWidth / 4
                        } + fadeIn(tween(260))
                        val slideOut = slideOutHorizontally(tween(220)) { fullWidth ->
                            if (navigationDirection >= 0) -fullWidth / 5 else fullWidth / 5
                        } + fadeOut(tween(180))
                        slideIn togetherWith slideOut
                    },
                    label = "recap_slide_transition"
                ) { slide ->
                    when (slide) {
                        RecapSlideType.OPENINGS_AND_TIME_SLOT -> SlideOpeningsAndTimeSlot(
                            snapshot = snapshot,
                            accentColor = slidePrimaryAccent
                        )
                        RecapSlideType.TOP_STOPS -> SlideTopStops(
                            snapshot = snapshot,
                            accentColor = slidePrimaryAccent
                        )
                        RecapSlideType.FAVORITE_LINE -> SlideFavoriteLine(
                            snapshot = snapshot,
                            accentColor = favoriteLineColor
                        )
                        RecapSlideType.CUMULATIVE_DELAY -> SlideCumulativeDelay(
                            snapshot = snapshot,
                            accentColor = slidePrimaryAccent
                        )
                        RecapSlideType.YEAR_COMPARISON -> comparison?.let { comp ->
                            SlideYearComparison(
                                comparison = comp,
                                accentColor = slidePrimaryAccent
                            )
                        }
                        RecapSlideType.FINAL_SUMMARY_CARD -> SlideFinalSummaryCard(
                            presentation = presentation,
                            favoriteLineColor = favoriteLineColor,
                            isSharing = isSharingImage,
                            shareFeedback = shareFeedback,
                            onShareClick = {
                                if (!isSharingImage) {
                                    isSharingImage = true
                                    shareFeedback = null
                                    scope.launch {
                                        val res = RecapShareImageGenerator.generateAndShare(context, presentation)
                                        isSharingImage = false
                                        shareFeedback = if (res.isSuccess) {
                                            "Image prête au partage"
                                        } else {
                                            "Impossible de partager : ${res.exceptionOrNull()?.localizedMessage ?: "erreur"}"
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }

            // 4. Indication discrète de navigation en bas
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 620.dp)
                    .padding(top = 6.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (currentIndex > 0) "‹ Tap gauche : précédent" else " ",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.55f)
                    )
                )
                Text(
                    text = "${currentIndex + 1} / ${slides.size}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.72f),
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = if (currentIndex < slides.lastIndex) "Tap droite : suivant ›" else " ",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.55f)
                    )
                )
            }
            }
        }
    }
}

@Composable
private fun SlideOpeningsAndTimeSlot(
    snapshot: YearlyRecapSnapshot,
    accentColor: Color
) {
    var visible by remember(snapshot.year) { mutableStateOf(false) }
    LaunchedEffect(snapshot.year) {
        visible = true
    }

    val animatedOpenings by animateIntAsState(
        targetValue = if (visible) snapshot.totalOpenings else 0,
        animationSpec = tween(durationMillis = 850, easing = FastOutSlowInEasing),
        label = "openings_counter"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 18.dp, horizontal = 4.dp)
            .testTag("recap_slide_1"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(320)) + slideInVertically(tween(350)) { 36 }
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                StoryPillBadge(
                    text = "VOTRE RYTHME ${snapshot.year}",
                    accentColor = accentColor
                )
                Spacer(modifier = Modifier.height(18.dp))
                Text(
                    text = animatedOpenings.toString(),
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = 74.sp,
                        lineHeight = 80.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (snapshot.totalOpenings <= 1) {
                        "ouverture de Mon Fébus"
                    } else {
                        "ouvertures de Mon Fébus"
                    },
                    style = MaterialTheme.typography.titleLarge.copy(
                        color = Color.White.copy(alpha = 0.88f),
                        fontWeight = FontWeight.SemiBold
                    ),
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(420, delayMillis = 140)) + slideInVertically(
                spring(dampingRatio = Spring.DampingRatioLowBouncy)
            ) { 48 }
        ) {
            StoryGlassCard(accentColor = accentColor) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(accentColor.copy(alpha = 0.25f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AccessTime,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "CRÉNEAU HORAIRE FAVORI",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = accentColor.blendWithWhite(0.45f),
                                fontWeight = FontWeight.Bold
                            )
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = snapshot.favoriteTimeSlot.label,
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        )
                        snapshot.favoriteTimeSlot.peakDayLabel?.let { dayLabel ->
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Jour le plus actif : $dayLabel",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = Color.White.copy(alpha = 0.78f)
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                HourlyDistributionChart(
                    hourlyCounts = snapshot.hourlyDistribution,
                    peakHour = snapshot.favoriteTimeSlot.peakHour,
                    accentColor = accentColor
                )
            }
        }
    }
}

@Composable
private fun HourlyDistributionChart(
    hourlyCounts: List<Int>,
    peakHour: Int,
    accentColor: Color
) {
    val maxCount = (hourlyCounts.maxOrNull() ?: 0).coerceAtLeast(1)
    Column(modifier = Modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
        ) {
            val barCount = 24
            val gap = 4.dp.toPx()
            val barWidth = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(2f)
            for (h in 0 until barCount) {
                val count = hourlyCounts.getOrElse(h) { 0 }
                val ratio = if (count > 0) (count.toFloat() / maxCount.toFloat()).coerceIn(0.14f, 1f) else 0.08f
                val barHeight = size.height * ratio
                val left = h * (barWidth + gap)
                val top = size.height - barHeight
                val isPeak = h == peakHour && count > 0
                drawRoundRect(
                    color = when {
                        isPeak -> accentColor.blendWithWhite(0.25f)
                        count > 0 -> Color.White.copy(alpha = 0.55f)
                        else -> Color.White.copy(alpha = 0.14f)
                    },
                    topLeft = Offset(left, top),
                    size = Size(barWidth, barHeight),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("00h", "06h", "12h", "18h", "23h").forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 10.sp
                    )
                )
            }
        }
    }
}

@Composable
private fun SlideTopStops(
    snapshot: YearlyRecapSnapshot,
    accentColor: Color
) {
    var visible by remember(snapshot.year) { mutableStateOf(false) }
    LaunchedEffect(snapshot.year) { visible = true }

    val topStops = snapshot.topStops
    val firstStop = topStops.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 18.dp, horizontal = 4.dp)
            .testTag("recap_slide_2"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(300)) + slideInVertically(tween(320)) { 30 }
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                StoryPillBadge(
                    text = "VOTRE ARRÊT NUMÉRO 1",
                    accentColor = accentColor
                )
                Spacer(modifier = Modifier.height(16.dp))
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(IdelisGold.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = IdelisGold,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = firstStop?.stopName ?: "Aucun arrêt consulté",
                    style = MaterialTheme.typography.headlineLarge.copy(
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (firstStop != null) {
                        "${firstStop.count} consultation${if (firstStop.count > 1) "s" else ""} cette année"
                    } else {
                        "Sélectionnez un arrêt pour commencer le suivi"
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = Color.White.copy(alpha = 0.78f)
                    ),
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(380, delayMillis = 150)) + slideInVertically(tween(380)) { 42 }
        ) {
            StoryGlassCard(accentColor = accentColor) {
                Text(
                    text = "TOP 3 DES ARRÊTS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = accentColor.blendWithWhite(0.45f),
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(modifier = Modifier.height(12.dp))
                if (topStops.isEmpty()) {
                    Text(
                        text = "Aucun arrêt enregistré pour cette année.",
                        style = MaterialTheme.typography.bodyMedium.copy(color = Color.White.copy(alpha = 0.75f))
                    )
                } else {
                    val maxCount = (topStops.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
                    val podiumColors = listOf(IdelisGold, IdelisL5Cyan, IdelisT2Orange)
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        topStops.forEachIndexed { idx, stop ->
                            StopRankingRow(
                                rank = idx + 1,
                                stop = stop,
                                ratio = (stop.count.toFloat() / maxCount.toFloat()).coerceIn(0.15f, 1f),
                                barColor = podiumColors.getOrElse(idx) { accentColor }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StopRankingRow(
    rank: Int,
    stop: RankedStopStat,
    ratio: Float,
    barColor: Color
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(barColor.copy(alpha = 0.24f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "#$rank",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = barColor,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stop.stopName,
                    style = MaterialTheme.typography.titleSmall.copy(
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "${stop.count}×",
                style = MaterialTheme.typography.labelLarge.copy(
                    color = Color.White.copy(alpha = 0.85f),
                    fontWeight = FontWeight.Bold
                )
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.12f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(ratio)
                    .clip(RoundedCornerShape(999.dp))
                    .background(barColor)
            )
        }
    }
}

@Composable
private fun SlideFavoriteLine(
    snapshot: YearlyRecapSnapshot,
    accentColor: Color
) {
    var visible by remember(snapshot.year) { mutableStateOf(false) }
    LaunchedEffect(snapshot.year) { visible = true }

    val favoriteLine = snapshot.favoriteLine

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 18.dp, horizontal = 4.dp)
            .testTag("recap_slide_3"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(300)) + scaleIn(
                initialScale = 0.88f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy)
            )
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                StoryPillBadge(
                    text = "VOTRE LIGNE FAVORITE",
                    accentColor = accentColor
                )
                Spacer(modifier = Modifier.height(22.dp))

                // Carte colorée aux couleurs officielles de la ligne
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = accentColor.copy(alpha = 0.22f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, accentColor.copy(alpha = 0.65f), RoundedCornerShape(28.dp))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (favoriteLine != null) {
                            IdelisLineIconBadge(
                                lineRef = favoriteLine.lineRef,
                                iconUrl = favoriteLine.iconUrl,
                                routeColor = accentColor,
                                routeTextColor = parseComposeColor(favoriteLine.textColorHex, Color.White),
                                size = 96.dp,
                                contentDescription = "Badge ligne ${favoriteLine.lineRef}"
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            Text(
                                text = favoriteLine.lineName,
                                style = MaterialTheme.typography.headlineLarge.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                ),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "${favoriteLine.count} passage${if (favoriteLine.count > 1) "s" else ""} suivi${if (favoriteLine.count > 1) "s" else ""} cette année",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    color = Color.White.copy(alpha = 0.86f)
                                ),
                                textAlign = TextAlign.Center
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(accentColor.copy(alpha = 0.35f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DirectionsBus,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(42.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Aucune ligne enregistrée",
                                style = MaterialTheme.typography.headlineSmall.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                ),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Consultez les prochains bus à votre arrêt pour découvrir votre ligne n° 1.",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = Color.White.copy(alpha = 0.78f)
                                ),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }

        val secondaryLines = snapshot.topLines.drop(1)
        if (secondaryLines.isNotEmpty()) {
            Spacer(modifier = Modifier.height(20.dp))
            AnimatedVisibility(
                visible = visible,
                enter = fadeIn(tween(380, delayMillis = 160)) + slideInVertically(tween(360)) { 32 }
            ) {
                StoryGlassCard(accentColor = accentColor) {
                    Text(
                        text = "AUTRES LIGNES FRÉQUENTÉES",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = accentColor.blendWithWhite(0.45f),
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        secondaryLines.forEachIndexed { idx, line ->
                            val lineColor = parseComposeColor(line.colorHex, IdelisT1Blue)
                            val lineTextColor = parseComposeColor(line.textColorHex, Color.White)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#${idx + 2}",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = Color.White.copy(alpha = 0.7f),
                                        fontWeight = FontWeight.Bold
                                    ),
                                    modifier = Modifier.width(30.dp)
                                )
                                IdelisLineIconBadge(
                                    lineRef = line.lineRef,
                                    iconUrl = line.iconUrl,
                                    routeColor = lineColor,
                                    routeTextColor = lineTextColor,
                                    size = 34.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = line.lineName,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${line.count}×",
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        color = Color.White.copy(alpha = 0.85f)
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideCumulativeDelay(
    snapshot: YearlyRecapSnapshot,
    accentColor: Color
) {
    var visible by remember(snapshot.year) { mutableStateOf(false) }
    LaunchedEffect(snapshot.year) { visible = true }

    val animatedMinutes by animateIntAsState(
        targetValue = if (visible) snapshot.cumulativeDelayMinutes else 0,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "cumulative_delay_counter"
    )

    val formattedValue = when {
        animatedMinutes > 0 -> "+$animatedMinutes min"
        animatedMinutes < 0 -> "$animatedMinutes min"
        else -> "0 min"
    }

    val headlineComment = when {
        snapshot.delayObservationsCount == 0 -> "Aucun passage temps réel observé pour le moment."
        snapshot.cumulativeDelayMinutes > 0 -> "Au total, vos bus ont cumulé $formattedValue de retard net."
        snapshot.cumulativeDelayMinutes < 0 -> "Bonne surprise : vos bus ont cumulé ${abs(snapshot.cumulativeDelayMinutes)} min d'avance nette !"
        else -> "Équilibre parfait : les retards et avances se sont exactement compensés."
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 18.dp, horizontal = 4.dp)
            .testTag("recap_slide_4"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(300)) + slideInVertically(tween(340)) { 36 }
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                StoryPillBadge(
                    text = "RETARD CUMULÉ ${snapshot.year}",
                    accentColor = accentColor
                )
                Spacer(modifier = Modifier.height(18.dp))
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(accentColor.copy(alpha = 0.24f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = formattedValue,
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = 60.sp,
                        lineHeight = 68.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    ),
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = headlineComment,
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = Color.White.copy(alpha = 0.88f),
                        fontWeight = FontWeight.Medium
                    ),
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(400, delayMillis = 150)) + slideInVertically(tween(380)) { 40 }
        ) {
            StoryGlassCard(accentColor = accentColor) {
                Text(
                    text = "DÉTAIL DES OBSERVATIONS TEMPS RÉEL",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = accentColor.blendWithWhite(0.45f),
                        fontWeight = FontWeight.Bold
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Chaque minute de retard s'ajoute, chaque minute d'avance est déduite.",
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = Color.White.copy(alpha = 0.72f)
                    )
                )
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    DelayStatBox(
                        label = "Retard max",
                        value = "+${snapshot.maxDelayMinutes} min",
                        tint = IdelisT2Orange,
                        modifier = Modifier.weight(1f)
                    )
                    DelayStatBox(
                        label = "En retard",
                        value = "${snapshot.delayedCount}",
                        tint = Color(0xFFF87171),
                        modifier = Modifier.weight(1f)
                    )
                    DelayStatBox(
                        label = "À l'heure",
                        value = "${snapshot.onTimeCount}",
                        tint = Color(0xFF4ADE80),
                        modifier = Modifier.weight(1f)
                    )
                    DelayStatBox(
                        label = "En avance",
                        value = "${snapshot.earlyCount}",
                        tint = IdelisL5Cyan,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun DelayStatBox(
    label: String,
    value: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                color = tint,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = Color.White.copy(alpha = 0.72f),
                fontSize = 10.sp
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SlideYearComparison(
    comparison: YearComparisonSummary,
    accentColor: Color
) {
    var visible by remember(comparison.currentYear) { mutableStateOf(false) }
    LaunchedEffect(comparison.currentYear) { visible = true }

    val openingsPercentText = comparison.openingsPercentChange?.let { pct ->
        if (pct > 0) "+$pct %" else "$pct %"
    }
    val openingsDiffText = when {
        comparison.openingsDelta > 0 -> "+${comparison.openingsDelta} ouvertures"
        comparison.openingsDelta < 0 -> "${comparison.openingsDelta} ouvertures"
        else -> "Identique à ${comparison.previousYear}"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 18.dp, horizontal = 4.dp)
            .testTag("recap_slide_5"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(300)) + slideInVertically(tween(340)) { 34 }
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                StoryPillBadge(
                    text = "${comparison.previousYear} VS ${comparison.currentYear}",
                    accentColor = accentColor
                )
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Votre année en évolution",
                    style = MaterialTheme.typography.headlineMedium.copy(
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    ),
                    textAlign = TextAlign.Center
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(380, delayMillis = 120)) + slideInVertically(tween(380)) { 36 }
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // 1. Évolution des ouvertures
                StoryGlassCard(accentColor = accentColor) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "OUVERTURES DE L'APPLICATION",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = accentColor.blendWithWhite(0.45f),
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = openingsPercentText ?: openingsDiffText,
                                style = MaterialTheme.typography.headlineMedium.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            Text(
                                text = "${comparison.previousOpenings} (${comparison.previousYear}) ➔ ${comparison.currentOpenings} (${comparison.currentYear}) • $openingsDiffText",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = Color.White.copy(alpha = 0.78f)
                                )
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(
                                    if (comparison.openingsDelta >= 0) {
                                        Color(0xFF4ADE80).copy(alpha = 0.2f)
                                    } else {
                                        IdelisT2Orange.copy(alpha = 0.2f)
                                    }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (comparison.openingsDelta >= 0) {
                                    Icons.AutoMirrored.Filled.TrendingUp
                                } else {
                                    Icons.AutoMirrored.Filled.TrendingDown
                                },
                                contentDescription = null,
                                tint = if (comparison.openingsDelta >= 0) Color(0xFF4ADE80) else IdelisT2Orange
                            )
                        }
                    }
                }

                // 2. Arrêt favori
                StoryGlassCard(accentColor = accentColor) {
                    Text(
                        text = "ARRÊT FAVORI",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = accentColor.blendWithWhite(0.45f),
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val prevStopName = comparison.previousFavoriteStop?.stopName ?: "—"
                    val currStopName = comparison.currentFavoriteStop?.stopName ?: "—"
                    if (comparison.stopChanged) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SwapHoriz,
                                contentDescription = null,
                                tint = IdelisGold,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = "$prevStopName ➔ $currStopName",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Nouveau repère cette année !",
                            style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.76f))
                        )
                    } else {
                        Text(
                            text = currStopName,
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = Color.White,
                                fontWeight = FontWeight.Bold
                            )
                        )
                        Text(
                            text = "Fidèle au même arrêt qu'en ${comparison.previousYear}",
                            style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.76f))
                        )
                    }
                }

                // 3. Ligne favorite
                StoryGlassCard(accentColor = accentColor) {
                    Text(
                        text = "LIGNE FAVORITE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = accentColor.blendWithWhite(0.45f),
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    val prevLine = comparison.previousFavoriteLine
                    val currLine = comparison.currentFavoriteLine
                    if (comparison.lineChanged && prevLine != null && currLine != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            LineMiniPill(line = prevLine)
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.size(18.dp)
                            )
                            LineMiniPill(line = currLine)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Changement de ligne n° 1 entre ${comparison.previousYear} et ${comparison.currentYear}",
                            style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.76f))
                        )
                    } else if (currLine != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            LineMiniPill(line = currLine)
                            Text(
                                text = "Toujours votre n° 1 depuis ${comparison.previousYear}",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = Color.White.copy(alpha = 0.88f),
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                    } else {
                        Text(
                            text = "Pas assez de trajets comparables sur la ligne.",
                            style = MaterialTheme.typography.bodySmall.copy(color = Color.White.copy(alpha = 0.76f))
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LineMiniPill(line: RankedLineStat) {
    val bg = parseComposeColor(line.colorHex, IdelisGold)
    val fg = parseComposeColor(line.textColorHex, Color.White)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.1f))
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        IdelisLineIconBadge(
            lineRef = line.lineRef,
            iconUrl = line.iconUrl,
            routeColor = bg,
            routeTextColor = fg,
            size = 28.dp
        )
        Text(
            text = line.lineName,
            style = MaterialTheme.typography.labelLarge.copy(
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        )
    }
}

@Composable
private fun SlideFinalSummaryCard(
    presentation: YearlyRecapPresentation,
    favoriteLineColor: Color,
    isSharing: Boolean,
    shareFeedback: String?,
    onShareClick: () -> Unit
) {
    val snapshot = presentation.snapshot
    var visible by remember(snapshot.year) { mutableStateOf(false) }
    LaunchedEffect(snapshot.year) { visible = true }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp, horizontal = 4.dp)
            .testTag("recap_slide_6"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(350)) + scaleIn(
                initialScale = 0.92f,
                animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy)
            )
        ) {
            // Carte récapitulative façon Spotify Wrapped
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Color(0xFF101829),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(
                        width = 1.5.dp,
                        brush = Brush.linearGradient(
                            colors = listOf(
                                favoriteLineColor.copy(alpha = 0.85f),
                                IdelisT1Blue.copy(alpha = 0.65f)
                            )
                        ),
                        shape = RoundedCornerShape(24.dp)
                    )
                    .testTag("recap_final_summary_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    favoriteLineColor.copy(alpha = 0.22f),
                                    Color(0xFF0E1525)
                                )
                            )
                        )
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "MON FÉBUS • ${snapshot.year}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = favoriteLineColor.blendWithWhite(0.4f),
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                            )
                            Text(
                                text = "Mon Récap de l'année",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.EmojiEvents,
                            contentDescription = null,
                            tint = IdelisGold,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    // Bandeau Ligne Favorite
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = favoriteLineColor.copy(alpha = 0.20f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, favoriteLineColor.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val favLine = snapshot.favoriteLine
                            if (favLine != null) {
                                IdelisLineIconBadge(
                                    lineRef = favLine.lineRef,
                                    iconUrl = favLine.iconUrl,
                                    routeColor = favoriteLineColor,
                                    routeTextColor = parseComposeColor(favLine.textColorHex, Color.White),
                                    size = 48.dp
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(favoriteLineColor.copy(alpha = 0.4f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DirectionsBus,
                                        contentDescription = null,
                                        tint = Color.White
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "LIGNE FAVORITE",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = Color.White.copy(alpha = 0.72f),
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Text(
                                    text = snapshot.favoriteLine?.lineName ?: "En attente de trajets",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    // Grille 2x2 des chiffres clés
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SummaryGridCell(
                            label = "OUVERTURES",
                            value = snapshot.totalOpenings.toString(),
                            modifier = Modifier.weight(1f)
                        )
                        SummaryGridCell(
                            label = "CRÉNEAU FAVORI",
                            value = snapshot.favoriteTimeSlot.shortLabel,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        SummaryGridCell(
                            label = "ARRÊT N° 1",
                            value = snapshot.topStops.firstOrNull()?.stopName ?: "—",
                            modifier = Modifier.weight(1f)
                        )
                        SummaryGridCell(
                            label = "RETARD CUMULÉ",
                            value = RecapShareImageGenerator.formatSignedMinutes(snapshot.cumulativeDelayMinutes),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Top 3 arrêts résumé
                    if (snapshot.topStops.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = 0.06f))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "TOP 3 DES ARRÊTS",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = Color.White.copy(alpha = 0.65f),
                                    fontWeight = FontWeight.Bold
                                )
                            )
                            snapshot.topStops.take(3).forEachIndexed { idx, stop ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "#${idx + 1}  ${stop.stopName}",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = Color.White,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${stop.count}×",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = Color.White.copy(alpha = 0.78f),
                                            fontWeight = FontWeight.Bold
                                        )
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "Réseau Idelis • Pau Béarn Pyrénées",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color.White.copy(alpha = 0.52f)
                        ),
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = onShareClick,
            enabled = !isSharing,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = favoriteLineColor,
                contentColor = parseComposeColor(snapshot.favoriteLine?.textColorHex, Color.White)
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("recap_share_image_button")
        ) {
            if (isSharing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = parseComposeColor(snapshot.favoriteLine?.textColorHex, Color.White)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Génération de l'image...",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            } else {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Partager l'image",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }

        if (!shareFeedback.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = shareFeedback,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = Color.White.copy(alpha = 0.85f)
                ),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun SummaryGridCell(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = Color.White.copy(alpha = 0.65f),
                fontWeight = FontWeight.Bold,
                fontSize = 10.sp
            ),
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                color = Color.White,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StoryPillBadge(
    text: String,
    accentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = accentColor.copy(alpha = 0.24f),
        modifier = Modifier.border(1.dp, accentColor.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
    ) {
        Text(
            text = text.uppercase(Locale.FRANCE),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium.copy(
                color = Color.White,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp
            )
        )
    }
}

@Composable
private fun StoryGlassCard(
    accentColor: Color,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color.White.copy(alpha = 0.09f),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accentColor.copy(alpha = 0.32f), RoundedCornerShape(22.dp))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            content()
        }
    }
}

internal fun parseComposeColor(rawHex: String?, fallback: Color): Color {
    if (rawHex.isNullOrBlank()) return fallback
    val clean = rawHex.trim().removePrefix("#")
    val value = clean.toLongOrNull(16) ?: return fallback
    return when (clean.length) {
        6 -> Color(0xFF000000L or value)
        8 -> Color(value)
        else -> fallback
    }
}

private fun Color.blendWithWhite(ratio: Float): Color {
    val t = ratio.coerceIn(0f, 1f)
    return Color(
        red = red + (1f - red) * t,
        green = green + (1f - green) * t,
        blue = blue + (1f - blue) * t,
        alpha = alpha
    )
}
