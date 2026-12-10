package com.shieldra.app.presentation.screen.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.shieldra.app.design.components.foundation.ShieldraChip
import com.shieldra.protection.SafeZone
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.shieldra.app.R
import com.shieldra.app.design.components.foundation.GlassCard
import com.shieldra.app.design.components.foundation.ShieldraSwitch
import com.shieldra.app.design.theme.ShieldraTheme
import com.shieldra.app.presentation.model.EventUiModel

/**
 * The Map/Tracking tab. Honest projection: it reports the real tracking configuration and whether
 * protection is armed and location is granted — never a fabricated live map. The most recent event
 * that actually carries a location opens on the event screen's own map.
 */
@Composable
fun MapScreen(
    armed: Boolean,
    liveTrackingEnabled: Boolean,
    intervalMinutes: Int,
    durationMinutes: Int,
    locationGranted: Boolean,
    lastLocatedEvent: EventUiModel?,
    onOpenEvent: (String) -> Unit,
    onOpenProtectionSetup: () -> Unit,
    onOpenHealthCheck: () -> Unit,
    geofenceEnabled: Boolean,
    zoneReadingFresh: Boolean,
    quietNow: Boolean,
    zones: List<SafeZone>,
    onToggleGeofence: (Boolean) -> Unit,
    geofenceIntervalMinutes: Int = 3,
    onGeofenceIntervalChange: (Int) -> Unit = {},
    onAddZone: (Int) -> Unit,
    onRemoveZone: (SafeZone) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = ShieldraTheme.semantic.protection
    // Resolved once here so the switch's own row can name it without a second stringResource call
    // inside a semantics lambda, where no composable is allowed.
    val zonesSwitchLabel = stringResource(R.string.safe_zones_enable)
    var newRadius by rememberSaveable { mutableStateOf(SafeZone.DEFAULT_RADIUS_M.toInt()) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = stringResource(R.string.map_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        // P3-2: the tab was named "Map" and this screen is not one — no tiles, no tile server, a
        // coordinate locator only inside an event's own detail screen. The line says what the screen
        // reports instead, so the owner is not left hunting for a street view that was never here.
        Text(
            text = stringResource(R.string.map_honest_scope),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Tracking status
        GlassCard(Modifier.fillMaxWidth()) {
            StatusRow(
                accent = accent,
                on = armed,
                title = stringResource(if (armed) R.string.map_armed else R.string.map_disarmed),
            )
            Spacer(Modifier.height(10.dp))
            StatusRow(
                accent = accent,
                on = liveTrackingEnabled,
                title = stringResource(if (liveTrackingEnabled) R.string.map_tracking_on else R.string.map_tracking_off),
            )
            if (liveTrackingEnabled) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.map_tracking_detail, intervalMinutes, durationMinutes),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            StatusRow(
                accent = accent,
                on = locationGranted,
                title = stringResource(if (locationGranted) R.string.map_location_granted else R.string.map_location_missing),
            )
            Spacer(Modifier.height(4.dp))
            Row {
                TextButton(onClick = onOpenProtectionSetup) {
                    Text(stringResource(R.string.map_open_protection))
                }
                TextButton(onClick = onOpenHealthCheck) {
                    Text(stringResource(R.string.map_open_health))
                }
            }
        }

        // Safe zones
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Shield, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.size(10.dp))
                Text(
                    text = stringResource(R.string.safe_zones_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                // The switch is the only control on this card and the card's title is a separate
                // semantics node, so without a name of its own a screen reader announces "switch, off"
                // and never says which switch or what it does. safe_zones_enable was written for this
                // row and referenced nowhere; it is the name now.
                ShieldraSwitch(
                    checked = geofenceEnabled,
                    onCheckedChange = { checked -> onToggleGeofence(checked) },
                    modifier = Modifier.semantics {
                        contentDescription = zonesSwitchLabel
                    },
                )
            }
            Spacer(Modifier.height(6.dp))
            // P3-2: the card lists places but never said how many, so an owner with three zones and
            // one that failed to save could not tell them apart. A count is a quantity, so Arabic gets
            // its own dual and few forms instead of an English number-plus-"places". With no zones the
            // empty-state line below already says it, so the count would only repeat it as "0 places".
            if (zones.isNotEmpty()) {
                Text(
                    text = pluralStringResource(R.plurals.safe_zones_count, zones.size, zones.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.safe_zones_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (geofenceEnabled && zones.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.safe_zones_quiet_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (geofenceEnabled) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.map_geofence_interval),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                listOf(1, 3, 5, 10, 15, 30).chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { minutes ->
                            ShieldraChip(
                                label = minutes.toString(),
                                selected = geofenceIntervalMinutes == minutes,
                                onClick = { onGeofenceIntervalChange(minutes) },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (armed && quietNow) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.safe_zone_quiet_now),
                    style = MaterialTheme.typography.bodySmall,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            // A-45 D2: a zone the phone cannot actually locate itself in protects nothing, and the
            // noisy guards then keep full strength. The owner is told that, not shown a switch that
            // quietly reads nothing.
            if (armed && geofenceEnabled && zones.isNotEmpty() && !zoneReadingFresh) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.safe_zone_sampler_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(10.dp))
            if (zones.isEmpty()) {
                Text(
                    text = stringResource(R.string.safe_zones_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                zones.sortedBy { it.name }.forEach { zone ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.LocationOn, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(
                            text = "${zone.name}  ·  ${zoneRadiusLabel(zone.zone.radiusMeters.toInt())}",
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onRemoveZone(zone) }) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.safe_zones_remove), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.safe_zones_radius),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SafeZone.RADIUS_CHOICES_M.forEach { choice ->
                    ShieldraChip(label = zoneRadiusLabel(choice), selected = choice == newRadius, onClick = { newRadius = choice })
                }
            }
            Spacer(Modifier.height(10.dp))
            Button(onClick = { onAddZone(newRadius) }) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text(stringResource(R.string.safe_zones_add))
            }
        }

        // Last recorded location
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.LocationOn, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.size(10.dp))
                Text(
                    text = stringResource(R.string.map_last_location),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(10.dp))
            val event = lastLocatedEvent
            if (event == null) {
                Text(
                    text = stringResource(R.string.map_no_location),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(event.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    event.timestampLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { onOpenEvent(event.id) }) {
                    Icon(Icons.Filled.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.map_open_event))
                }
            }
        }

        // Remote hint
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Shield, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                Spacer(Modifier.size(10.dp))
                Text(
                    text = stringResource(R.string.map_remote_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatusRow(accent: Color, on: Boolean, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val dot = if (on) accent else MaterialTheme.colorScheme.outline
        Spacer(
            Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(dot),
        )
        Spacer(Modifier.size(12.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}

/** G-14: the unit is a translated string, so the Arabic screen does not print Latin "km"/"m". */
@Composable
private fun zoneRadiusLabel(meters: Int): String =
    if (meters >= 1000) stringResource(R.string.safe_zone_radius_km, meters / 1000)
    else stringResource(R.string.safe_zone_radius_m, meters)
