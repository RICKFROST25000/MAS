package com.example.ui.screens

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.ResolverBalancingStrategy
import com.example.core.VpnProfile
import com.example.ui.components.NocCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill

@Composable
fun ResolversScreen(
    activeProfile: VpnProfile,
    testingIds: Set<String>,
    onUpdateProfile: (VpnProfile) -> Unit,
    onAddResolver: (String, String, String) -> Unit,
    onRemoveResolver: (String) -> Unit,
    onToggleResolver: (String) -> Unit,
    onTestAll: () -> Unit,
) {
    var newAddress by remember { mutableStateOf("") }
    var newPort by remember { mutableStateOf("53") }
    var newLabel by remember { mutableStateOf("") }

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
                        Text("DNS Resolvers", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            activeProfile.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = onTestAll,
                        enabled = testingIds.isEmpty(),
                        modifier = Modifier.testTag("test_all_resolvers_button"),
                    ) {
                        if (testingIds.isNotEmpty()) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text("Probe All")
                    }
                }
            }

            // Resolver balancing strategy (0..9)
            item {
                NocCard {
                    SectionHeader(
                        title = "Balancing Strategy",
                        subtitle = "Code ${activeProfile.resolverBalancingStrategy.code}: ${activeProfile.resolverBalancingStrategy.description}",
                        icon = Icons.Rounded.Balance,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ResolverBalancingStrategy.entries) { strategy ->
                            FilterChip(
                                selected = activeProfile.resolverBalancingStrategy == strategy,
                                onClick = {
                                    onUpdateProfile(activeProfile.copy(resolverBalancingStrategy = strategy))
                                },
                                label = { Text("${strategy.code} · ${strategy.label}") },
                            )
                        }
                    }
                }
            }

            // Honest testing note
            item {
                NocCard(
                    borderColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f),
                ) {
                    Text(
                        text = "Plain DNS replies do NOT prove MasterDnsVPN tunnel health. " +
                            "Each probe reports Plain DNS separately from Verified Tunnel Session health.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Add Resolver Card
            item {
                NocCard {
                    SectionHeader(
                        title = "Add Resolver",
                        icon = Icons.Rounded.Add,
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newAddress,
                            onValueChange = { newAddress = it },
                            label = { Text("IPv4 Address") },
                            placeholder = { Text("94.140.14.14") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1.4f)
                                .testTag("resolver_address_input"),
                        )
                        OutlinedTextField(
                            value = newPort,
                            onValueChange = { newPort = it },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(0.6f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newLabel,
                            onValueChange = { newLabel = it },
                            label = { Text("Label (optional)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Button(
                            onClick = {
                                onAddResolver(newAddress, newPort, newLabel)
                                if (newAddress.isNotBlank()) {
                                    newAddress = ""
                                    newPort = "53"
                                    newLabel = ""
                                }
                            },
                            modifier = Modifier.testTag("add_resolver_button"),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.cd_add_resolver), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add")
                        }
                    }
                }
            }

            // Resolver List
            items(activeProfile.resolvers, key = { it.id }) { resolver ->
                val isTesting = resolver.id in testingIds
                NocCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(
                                imageVector = Icons.Rounded.Dns,
                                contentDescription = null,
                                tint = if (resolver.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(resolver.hostPort, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    resolver.label.ifBlank { "DNS Resolver" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(
                                checked = resolver.enabled,
                                onCheckedChange = { onToggleResolver(resolver.id) },
                            )
                            IconButton(
                                onClick = { onRemoveResolver(resolver.id) },
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(R.string.cd_remove_resolver),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val plainPill = when {
                            isTesting -> Triple("PROBING…", MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.secondaryContainer)
                            resolver.plainDnsSuccess == true -> Triple("PLAIN DNS: OK", MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.secondaryContainer)
                            resolver.plainDnsSuccess == false -> Triple("PLAIN DNS: FAIL", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.errorContainer)
                            else -> Triple("PLAIN DNS: —", MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.surfaceContainerHigh)
                        }
                        StatusPill(plainPill.first, plainPill.second, plainPill.third, showDot = false)

                        val tunnelPill = when (resolver.tunnelSessionSuccess) {
                            true -> Triple("TUNNEL: VERIFIED", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer)
                            false -> Triple("TUNNEL: FAIL", MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.errorContainer)
                            null -> Triple("TUNNEL: UNVERIFIED", MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.tertiaryContainer)
                        }
                        StatusPill(tunnelPill.first, tunnelPill.second, tunnelPill.third, showDot = false)
                    }

                    if (resolver.responseTimeMs != null || resolver.packetLossPercent != null) {
                        Text(
                            text = "RTT: ${resolver.responseTimeMs?.let { "%.1f ms".format(it) } ?: "—"} · " +
                                "Loss: ${resolver.packetLossPercent?.let { "%.0f%%".format(it) } ?: "—"} · " +
                                "UL/DL MTU: ${resolver.uploadMtu ?: "—"}/${resolver.downloadMtu ?: "—"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
