package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.DepartureComparison
import com.example.ui.theme.IdelisGold
import com.example.ui.theme.StatusTheoretical

private fun parseHexColorOrDefault(rawHex: String, fallback: Color): Color {
    val clean = rawHex.trim().removePrefix("#")
    val value = clean.toLongOrNull(16) ?: return fallback
    return when (clean.length) {
        6 -> Color(0xFF000000L or value)
        8 -> Color(value)
        else -> fallback
    }
}

/**
 * Ligne de passage harmonisée :
 * - Hauteur uniforme sur toutes les lignes (destination + quai toujours sur 1 ligne sans retour isolé).
 * - Colonne centrale en Modifier.weight(1f), séparée par des espacements réguliers (12.dp).
 * - Colonne horaire à droite bornée proprement avec maxLines = 1 et TextOverflow.Ellipsis.
 * - Typographie et casse cohérentes (accents, espaces après point, calcul des écarts en minutes).
 */
@Composable
fun IdelisDepartureRow(
    departure: DepartureComparison,
    isDarkTheme: Boolean = false,
    showSimulatedDelays: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val routeColor = remember(departure.routeColorHex) {
        parseHexColorOrDefault(departure.routeColorHex, IdelisGold)
    }

    val routeTextColor = remember(departure.routeTextColorHex) {
        parseHexColorOrDefault(departure.routeTextColorHex, Color.White)
    }

    val lineLabel = remember(departure.lineRef) {
        IdelisDisplayFormatter.formatLineLabel(departure.lineRef)
    }

    val destinationParts = remember(departure.destinationName) {
        IdelisDisplayFormatter.formatDestinationParts(departure.destinationName)
    }

    val timing = remember(
        departure.isRealTime,
        departure.minutesUntilDeparture,
        departure.delayMinutes,
        departure.expectedDepartureTimeFormatted,
        departure.aimedDepartureTimeFormatted,
        departure.isDelayIndeterminate,
        departure.hasRealGtfsMatch,
        showSimulatedDelays
    ) {
        IdelisDisplayFormatter.resolveDepartureTiming(
            departure = departure,
            showSimulatedDelays = showSimulatedDelays
        )
    }

    val lineNameColor = if (isDarkTheme) Color.White else Color(0xFF111827)
    val destinationColor = if (isDarkTheme) Color(0xFFD1D5DB) else Color(0xFF334155)
    val quaiColor = if (isDarkTheme) Color(0xFF94A3B8) else Color(0xFF64748B)
    val arrivalTimeColor = if (isDarkTheme) Color(0xFFE2E8F0) else Color(0xFF475569)
    val dividerColor = if (isDarkTheme) Color(0xFF262C36) else Color(0xFFE5E7EB)

    val isImminent = departure.isRealTime && departure.minutesUntilDeparture <= 1L
    val mainTimeColor = when {
        isImminent -> if (isDarkTheme) Color(0xFFF87171) else Color(0xFFD32F2F)
        isDarkTheme -> Color.White
        else -> Color(0xFF111827)
    }

    val hasLiveStatus = departure.isRealTime || showSimulatedDelays
    val subStatusColor = when {
        !hasLiveStatus -> if (isDarkTheme) Color(0xFF9CA3AF) else StatusTheoretical
        timing.effectiveDelayMinutes > 0 -> if (isDarkTheme) Color(0xFFF87171) else Color(0xFFD32F2F)
        timing.effectiveDelayMinutes < 0 -> if (isDarkTheme) Color(0xFF38BDF8) else Color(0xFF0288D1)
        departure.isDelayIndeterminate -> if (isDarkTheme) Color.White else Color(0xFF111827)
        else -> if (isDarkTheme) Color(0xFF4ADE80) else Color(0xFF2E7D32)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("departure_row_${departure.id}")
            .semantics(mergeDescendants = true) {
                contentDescription = buildString {
                    append("$lineLabel, direction ${destinationParts.destination}")
                    if (destinationParts.quai != null) append(", ${destinationParts.quai}")
                    append(", ${timing.waitTimeText}, ${timing.arrivalLabelText}, ${timing.punctualityText}")
                }
            }
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClick = onClick,
                        onClickLabel = "Afficher les arrêts de la ligne ${departure.lineRef}"
                    )
                } else Modifier
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. Badge officiel de la ligne (squircle 46.dp)
            IdelisLineIconBadge(
                lineRef = departure.lineRef,
                iconUrl = departure.iconUrl,
                routeColor = routeColor,
                routeTextColor = routeTextColor,
                size = 46.dp,
                contentDescription = "Icône officielle ligne ${departure.lineRef}"
            )

            Spacer(modifier = Modifier.width(12.dp))

            // 2. Colonne centrale flexible (Modifier.weight(1f)) : ligne (+ " • Quai X") en haut, destination seule en bas
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                val lineTitleText = remember(lineLabel, destinationParts.quai, lineNameColor, quaiColor) {
                    androidx.compose.ui.text.buildAnnotatedString {
                        append(lineLabel)
                        if (destinationParts.quai != null) {
                            pushStyle(
                                androidx.compose.ui.text.SpanStyle(
                                    color = quaiColor,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            append(" • ${destinationParts.quai}")
                            pop()
                        }
                    }
                }

                Text(
                    text = lineTitleText,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = lineNameColor
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 6.dp)
                )

                Spacer(modifier = Modifier.height(3.dp))

                Text(
                    text = destinationParts.destination,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 14.sp,
                        lineHeight = 18.sp,
                        color = destinationColor,
                        fontWeight = FontWeight.Normal
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 6.dp)
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            // 3. Colonne de droite contrainte : attente, horaire estimé/prévu et ponctualité
            Column(
                modifier = Modifier.widthIn(min = 68.dp, max = 114.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.End
            ) {
                Text(
                    text = timing.waitTimeText,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = mainTimeColor
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                    text = timing.arrivalLabelText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = arrivalTimeColor,
                        fontWeight = FontWeight.Normal
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(1.dp))

                Text(
                    text = timing.punctualityText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = subStatusColor,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (onClick != null) {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = if (isDarkTheme) Color(0xFF9CA3AF) else Color(0xFF6B7280),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = dividerColor
        )
    }
}
