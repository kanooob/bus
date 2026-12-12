package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.DepartureComparison
import com.example.ui.theme.IdelisGold
import com.example.ui.theme.StatusTheoretical
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Formate le nom d'affichage de la ligne.
 */
private fun formatLineLabel(lineRef: String): String {
    return when {
        lineRef.equals("F", ignoreCase = true) -> "Fébus"
        lineRef.equals("COXI", ignoreCase = true) -> "Coxitis"
        lineRef.startsWith("Ligne", ignoreCase = true) -> lineRef
        else -> "Ligne $lineRef"
    }
}

/**
 * Ligne de passage conforme aux spécifications :
 * - Clic sur la ligne pour afficher l'itinéraire et tous les arrêts dans l'ordre (terminus en haut, début en bas).
 * - Icône en squircle (coins très arrondis 15dp) SANS bordure, l'image est découpée dans le squircle.
 * - Ligne à droite de l'icône, au niveau du haut.
 * - Direction en dessous de la ligne, au niveau du bas.
 * - Tout à droite : temps d'attente au niveau du haut.
 * - Statut réel de retard ou d'avance calculé par rapport à l'horaire théorique GTFS (+1min, -1min, À l'heure ou Théorique).
 * - Séparateur horizontal net entre chaque passage.
 */
@Composable
fun IdelisDepartureRow(
    departure: DepartureComparison,
    isDarkTheme: Boolean = false,
    showSimulatedDelays: Boolean = false,
    isPriority: Boolean = false,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val routeColor = try {
        Color(android.graphics.Color.parseColor("#" + departure.routeColorHex.removePrefix("#")))
    } catch (_: Exception) {
        IdelisGold
    }

    val routeTextColor = try {
        Color(android.graphics.Color.parseColor("#" + departure.routeTextColorHex.removePrefix("#")))
    } catch (_: Exception) {
        Color.White
    }

    val lineNameColor = if (isDarkTheme) Color.White else Color(0xFF111111)
    val destinationColor = if (isDarkTheme) Color(0xFFD1D5DB) else Color(0xFF2D3748)
    val dividerColor = if (isDarkTheme) Color(0xFF262C36) else Color(0xFFE5E7EB)

    // Détermination du temps d'attente (haut droit)
    val isImminent = departure.isRealTime && departure.minutesUntilDeparture <= 1L
    val mainTimeText = when {
        departure.minutesUntilDeparture <= 0 -> if (departure.isRealTime) "Imminent" else "Maintenant"
        departure.minutesUntilDeparture == 1L -> "Dans 1min"
        departure.minutesUntilDeparture >= 60L -> {
            val h = departure.minutesUntilDeparture / 60L
            val m = departure.minutesUntilDeparture % 60L
            if (m == 0L) "Dans ${h}h" else String.format(Locale.FRANCE, "Dans %dh%02d", h, m)
        }
        else -> "Dans ${departure.minutesUntilDeparture}min"
    }

    val mainTimeColor = when {
        isImminent -> Color(0xFFD32F2F) // Alerte rouge contrastée pour départ imminent en temps réel
        isDarkTheme -> Color.White
        else -> Color(0xFF111111) // Contraste net sur fond blanc
    }

    val hasLiveStatus = departure.isRealTime || showSimulatedDelays

    // Détermination du statut de retard (bas droit)
    val subStatusText = when {
        !hasLiveStatus -> "Théorique"
        departure.delayMinutes > 0 -> "+${departure.delayMinutes}min"
        departure.delayMinutes < 0 -> "${departure.delayMinutes}min"
        else -> "À l'heure"
    }

    val subStatusColor = when {
        !hasLiveStatus -> if (isDarkTheme) Color(0xFF9CA3AF) else StatusTheoretical
        departure.delayMinutes > 0 -> Color(0xFFD32F2F) // Retard en rouge
        departure.delayMinutes < 0 -> Color(0xFF0288D1) // Avance en bleu
        departure.isDelayIndeterminate -> if (isDarkTheme) Color.White else Color(0xFF111111)
        else -> Color(0xFF2E7D32) // Véritablement à l'heure -> vert
    }

    // Calcul de l'heure exacte d'arrivée
    val arrivalClockTime = remember(
        departure.expectedDepartureTimeFormatted,
        departure.aimedDepartureTimeFormatted,
        departure.minutesUntilDeparture
    ) {
        if (!departure.expectedDepartureTimeFormatted.isNullOrBlank() &&
            departure.expectedDepartureTimeFormatted.contains(":")
        ) {
            departure.expectedDepartureTimeFormatted
        } else if (departure.aimedDepartureTimeFormatted.isNotBlank() &&
            departure.aimedDepartureTimeFormatted.contains(":")
        ) {
            departure.aimedDepartureTimeFormatted
        } else {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("Europe/Paris")).apply {
                add(Calendar.MINUTE, departure.minutesUntilDeparture.toInt())
            }
            String.format(
                Locale.FRANCE,
                "%02d:%02d",
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE)
            )
        }
    }

    val priorityRowBg = if (isPriority) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDarkTheme) 0.24f else 0.32f)
    } else {
        Color.Transparent
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(priorityRowBg)
            .testTag("departure_row_${departure.id}")
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        onClick = onClick,
                        onClickLabel = "Afficher les arrêts de la ligne ${departure.lineRef}"
                    )
                } else Modifier
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. Icône carrée aux angles arrondis 30% sans marge ni effet biseauté
            IdelisLineIconBadge(
                lineRef = departure.lineRef,
                iconUrl = departure.iconUrl,
                routeColor = routeColor,
                routeTextColor = routeTextColor,
                size = 46.dp,
                contentDescription = "Icône officielle ligne ${departure.lineRef}"
            )

            Spacer(modifier = Modifier.width(10.dp))

            // 2. Colonne centrale : Ligne au niveau du haut, Direction étendue jusqu'au bloc horaire d'arrivée
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 6.dp),
                verticalArrangement = Arrangement.Center
            ) {
                // En haut : Ligne + badge Prochain discret pour le bus le plus urgent
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = formatLineLabel(departure.lineRef),
                        color = lineNameColor,
                        fontWeight = FontWeight.Black,
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isPriority) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("priority_next_badge")
                        ) {
                            Text(
                                text = stringResource(R.string.priority_next_badge),
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                // En bas : Direction affichée jusqu'au temps d'arrivée
                Text(
                    text = departure.destinationName,
                    color = destinationColor,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 16.sp,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 3. Colonne de droite : Heure d'arrivée, Temps d'attente et Statut de ponctualité
            Column(
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.End
            ) {
                // Temps d'attente (haut droit)
                Text(
                    text = mainTimeText,
                    color = mainTimeColor,
                    fontWeight = FontWeight.Black,
                    fontSize = 17.sp
                )

                Spacer(modifier = Modifier.height(1.dp))

                // Heure d'arrivée programmée ou estimée
                Text(
                    text = if (departure.isRealTime) "Arrivée $arrivalClockTime" else "Prévu $arrivalClockTime",
                    color = if (isDarkTheme) Color(0xFFE2E8F0) else Color(0xFF1E293B),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 12.5.sp
                )

                Spacer(modifier = Modifier.height(1.dp))

                // Statut de retard / avance / à l'heure / théorique
                Text(
                    text = subStatusText,
                    color = subStatusColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.5.sp
                )
            }

            // Flèche subtile indiquant que la ligne est cliquable pour voir l'itinéraire complet des arrêts
            if (onClick != null) {
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Voir tous les arrêts de la ligne",
                    tint = if (isDarkTheme) Color(0xFF6B7280) else Color(0xFF9CA3AF),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Ligne de séparation horizontale
        HorizontalDivider(
            thickness = 2.dp,
            color = dividerColor
        )
    }
}
