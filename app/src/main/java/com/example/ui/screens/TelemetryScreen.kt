package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.CheckStatus
import com.example.core.CompatibilityCheckItem
import com.example.core.DuplicationNegotiator
import com.example.core.LogSeverity
import com.example.core.ProfileTelemetry
import com.example.core.StructuredLogEvent
import com.example.core.TelemetrySource
import com.example.core.VpnErrorCode
import com.example.core.VpnProfile
import com.example.ui.components.MetricTile
import com.example.ui.components.NocCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.SourceBadge
import com.example.ui.components.StatusPill
import com.example.ui.components.formatBytes
import com.example.ui.components.formatUptime
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun TelemetryScreen(
    activeProfile: VpnProfile,
    telemetry: ProfileTelemetry?,
    uptimeSeconds: Long,
    compatibilityChecks: List<CompatibilityCheckItem>,
    logs: List<StructuredLogEvent>,
    isProbing: Boolean,
    onProbeSocks: () -> Unit,
    onClearLogs: () -> Unit,
    onBuildReport: () -> String,
) {
    val context = LocalContext.current
    var selectedErrorFilter by remember { mutableStateOf<VpnErrorCode?>(null) }
    val negotiation = remember(activeProfile) {
        DuplicationNegotiator.negotiate(
            activeProfile.packetDuplicationCount,
            activeProfile.setupPacketDuplicationCount,
            activeProfile.serverCapability,
        )
    }

    val filteredLogs = remember(logs, selectedErrorFilter) {
        if (selectedErrorFilter == null) logs else logs.filter { it.errorCode == selectedErrorFilter }
    }

    val effTel = telemetry ?: ProfileTelemetry(
        profileId = activeProfile.id,
        requestedDuplicationLevel = negotiation.requestedDuplication,
        effectiveDuplicationLevel = negotiation.effectiveDuplication,
        requestedSetupDuplicationLevel = negotiation.requestedSetupDuplication,
        effectiveSetupDuplicationLevel = negotiation.effectiveSetupDuplication,
        resolverTotalCount = activeProfile.resolvers.size,
    )

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Telemetry & Logs", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            activeProfile.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            val report = onBuildReport()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("VICTOR-SALAKI Report", report))
                        },
                        modifier = Modifier.testTag("export_report_button"),
                    ) {
                        Icon(Icons.Rounded.IosShare, contentDescription = stringResource(R.string.cd_export_report), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Copy")
                    }
                }
            }

            // Independent Profile Telemetry
            item {
                NocCard {
                    SectionHeader(
                        title = "Profile Telemetry",
                        subtitle = "Independent per profile — zero log scraping",
                        icon = Icons.Rounded.Assessment,
                        trailing = { SourceBadge(effTel.dataSource) },
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile(
                            label = "Uptime",
                            value = formatUptime(uptimeSeconds),
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "Reconnects",
                            value = "${effTel.reconnectionCount}",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile(
                            label = "Total UL",
                            value = formatBytes(effTel.totalUploadBytes),
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "Total DL",
                            value = formatBytes(effTel.totalDownloadBytes),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile(
                            label = "Dup Overhead",
                            value = "${"%.0f".format(effTel.duplicationOverheadPercent)}%",
                            unit = if (effTel.isOverheadEstimated) "est." else "meas.",
                            accentColor = if (effTel.isOverheadEstimated) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "Packet Loss",
                            value = effTel.packetLossPercent?.let { "%.1f%%".format(it) } ?: "—",
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = "Original packets: ${effTel.originalTunnelPackets} · Transmitted copies: ${effTel.transmittedPacketCopies} · " +
                            "Req/Eff Dup: ${negotiation.requestedDuplication}/${negotiation.effectiveDuplication} (Setup: ${negotiation.requestedSetupDuplication}/${negotiation.effectiveSetupDuplication})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (effTel.isOverheadEstimated) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SourceBadge(TelemetrySource.ESTIMATED)
                            Text(
                                text = "Duplication overhead is estimated from (${negotiation.effectiveDuplication}x - 1) until live packets flow.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // TCP / UDP / DNS / QUIC Compatibility Matrix
            item {
                NocCard {
                    SectionHeader(
                        title = "Protocol Compatibility",
                        subtitle = "TCP success never assumes UDP compatibility",
                        icon = Icons.Rounded.FactCheck,
                        trailing = {
                            Button(
                                onClick = onProbeSocks,
                                enabled = !isProbing,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("run_compat_probe_button"),
                            ) {
                                Text("Probe")
                            }
                        },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        compatibilityChecks.forEach { item ->
                            val (fg, bg) = when (item.status) {
                                CheckStatus.PASS -> MaterialTheme.colorScheme.primary to MaterialTheme.colorScheme.primaryContainer
                                CheckStatus.FAIL -> MaterialTheme.colorScheme.error to MaterialTheme.colorScheme.errorContainer
                                CheckStatus.UNSUPPORTED -> MaterialTheme.colorScheme.tertiary to MaterialTheme.colorScheme.tertiaryContainer
                                CheckStatus.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.capability, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        item.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                StatusPill(item.status.label, fg, bg, showDot = false)
                            }
                        }
                    }
                }
            }

            // Structured JSON Log Stream
            item {
                NocCard {
                    SectionHeader(
                        title = "Structured Error & Event Log",
                        subtitle = "${filteredLogs.size} events · All secrets automatically redacted",
                        icon = Icons.Rounded.Terminal,
                        trailing = {
                            IconButton(onClick = onClearLogs) {
                                Icon(
                                    Icons.Rounded.DeleteSweep,
                                    contentDescription = stringResource(R.string.cd_clear_logs),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        },
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            FilterChip(
                                selected = selectedErrorFilter == null,
                                onClick = { selectedErrorFilter = null },
                                label = { Text("ALL") },
                            )
                        }
                        items(VpnErrorCode.entries) { code ->
                            FilterChip(
                                selected = selectedErrorFilter == code,
                                onClick = { selectedErrorFilter = if (selectedErrorFilter == code) null else code },
                                label = { Text(code.label, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                    if (filteredLogs.isEmpty()) {
                        Text(
                            text = "No matching events recorded.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            filteredLogs.take(40).forEach { event ->
                                val borderColor = when (event.severity) {
                                    LogSeverity.ERROR -> MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
                                    LogSeverity.WARN -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)
                                    LogSeverity.INFO -> MaterialTheme.colorScheme.outlineVariant
                                }
                                Surface(
                                    shape = MaterialTheme.shapes.extraSmall,
                                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                    border = BorderStroke(1.dp, borderColor),
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(
                                                text = "[${event.severity.name}] ${event.component}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = when (event.severity) {
                                                    LogSeverity.ERROR -> MaterialTheme.colorScheme.error
                                                    LogSeverity.WARN -> MaterialTheme.colorScheme.tertiary
                                                    LogSeverity.INFO -> MaterialTheme.colorScheme.secondary
                                                },
                                            )
                                            if (event.errorCode != null) {
                                                Text(
                                                    text = event.errorCode.label,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        }
                                        Text(
                                            text = event.message,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                            color = MaterialTheme.colorScheme.onSurface,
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
