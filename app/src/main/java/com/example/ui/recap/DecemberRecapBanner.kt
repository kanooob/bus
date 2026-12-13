package com.example.ui.recap

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.RankedLineStat
import com.example.ui.components.IdelisLineIconBadge
import com.example.ui.theme.IdelisGold
import com.example.ui.theme.IdelisT1Blue

/**
 * Carte d'accès rapide affichée sur l'accueil en décembre pour consulter le récap de l'année en cours.
 */
@Composable
fun DecemberRecapBanner(
    year: Int,
    openingsCount: Int,
    favoriteLine: RankedLineStat?,
    isDarkTheme: Boolean,
    onOpenRecap: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lineColor = remember(favoriteLine?.colorHex) {
        parseComposeColor(favoriteLine?.colorHex, IdelisGold)
    }
    val lineTextColor = remember(favoriteLine?.textColorHex) {
        parseComposeColor(favoriteLine?.textColorHex, Color(0xFF111111))
    }

    val containerBrush = Brush.horizontalGradient(
        colors = if (isDarkTheme) {
            listOf(
                lineColor.copy(alpha = 0.28f),
                Color(0xFF152036)
            )
        } else {
            listOf(
                lineColor.copy(alpha = 0.20f),
                IdelisT1Blue.copy(alpha = 0.10f)
            )
        }
    )

    val titleColor = if (isDarkTheme) Color.White else Color(0xFF0F172A)
    val subtitleColor = if (isDarkTheme) Color(0xFFCBD5E1) else Color(0xFF475569)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(containerBrush)
            .border(
                width = 1.dp,
                color = lineColor.copy(alpha = if (isDarkTheme) 0.45f else 0.55f),
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(onClick = onOpenRecap)
            .testTag("december_recap_card")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (favoriteLine != null) {
                IdelisLineIconBadge(
                    lineRef = favoriteLine.lineRef,
                    iconUrl = favoriteLine.iconUrl,
                    routeColor = lineColor,
                    routeTextColor = lineTextColor,
                    size = 42.dp,
                    contentDescription = "Ligne favorite ${favoriteLine.lineRef}"
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(lineColor.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = if (isDarkTheme) Color.White else Color(0xFF1E293B),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Votre Récap $year est disponible",
                    style = MaterialTheme.typography.titleSmall.copy(
                        color = titleColor,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (openingsCount > 0) {
                        "$openingsCount ouverture${if (openingsCount > 1) "s" else ""} • Voir vos trajets Idelis"
                    } else {
                        "Découvrez vos trajets et lignes de l'année"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = subtitleColor
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = lineColor
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Voir",
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = lineTextColor,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = lineTextColor,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("december_recap_dismiss_button")
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(subtitleColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Masquer la carte récap",
                        tint = subtitleColor,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    }
}
