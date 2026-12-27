package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.model.IdelisPeriod
import com.example.data.model.TrafficAlert
import com.example.ui.theme.StatusDelayed
import com.example.ui.theme.StatusGreen
import java.util.Locale

private class HornPlaybackController(context: Context) {
    private val appContext = context.applicationContext
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var isPressed: Boolean = false

    fun start() {
        isPressed = true
        try {
            val player = mediaPlayer ?: createPlayer().also { mediaPlayer = it } ?: return
            if (!isPressed) return
            player.seekTo(0)
            if (!player.isPlaying) {
                player.start()
            }
        } catch (_: Exception) {
            releasePlayer()
        }
    }

    fun stop() {
        isPressed = false
        try {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.pause()
                }
                player.seekTo(0)
            }
        } catch (_: Exception) {
            releasePlayer()
        }
    }

    fun release() {
        isPressed = false
        releasePlayer()
    }

    private fun createPlayer(): MediaPlayer? {
        return MediaPlayer.create(appContext, R.raw.gong_pi_ton_bus)?.apply {
            isLooping = true
            setOnCompletionListener { player ->
                if (isPressed) {
                    try {
                        player.seekTo(0)
                        player.start()
                    } catch (_: Exception) {
                        releasePlayer()
                    }
                }
            }
            setOnErrorListener { _, _, _ ->
                releasePlayer()
                true
            }
        }
    }

    private fun releasePlayer() {
        val player = mediaPlayer
        mediaPlayer = null
        try {
            player?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.release()
            }
        } catch (_: Exception) {
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TrafficInfoModal(
    alerts: List<TrafficAlert>,
    activePeriod: IdelisPeriod = IdelisPeriod.VERTE,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onRefresh: () -> Unit = {},
    onDismissRequest: () -> Unit,
    isDarkTheme: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val secondaryContainerColor = MaterialTheme.colorScheme.secondaryContainer
    val onSecondaryContainerColor = MaterialTheme.colorScheme.onSecondaryContainer
    val bgColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val titleColor = MaterialTheme.colorScheme.onSurface
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val cardColor = MaterialTheme.colorScheme.surfaceContainerLow
    val cardBorderColor = MaterialTheme.colorScheme.outlineVariant

    val lifecycleOwner = LocalLifecycleOwner.current
    var isHornPressed by remember { mutableStateOf(false) }
    val hornController = remember(context) { HornPlaybackController(context) }

    DisposableEffect(lifecycleOwner, hornController) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                isHornPressed = false
                hornController.stop()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            isHornPressed = false
            hornController.release()
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    ModalBottomSheet(
        onDismissRequest = {
            isHornPressed = false
            hornController.stop()
            onDismissRequest()
        },
        sheetState = sheetState,
        containerColor = bgColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = mutedColor.copy(alpha = 0.45f))
        },
        modifier = modifier.testTag("traffic_info_dialog")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .padding(horizontal = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = primaryColor,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Info Trafic".uppercase(Locale.FRANCE),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = titleColor
                        )
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("refresh_traffic_button")
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = primaryColor,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Actualiser les infos trafic",
                                tint = contentColor,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }

                    // Bouton Klaxon à gauche des contrôles (cible tactile >= 48dp)
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .pointerInput(hornController) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    down.consume()
                                    isHornPressed = true
                                    hornController.start()
                                    try {
                                        do {
                                            val event = awaitPointerEvent()
                                            val active = event.changes.firstOrNull { it.id == down.id }
                                            if (active != null && active.pressed) {
                                                active.consume()
                                            }
                                        } while (active != null && active.pressed)
                                    } finally {
                                        isHornPressed = false
                                        hornController.stop()
                                    }
                                }
                            }
                            .testTag("klaxon_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isHornPressed) primaryColor else secondaryContainerColor
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Campaign,
                                contentDescription = "Klaxon bus",
                                tint = if (isHornPressed) onPrimaryColor else onSecondaryContainerColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = {
                            isHornPressed = false
                            hornController.stop()
                            onDismissRequest()
                        }
                    ) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = "Fermer", tint = contentColor)
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            val periodColor = remember(activePeriod) {
                try {
                    Color(android.graphics.Color.parseColor("#${activePeriod.colorHex}"))
                } catch (_: Exception) {
                    primaryColor
                }
            }
            Surface(
                color = periodColor.copy(alpha = 0.12f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.testTag("traffic_period_badge")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(periodColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = activePeriod.label.uppercase(Locale.FRANCE),
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = contentColor,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {

                if (isLoading && alerts.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            CircularProgressIndicator(color = primaryColor, strokeWidth = 3.dp)
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Chargement des alertes trafic...",
                                style = MaterialTheme.typography.bodySmall.copy(color = mutedColor)
                            )
                        }
                    }
                } else if (!errorMessage.isNullOrBlank() && alerts.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.errorContainer)
                                .padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onRefresh,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("retry_traffic_button")
                            ) {
                                Text("Réessayer", fontWeight = FontWeight.Bold, color = primaryColor)
                            }
                        }
                    }
                } else if (alerts.isEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(StatusGreen.copy(alpha = 0.10f))
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = StatusGreen,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Aucune perturbation signalée",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = contentColor
                                ),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Le réseau Idelis circule normalement selon idelis.fr.",
                                style = MaterialTheme.typography.bodySmall.copy(color = mutedColor),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    if (!errorMessage.isNullOrBlank()) {
                        item(key = "traffic_error_banner") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer)
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("traffic_error_banner"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = errorMessage,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedButton(
                                    onClick = onRefresh,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("retry_traffic_button")
                                ) {
                                    Text("Réessayer", fontWeight = FontWeight.Bold, color = primaryColor)
                                }
                            }
                        }
                    }
                    items(alerts, key = { it.id }) { alert ->
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = cardColor
                            ),
                            shape = RoundedCornerShape(16.dp),
                            border = CardDefaults.outlinedCardBorder().copy(
                                brush = androidx.compose.ui.graphics.SolidColor(cardBorderColor)
                            )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                // Lignes impactées : pictos officiels + badges texte
                                if (alert.affectedLinePictos.isNotEmpty() || alert.affectedLines.isNotEmpty()) {
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (alert.affectedLines.isNotEmpty()) {
                                            alert.affectedLines.forEachIndexed { idx, line ->
                                                val isOvaligne = com.example.data.remote.GtfsScheduleIndex.isOvaligneLineCode(line)
                                                val pictoUrl = alert.affectedLinePictos.getOrNull(idx)
                                                when {
                                                    isOvaligne -> {
                                                        IdelisLineIconBadge(
                                                            lineRef = line,
                                                            iconUrl = pictoUrl,
                                                            routeColor = Color(0xFF005A2B),
                                                            routeTextColor = Color.White,
                                                            size = 28.dp,
                                                            contentDescription = "Picto ligne Ovaligne"
                                                        )
                                                    }
                                                    !pictoUrl.isNullOrBlank() -> {
                                                        IdelisLinePictoImage(
                                                            iconUrl = pictoUrl,
                                                            contentDescription = "Picto ligne $line",
                                                            size = 28.dp
                                                        )
                                                    }
                                                    else -> {
                                                        Box(
                                                            modifier = Modifier
                                                                .clip(RoundedCornerShape(percent = 30))
                                                                .background(StatusDelayed.copy(alpha = 0.16f))
                                                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                                        ) {
                                                            Text(
                                                                text = IdelisDisplayFormatter.formatLineLabel(line),
                                                                color = StatusDelayed,
                                                                fontWeight = FontWeight.Black,
                                                                fontSize = 11.sp
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        } else {
                                            alert.affectedLinePictos.forEach { pictoUrl ->
                                                IdelisLinePictoImage(
                                                    iconUrl = pictoUrl,
                                                    contentDescription = "Picto ligne impactée",
                                                    size = 28.dp
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                }

                                Text(
                                    text = alert.title.uppercase(Locale.FRANCE),
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.SemiBold,
                                        color = contentColor
                                    )
                                )

                                if (alert.messageText.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = alert.messageText,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = contentColor
                                        )
                                    )
                                }

                                val showDate = remember(alert.publishedDate) {
                                    val clean = alert.publishedDate.trim().lowercase(java.util.Locale.FRANCE)
                                    clean.isNotBlank() &&
                                        clean != "en cours" &&
                                        clean != "idelis.fr" &&
                                        !(clean.startsWith("en cours") && clean.contains("idelis.fr"))
                                }
                                if (showDate) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = alert.publishedDate,
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = mutedColor,
                                            fontSize = 10.5.sp
                                        )
                                    )
                                }

                                if (!alert.deviationLink.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            try {
                                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(alert.deviationLink))
                                                context.startActivity(intent)
                                            } catch (_: Exception) {
                                                Toast.makeText(
                                                    context,
                                                    "Aucune application disponible pour ouvrir ce lien",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = null,
                                            tint = primaryColor,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Voir le plan".uppercase(Locale.FRANCE),
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                color = primaryColor,
                                                fontWeight = FontWeight.SemiBold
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
    }
}
