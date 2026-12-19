package com.example.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsBus
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import java.util.Locale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.data.model.GtfsStop
import com.example.data.model.IdelisWebStop
import com.example.data.remote.LocationFreshnessHelper

/**
 * Calcule la distance en mètres entre deux coordonnées géodésiques.
 */
private fun calculateDistanceMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2)
    val c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
    return 6371000.0 * c
}

private fun formatDistance(meters: Double): String {
    return if (meters < 1000) {
        "${meters.toInt()} m"
    } else {
        String.format(java.util.Locale.FRANCE, "%.1f km", meters / 1000.0)
    }
}

private fun cleanStopIdForWeb(pole: String): String {
    return "WEB_" + pole.trim().replace(Regex("[^a-zA-Z0-9]"), "_")
}

private data class RecentStopDisplayItem(
    val stopId: String,
    val stopName: String,
    val stop: GtfsStop? = null,
    val webStop: IdelisWebStop? = null
)

private val DEFAULT_SUGGESTED_STOPS = listOf(
    IdelisWebStop(pole = "Bosquet", name = "Pôle Bosquet"),
    IdelisWebStop(pole = "Gare de Pau", name = "Gare de Pau"),
    IdelisWebStop(pole = "Place Verdun", name = "Place de Verdun"),
    IdelisWebStop(pole = "Université", name = "Université"),
    IdelisWebStop(pole = "Hôpital François Mitterrand", name = "Hôpital François Mitterrand")
)

@SuppressLint("MissingPermission")
private fun getLastKnownLocation(context: Context): Location? {
    val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
    val providers = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(LocationManager.FUSED_PROVIDER)
        }
        add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        add(LocationManager.PASSIVE_PROVIDER)
    }
    val candidates = mutableListOf<Location>()
    for (provider in providers) {
        try {
            if (locationManager.isProviderEnabled(provider)) {
                val loc = locationManager.getLastKnownLocation(provider)
                if (loc != null) candidates.add(loc)
            }
        } catch (_: SecurityException) {}
        catch (_: IllegalArgumentException) {}
    }
    return LocationFreshnessHelper.pickBestRecentLocation(candidates)
}

@SuppressLint("MissingPermission")
private suspend fun fetchBestLocation(context: Context): Location? {
    val lastKnown = getLastKnownLocation(context)
    if (LocationFreshnessHelper.isLocationFreshAndAccurate(lastKnown)) {
        return lastKnown
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (locationManager != null) {
            val provider = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    locationManager.isProviderEnabled(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                else -> null
            }
            if (provider != null) {
                val current = withTimeoutOrNull(5000L) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        val signal = CancellationSignal()
                        cont.invokeOnCancellation { signal.cancel() }
                        try {
                            locationManager.getCurrentLocation(
                                provider,
                                signal,
                                context.mainExecutor
                            ) { loc ->
                                if (cont.isActive) cont.resume(loc)
                            }
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                }
                if (current != null && LocationFreshnessHelper.areCoordinatesValid(current.latitude, current.longitude)) {
                    return current
                }
            }
        }
    }
    return lastKnown
}

