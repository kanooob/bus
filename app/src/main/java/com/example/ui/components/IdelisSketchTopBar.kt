package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Barre supérieure épurée :
 * - À gauche : Nom de l'arrêt + chevron pour ouvrir le sélecteur d'arrêt.
 * - À droite : Accès rapides Info Trafic (pastille si alertes non lues) et Paramètres.
 */
@Composable
fun IdelisSketchTopBar(
    stopName: String,
    onStopClick: () -> Unit,
    onTrafficInfoClick: () -> Unit,
    onSettingsClick: () -> Unit,
    trafficAlertCount: Int = 0,
    isDarkTheme: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val hasUnreadAlerts = trafficAlertCount > 0
    val formattedStopName = remember(stopName) {
        IdelisDisplayFormatter.formatLocationName(stopName)
    }
    val actionContainerColor = colorScheme.surfaceVariant.copy(
        alpha = if (isDarkTheme) 0.35f else 0.48f
    )
    val actionShape = RoundedCornerShape(14.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Sélecteur d'arrêt (>= 48dp de cible tactile)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(12.dp))
                .semantics(mergeDescendants = true) {
                    contentDescription = "Arrêt sélectionné : $formattedStopName. Appuyer pour changer d'arrêt."
                }
                .clickable(role = Role.Button, onClick = onStopClick)
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .testTag("stop_header_button")
        ) {
            Text(
                text = formattedStopName,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }

        // Info trafic (>= 48dp de cible tactile, marges internes confortables autour de l'icône et du texte)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = 68.dp, minHeight = 56.dp)
                .clip(actionShape)
                .background(actionContainerColor)
                .semantics(mergeDescendants = true) {
                    contentDescription = if (hasUnreadAlerts) {
                        "Info trafic, $trafficAlertCount alerte(s) non lue(s)"
                    } else {
                        "Info trafic"
                    }
                }
                .clickable(role = Role.Button, onClick = onTrafficInfoClick)
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 11.dp)
                .testTag("traffic_info_button")
        ) {
            Box(
                contentAlignment = Alignment.TopEnd,
                modifier = Modifier.padding(horizontal = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.WarningAmber,
                    contentDescription = null,
                    tint = colorScheme.onSurface,
                    modifier = Modifier.size(20.dp)
                )
                if (hasUnreadAlerts) {
                    Badge(
                        containerColor = colorScheme.primary,
                        contentColor = colorScheme.onPrimary,
                        modifier = Modifier.offset(x = 6.dp, y = (-4).dp)
                    ) {
                        Text(
                            text = if (trafficAlertCount > 9) "9+" else trafficAlertCount.toString(),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Info",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 14.sp
                ),
                maxLines = 1,
                softWrap = false
            )
        }

        // Paramètres (>= 48dp de cible tactile, contour espacé du libellé)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = 78.dp, minHeight = 56.dp)
                .clip(actionShape)
                .background(actionContainerColor)
                .semantics(mergeDescendants = true) {
                    contentDescription = "Paramètres"
                }
                .clickable(role = Role.Button, onClick = onSettingsClick)
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 11.dp)
                .testTag("settings_button")
        ) {
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = null,
                tint = colorScheme.onSurface,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Paramètres",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 14.sp
                ),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
