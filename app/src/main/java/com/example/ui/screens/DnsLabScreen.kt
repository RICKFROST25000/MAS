package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Hexagon
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.DnsCodecMode
import com.example.core.DnsRecordType
import com.example.ui.DnsLabState
import com.example.ui.components.MetricTile
import com.example.ui.components.NocCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun DnsLabScreen(
    tunnelDomain: String,
    labState: DnsLabState,
    onPayloadChange: (String) -> Unit,
    onModeChange: (DnsCodecMode) -> Unit,
    onRecordTypeChange: (DnsRecordType) -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Column {
                    Text("DNS Codec Lab", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Inspect RFC 4648 label framing & RFC 1035 wire queries for $tunnelDomain",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                NocCard {
                    SectionHeader(
                        title = "Payload & Codec",
                        icon = Icons.Rounded.Science,
                    )
                    OutlinedTextField(
                        value = labState.inputPayload,
                        onValueChange = onPayloadChange,
                        label = { Text("Sample Tunnel Payload (UTF-8)") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("dns_lab_payload_input"),
                    )
                    Text("Encoding Mode", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(DnsCodecMode.entries) { mode ->
                            FilterChip(
                                selected = labState.mode == mode,
                                onClick = { onModeChange(mode) },
                                label = { Text(mode.label) },
                            )
                        }
                    }
                    Text("DNS Query Record Type", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(DnsRecordType.entries) { type ->
                            FilterChip(
                                selected = labState.recordType == type,
                                onClick = { onRecordTypeChange(type) },
                                label = { Text(type.label) },
                            )
                        }
                    }
                }
            }

            val encoded = labState.encodedResult
            if (encoded != null) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MetricTile(
                            label = "FQDN Length",
                            value = "${encoded.fqdn.length}",
                            unit = "/ 253 B",
                            accentColor = if (encoded.isValidDnsLength) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "Wire Packet",
                            value = "${labState.wireByteCount}",
                            unit = "bytes",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                item {
                    NocCard {
                        SectionHeader(
                            title = "Encoded DNS Query Name",
                            subtitle = encoded.validationNote,
                            icon = Icons.Rounded.Code,
                            trailing = {
                                val ok = labState.roundTripMatches == true
                                StatusPill(
                                    label = if (ok) "ROUND-TRIP OK" else "MISMATCH",
                                    color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    containerColor = if (ok) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer,
                                    showDot = false,
                                )
                            },
                        )
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Text(
                                text = encoded.fqdn,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Medium,
                                ),
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                        Text(
                            text = "Decoded check: ${labState.roundTripDecoded}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (labState.wireHexDump.isNotBlank()) {
                    item {
                        NocCard {
                            SectionHeader(
                                title = "RFC 1035 Wire Hex Preview",
                                subtitle = "Header (12B) + QNAME labels + QTYPE (${labState.recordType.label}) + QCLASS (IN)",
                                icon = Icons.Rounded.Hexagon,
                            )
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Text(
                                    text = labState.wireHexDump,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