/**
 * Modale de sélection d'arrêt :
 * - Aucun arrêt théorique affiché.
 * - Recherche en direct via les requêtes officielles Idelis (?type=777).
 * - Possibilité de mettre en favori (⭐) n'importe quel arrêt reçu par requête directement depuis les résultats.
 * - Affichage prioritaire de "Mes arrêts favoris" avec désélection / suppression aisée.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StopPickerModal(
    stops: List<GtfsStop>,
    selectedStop: GtfsStop?,
    favoriteStopIds: Set<String> = emptySet(),
    recentStopIds: List<String> = emptyList(),
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    onToggleFavorite: (String) -> Unit = {},
    onToggleFavoriteWebStop: (IdelisWebStop) -> Unit = {},
    webSuggestions: List<IdelisWebStop> = emptyList(),
    nearbyWebStops: List<IdelisWebStop> = emptyList(),
    isWebSearching: Boolean = false,
    webSearchErrorMessage: String? = null,
    onRetryWebSearch: () -> Unit = {},
    isLocatingNearest: Boolean = false,
    nearestStopErrorMessage: String? = null,
    onNearestStopRequested: ((Double, Double, (Boolean) -> Unit) -> Unit)? = null,
    onWebStopSelected: (IdelisWebStop) -> Unit = {},
    onStopSelected: (GtfsStop) -> Unit,
    onDismissRequest: () -> Unit,
    isDarkTheme: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val primaryContainerColor = MaterialTheme.colorScheme.primaryContainer
    val onPrimaryContainerColor = MaterialTheme.colorScheme.onPrimaryContainer
    val secondaryContainerColor = MaterialTheme.colorScheme.secondaryContainer
    val onSecondaryContainerColor = MaterialTheme.colorScheme.onSecondaryContainer
    val bgColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val titleColor = MaterialTheme.colorScheme.onSurface
    val contentColor = MaterialTheme.colorScheme.onSurface
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLow
    val outlineColor = MaterialTheme.colorScheme.outlineVariant

    val coroutineScope = rememberCoroutineScope()
    var userLocation by remember { mutableStateOf<Location?>(null) }
    var isLocating by remember { mutableStateOf(false) }
    var locationFeedback by remember { mutableStateOf<String?>(null) }
    var localLocationError by remember { mutableStateOf<String?>(null) }

    val favoriteStops = remember(stops, favoriteStopIds) {
        stops.filter { favoriteStopIds.contains(it.stopId) }
    }

    val allKnownStops = remember(stops, selectedStop) {
        if (selectedStop != null && stops.none { it.stopId == selectedStop.stopId }) {
            listOf(selectedStop) + stops
        } else {
            stops
        }
    }

    val actualRecentStops = remember(allKnownStops, selectedStop, favoriteStopIds, recentStopIds) {
        val ordered = if (recentStopIds.isNotEmpty()) {
            recentStopIds.mapNotNull { id -> allKnownStops.firstOrNull { it.stopId == id } }
        } else {
            listOfNotNull(selectedStop) + allKnownStops
        }
        ordered
            .filter { !favoriteStopIds.contains(it.stopId) }
            .distinctBy { it.stopId }
            .take(5)
    }

    val recentDisplayItems = remember(actualRecentStops, favoriteStopIds) {
        val items = actualRecentStops.map { stop ->
            RecentStopDisplayItem(
                stopId = stop.stopId,
                stopName = stop.stopName,
                stop = stop
            )
        }.toMutableList()

        if (items.size < 5) {
            for (suggested in DEFAULT_SUGGESTED_STOPS) {
                if (items.size >= 5) break
                val suggestedId = cleanStopIdForWeb(suggested.pole)
                val alreadyPresent = favoriteStopIds.contains(suggestedId) ||
                    items.any {
                        it.stopId.equals(suggestedId, ignoreCase = true) ||
                            it.stopName.equals(suggested.name, ignoreCase = true)
                    }
                if (!alreadyPresent) {
                    items.add(
                        RecentStopDisplayItem(
                            stopId = suggestedId,
                            stopName = suggested.name,
                            webStop = suggested
                        )
                    )
                }
            }
        }
        items.take(5)
    }

    // Système de localisation de l'arrêt de bus le plus proche via l'endpoint AJAX autocomplete_byLatLng
    fun findAndSelectNearest(hasPermission: Boolean) {
        if (!hasPermission) {
            isLocating = false
            localLocationError = "Autorisation de localisation requise pour trouver l'arrêt le plus proche."
            return
        }
        isLocating = true
        localLocationError = null
        coroutineScope.launch {
            val loc = fetchBestLocation(context) ?: userLocation ?: getLastKnownLocation(context)
            if (loc == null) {
                isLocating = false
                localLocationError = "Position GPS indisponible. Vérifiez que la localisation est activée."
                return@launch
            }
            val evaluation = LocationFreshnessHelper.evaluate(loc)
            if (!evaluation.isUsable) {
                isLocating = false
                localLocationError = evaluation.frenchMessage()
                return@launch
            }
            userLocation = loc

            if (onNearestStopRequested != null) {
                onNearestStopRequested(loc.latitude, loc.longitude) { success ->
                    isLocating = false
                    if (success) {
                        onDismissRequest()
                    }
                }
            } else {
                isLocating = false
                localLocationError = "Recherche géolocalisée indisponible dans cet aperçu."
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        findAndSelectNearest(hasPermission = fineGranted || coarseGranted)
    }

    fun onNearestStopClick() {
        val hasFine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        if (hasFine || hasCoarse) {
            findAndSelectNearest(hasPermission = true)
        } else {
            isLocating = true
            permissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    val isSearching = searchQuery.trim().isNotBlank()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        containerColor = bgColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = mutedColor.copy(alpha = 0.45f))
        },
        modifier = modifier.testTag("stop_picker_dialog")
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
                        imageVector = Icons.Default.DirectionsBus,
                        contentDescription = null,
                        tint = primaryColor,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Choisir l'arrêt".uppercase(Locale.FRANCE),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = titleColor
                        )
                    )
                }

                IconButton(onClick = onDismissRequest) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = "Fermer", tint = contentColor)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // OPTION : Arrêt le plus proche
            val effectiveLocating = isLocating || isLocatingNearest
            Button(
                onClick = { onNearestStopClick() },
                enabled = !effectiveLocating,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("nearest_stop_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = primaryColor,
                    contentColor = onPrimaryColor
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (effectiveLocating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            color = onPrimaryColor,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Recherche de l'arrêt le plus proche...", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    } else {
                        Icon(
                            imageVector = Icons.Default.NearMe,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Sélectionner l'arrêt le plus proche".uppercase(Locale.FRANCE),
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.5.sp,
                                lineHeight = 16.2.sp
                            )
                        )
                    }
                }
            }

                if (locationFeedback != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = locationFeedback ?: "",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = primaryColor,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }

                val effectiveNearestError = nearestStopErrorMessage ?: localLocationError
                if (!effectiveNearestError.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Polite }
                            .testTag("nearest_stop_error")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ErrorOutline,
                                contentDescription = "Erreur géolocalisation",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = effectiveNearestError,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Champ de recherche d'arrêt envoyant la requête en direct à idelis.fr
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = {
                        onSearchQueryChange(it)
                    },
                    placeholder = {
                        Text(
                            "Rechercher un arrêt",
                            fontSize = 12.sp,
                            color = mutedColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(imageVector = Icons.Default.Search, contentDescription = null, tint = contentColor)
                    },
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isWebSearching) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = primaryColor,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            if (searchQuery.isNotBlank()) {
                                IconButton(onClick = {
                                    onSearchQueryChange("")
                                }) {
                                    Icon(imageVector = Icons.Default.Close, contentDescription = "Effacer", tint = mutedColor)
                                }
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = primaryColor,
                        unfocusedBorderColor = outlineColor,
                        focusedTextColor = contentColor,
                        unfocusedTextColor = contentColor,
                        focusedContainerColor = surfaceColor,
                        unfocusedContainerColor = surfaceColor,
                        cursorColor = primaryColor
                    ),
                    shape = RoundedCornerShape(14.dp),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("stop_search_input")
                )

                Spacer(modifier = Modifier.height(10.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // CAS 1 : RECHERCHE ACTIVE -> Affiche EXCLUSIVEMENT les arrêts reçus par requête idelis.fr
                    if (isSearching) {
                        if (!webSearchErrorMessage.isNullOrBlank() && !isWebSearching && searchQuery.trim().length >= 2) {
                            item(key = "web_search_error") {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                        .testTag("stop_search_error")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ErrorOutline,
                                            contentDescription = "Erreur de recherche",
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(28.dp)
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = webSearchErrorMessage,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                color = MaterialTheme.colorScheme.onErrorContainer,
                                                fontWeight = FontWeight.SemiBold
                                            ),
                                            textAlign = TextAlign.Center
                                        )
                                        Spacer(modifier = Modifier.height(10.dp))
                                        OutlinedButton(
                                            onClick = onRetryWebSearch,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("retry_stop_search_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Refresh,
                                                contentDescription = null,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Réessayer", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        } else if (webSuggestions.isEmpty() && !isWebSearching && searchQuery.trim().length >= 2) {
                            item(key = "no_web_results") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 24.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = "Aucun arrêt trouvé pour \"$searchQuery\"",
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                color = mutedColor,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "Vérifiez l'orthographe du pôle ou de l'arrêt",
                                            style = MaterialTheme.typography.labelSmall.copy(color = mutedColor)
                                        )
                                    }
                                }
                            }
                        }

                        items(webSuggestions, key = { "web_${it.pole}_${it.name}" }) { webStop ->
                            val webStopId = cleanStopIdForWeb(webStop.pole)
                            val isFav = favoriteStopIds.contains(webStopId)
                            val isSelected = selectedStop?.stopId == webStopId ||
                                selectedStop?.parentStation.equals(webStop.pole, ignoreCase = true)

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        when {
                                            isSelected -> primaryContainerColor
                                            isFav -> Color(0xFFFFB300).copy(alpha = 0.12f)
                                            else -> surfaceColor
                                        }
                                    )
                                    .clickable {
                                        onWebStopSelected(webStop)
                                        onDismissRequest()
                                    }
                                    .padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
                                    .testTag("web_stop_${webStop.pole}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    isSelected -> primaryColor
                                                    isFav -> Color(0xFFFFB300)
                                                    else -> secondaryContainerColor
                                                }
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DirectionsBus,
                                            contentDescription = null,
                                            tint = when {
                                                isSelected -> onPrimaryColor
                                                isFav -> Color.White
                                                else -> onSecondaryContainerColor
                                            },
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }

                                    Spacer(modifier = Modifier.width(10.dp))

                                    Text(
                                        text = webStop.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = FontWeight.Black,
                                            color = if (isSelected) onPrimaryContainerColor else contentColor
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "Sélectionné",
                                            tint = onPrimaryContainerColor,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                    }

                                    // Bouton étoile permettant de mettre en favori l'arrêt reçu par requête
                                    IconButton(
                                        onClick = { onToggleFavoriteWebStop(webStop) },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("fav_web_button_${webStop.pole}")
                                    ) {
                                        Icon(
                                            imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                            contentDescription = if (isFav) "Retirer des favoris" else "Mettre en favori",
                                            tint = if (isFav) Color(0xFFFFB300) else mutedColor,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        // CAS 2 : PAS DE RECHERCHE -> Affiche les arrêts à proximité GPS (si disponibles) puis les favoris
                        if (nearbyWebStops.isNotEmpty()) {
                            item(key = "nearby_gps_header") {
                                Text(
                                    text = "À PROXIMITÉ (GPS)",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = primaryColor,
                                        letterSpacing = 0.5.sp
                                    ),
                                    modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
                                )
                            }

                            items(nearbyWebStops, key = { "nearby_${it.pole}_${it.name}" }) { webStop ->
                                val webStopId = cleanStopIdForWeb(webStop.pole)
                                val isFav = favoriteStopIds.contains(webStopId)
                                val isSelected = selectedStop?.stopId == webStopId ||
                                    selectedStop?.parentStation.equals(webStop.pole, ignoreCase = true)

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isSelected) primaryContainerColor else surfaceColor)
                                        .clickable {
                                            onWebStopSelected(webStop)
                                            onDismissRequest()
                                        }
                                        .padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
                                        .testTag("nearby_web_stop_${webStop.pole}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(if (isSelected) primaryColor else primaryContainerColor),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.NearMe,
                                                contentDescription = null,
                                                tint = if (isSelected) onPrimaryColor else onPrimaryContainerColor,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(10.dp))

                                        Text(
                                            text = webStop.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Black,
                                                color = if (isSelected) onPrimaryContainerColor else contentColor
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Sélectionné",
                                                tint = onPrimaryContainerColor,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }

                                        IconButton(
                                            onClick = { onToggleFavoriteWebStop(webStop) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("fav_nearby_button_${webStop.pole}")
                                        ) {
                                            Icon(
                                                imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                                contentDescription = if (isFav) "Retirer des favoris" else "Mettre en favori",
                                                tint = if (isFav) Color(0xFFFFB300) else mutedColor,
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (favoriteStops.isNotEmpty()) {
                            item(key = "favorites_header") {
                                Text(
                                    text = "MES ARRÊTS FAVORIS",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = mutedColor,
                                        letterSpacing = 0.5.sp
                                    ),
                                    modifier = Modifier.padding(top = 2.dp, bottom = 4.dp)
                                )
                            }

                            items(favoriteStops, key = { "fav_${it.stopId}" }) { stop ->
                                val isSelected = stop.stopId == selectedStop?.stopId
                                val distanceMeters = remember(stop, userLocation) {
                                    if (userLocation != null && stop.stopLat != 0.0 && stop.stopLon != 0.0) {
                                        calculateDistanceMeters(userLocation!!.latitude, userLocation!!.longitude, stop.stopLat, stop.stopLon)
                                    } else null
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            if (isSelected) primaryContainerColor
                                            else Color(0xFFFFB300).copy(alpha = 0.10f)
                                        )
                                        .clickable {
                                            onStopSelected(stop)
                                            onDismissRequest()
                                        }
                                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 6.dp)
                                        .testTag("fav_stop_item_${stop.stopId}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(if (isSelected) primaryColor else Color(0xFFFFB300)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.DirectionsBus,
                                                contentDescription = null,
                                                tint = if (isSelected) onPrimaryColor else Color.White,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(10.dp))

                                        Text(
                                            text = stop.stopName,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Black,
                                                color = if (isSelected) onPrimaryContainerColor else contentColor
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (distanceMeters != null) {
                                            Text(
                                                text = formatDistance(distanceMeters),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    color = if (isSelected) onPrimaryContainerColor else mutedColor,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                        }

                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Sélectionné",
                                                tint = onPrimaryContainerColor,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(2.dp))
                                        }

                                        IconButton(
                                            onClick = { onToggleFavorite(stop.stopId) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("unfav_button_${stop.stopId}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Star,
                                                contentDescription = "Retirer des favoris",
                                                tint = Color(0xFFFFB300),
                                                modifier = Modifier.size(22.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            // État vide quand aucun favori n'a encore été mis
                            item(key = "empty_favorites") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(surfaceColor)
                                        .padding(16.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(
                                            imageVector = Icons.Default.StarBorder,
                                            contentDescription = null,
                                            tint = Color(0xFFFFB300),
                                            modifier = Modifier.size(32.dp)
                                        )
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = "Aucun arrêt favori pour le moment",
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = contentColor
                                            )
                                        )
                                    }
                                }
                            }
                        }

                        // Arrêts récemment consultés (limités à 5, avec suggestions intégrées si aucun favori)
                        if (recentDisplayItems.isNotEmpty()) {
                            item(key = "recent_stops_header") {
                                Text(
                                    text = "ARRÊTS RÉCENTS",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = mutedColor,
                                        letterSpacing = 0.5.sp
                                    ),
                                    modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                                )
                            }

                            items(recentDisplayItems, key = { "recent_${it.stopId}" }) { item ->
                                val isSelected = item.stopId == selectedStop?.stopId ||
                                    (item.webStop != null && selectedStop?.parentStation.equals(item.webStop.pole, ignoreCase = true))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isSelected) primaryContainerColor else surfaceColor)
                                        .clickable {
                                            if (item.stop != null) {
                                                onStopSelected(item.stop)
                                            } else if (item.webStop != null) {
                                                onWebStopSelected(item.webStop)
                                            }
                                            onDismissRequest()
                                        }
                                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 6.dp)
                                        .testTag("recent_stop_${item.stopId}"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(if (isSelected) primaryColor else secondaryContainerColor),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.DirectionsBus,
                                                contentDescription = null,
                                                tint = if (isSelected) onPrimaryColor else onSecondaryContainerColor,
                                                modifier = Modifier.size(17.dp)
                                            )
                                        }

                                        Spacer(modifier = Modifier.width(10.dp))

                                        Text(
                                            text = item.stopName,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (isSelected) FontWeight.Black else FontWeight.Bold,
                                                color = if (isSelected) onPrimaryContainerColor else contentColor
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }

                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Sélectionné",
                                                tint = onPrimaryContainerColor,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(2.dp))
                                        }

                                        IconButton(
                                            onClick = {
                                                if (item.stop != null) {
                                                    onToggleFavorite(item.stop.stopId)
                                                } else if (item.webStop != null) {
                                                    onToggleFavoriteWebStop(item.webStop)
                                                }
                                            },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("fav_recent_button_${item.stopId}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.StarBorder,
                                                contentDescription = "Ajouter aux favoris",
                                                tint = mutedColor,
                                                modifier = Modifier.size(20.dp)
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
