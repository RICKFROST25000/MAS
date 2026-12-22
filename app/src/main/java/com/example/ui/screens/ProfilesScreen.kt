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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoMode
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.DuplicationNegotiator
import com.example.core.EncryptionMethod
import com.example.core.MasterDnsTomlGenerator
import com.example.core.ProfileValidator
import com.example.core.VpnConstants
import com.example.core.VpnProfile
import com.example.ui.components.NocCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

@Composable
fun ProfilesScreen(
    profiles: List<VpnProfile>,
    activeProfile: VpnProfile,
    onSelectProfile: (String) -> Unit,
    onUpdateProfile: (VpnProfile) -> Unit,
    onSaveConfig: (VpnProfile) -> Unit,
    onResetProfile: (String) -> Unit,
) {
    val context = LocalContext.current
    var showSecretKey by remember { mutableStateOf(false) }
    var showSocksPass by remember { mutableStateOf(false) }

    val validation = remember(activeProfile) { ProfileValidator.validate(activeProfile) }
    val negotiation = remember(activeProfile) {
        DuplicationNegotiator.negotiate(
            activeProfile.packetDuplicationCount,
            activeProfile.setupPacketDuplicationCount,
            activeProfile.serverCapability,
        )
    }
    val tomlPreview = remember(activeProfile) {
        MasterDnsTomlGenerator.generate(activeProfile, redactSecrets = true).clientConfigToml
    }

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
                    Text("VPN Profiles", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Exactly 3 independent profiles with packet duplication 1–12",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Exact 3-profile tabs
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(profiles, key = { it.id }) { profile ->
                        FilterChip(
                            selected = profile.id == activeProfile.id,
                            onClick = { onSelectProfile(profile.id) },
                            label = { Text(profile.name, maxLines = 1) },
                            modifier = Modifier.testTag("profile_tab_${profile.id}"),
                        )
                    }
                }
            }

            // Duplication Controls (1..12) & Setup Duplication (normal..12)
            item {
                NocCard {
                    SectionHeader(
                        title = "Packet Duplication",
                        subtitle = "Controlled by MasterDnsVPN (never tun2socks)",
                        icon = Icons.Rounded.Tune,
                    )

                    // Normal duplication slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("PACKET_DUPLICATION_COUNT", style = MaterialTheme.typography.labelMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            StatusPill(
                                label = "REQ ${negotiation.requestedDuplication}",
                                color = MaterialTheme.colorScheme.secondary,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                showDot = false,
                            )
                            StatusPill(
                                label = "EFF ${negotiation.effectiveDuplication}",
                                color = if (negotiation.isNormalCappedByServer) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                containerColor = if (negotiation.isNormalCappedByServer) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
                                showDot = false,
                            )
                        }
                    }

                    Slider(
                        value = activeProfile.packetDuplicationCount.toFloat(),
                        onValueChange = { raw ->
                            val newNormal = raw.roundToInt().coerceIn(VpnConstants.MIN_DUPLICATION, VpnConstants.MAX_DUPLICATION)
                            val newSetup = activeProfile.setupPacketDuplicationCount.coerceAtLeast(newNormal)
                            onUpdateProfile(
                                activeProfile.copy(
                                    packetDuplicationCount = newNormal,
                                    setupPacketDuplicationCount = newSetup,
                                )
                            )
                        },
                        valueRange = VpnConstants.MIN_DUPLICATION.toFloat()..VpnConstants.MAX_DUPLICATION.toFloat(),
                        steps = 10,
                        modifier = Modifier.testTag("duplication_slider"),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        listOf(1, 4, 8, 12).forEach { preset ->
                            FilterChip(
                                selected = activeProfile.packetDuplicationCount == preset,
                                onClick = {
                                    onUpdateProfile(
                                        activeProfile.copy(
                                            packetDuplicationCount = preset,
                                            setupPacketDuplicationCount = activeProfile.setupPacketDuplicationCount.coerceAtLeast(preset),
                                        )
                                    )
                                },
                                label = { Text("${preset}x") },
                                modifier = Modifier.testTag("dup_preset_$preset"),
                            )
                        }
                    }

                    // Independent Setup packet duplication
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("SETUP_PACKET_DUPLICATION_COUNT", style = MaterialTheme.typography.labelMedium)
                        Text(
                            text = "${negotiation.effectiveSetupDuplication}x (min ${activeProfile.packetDuplicationCount}x)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val setupMin = activeProfile.packetDuplicationCount.toFloat()
                    val setupMax = VpnConstants.MAX_DUPLICATION.toFloat()
                    val setupSteps = (VpnConstants.MAX_DUPLICATION - activeProfile.packetDuplicationCount - 1).coerceAtLeast(0)
                    Slider(
                        value = activeProfile.setupPacketDuplicationCount.toFloat().coerceIn(setupMin, setupMax),
                        onValueChange = { raw ->
                            val newSetup = raw.roundToInt().coerceIn(activeProfile.packetDuplicationCount, VpnConstants.MAX_DUPLICATION)
                            onUpdateProfile(activeProfile.copy(setupPacketDuplicationCount = newSetup))
                        },
                        enabled = activeProfile.packetDuplicationCount < VpnConstants.MAX_DUPLICATION,
                        valueRange = setupMin..setupMax,
                        steps = setupSteps,
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.secondary,
                            activeTrackColor = MaterialTheme.colorScheme.secondary,
                        ),
                        modifier = Modifier.testTag("setup_duplication_slider"),
                    )

                    Text(
                        text = negotiation.explanation,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (negotiation.isNormalCappedByServer || negotiation.isSetupCappedByServer) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }

            // VPS Capability Limit Testing / Negotiation
            item {
                NocCard {
                    SectionHeader(
                        title = "Server Capability Limit",
                        subtitle = "Optional VPS-advertised cap — never overwrites saved preference",
                        icon = Icons.Rounded.WarningAmber,
                    )
                    val capOptions: List<Int?> = listOf(null, 4, 6, 8, 10, 12)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(capOptions) { cap ->
                            FilterChip(
                                selected = activeProfile.serverCapability.advertisedMaxDuplication == cap,
                                onClick = {
                                    onUpdateProfile(
                                        activeProfile.copy(
                                            serverCapability = activeProfile.serverCapability.copy(
                                                advertisedMaxDuplication = cap,
                                                negotiatedAtEpochMs = System.currentTimeMillis(),
                                                note = if (cap == null) {
                                                    "Server has not advertised a duplication limit."
                                                } else {
                                                    "Server advertised maximum duplication level $cap."
                                                },
                                            )
                                        )
                                    )
                                },
                                label = { Text(if (cap == null) "Unadvertised" else "Max $cap") },
                                modifier = Modifier.testTag("server_cap_${cap ?: "none"}"),
                            )
                        }
                    }
                    Text(
                        text = "Note: Client duplication is separate from server-side PACKET_BLOCK_CONTROL_DUPLICATION.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Optional Adaptive Packet Duplication
            item {
                NocCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.AutoMode, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("Adaptive Duplication (Optional)", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Scales by sustained loss/retransmission only — never latency alone.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            checked = activeProfile.adaptiveDuplicationEnabled,
                            onCheckedChange = { onUpdateProfile(activeProfile.copy(adaptiveDuplicationEnabled = it)) },
                            modifier = Modifier.testTag("adaptive_duplication_switch"),
                        )
                    }
                    if (activeProfile.adaptiveDuplicationEnabled) {
                        val floorMax = activeProfile.packetDuplicationCount.coerceAtLeast(1)
                        Text(
                            text = "Adaptive floor: ${activeProfile.adaptiveMinDuplication.coerceAtMost(floorMax)}x → ceiling: ${negotiation.effectiveDuplication}x",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary,
                        )
                        Slider(
                            value = activeProfile.adaptiveMinDuplication.coerceIn(1, floorMax).toFloat(),
                            onValueChange = {
                                onUpdateProfile(
                                    activeProfile.copy(adaptiveMinDuplication = it.roundToInt().coerceIn(1, floorMax))
                                )
                            },
                            enabled = floorMax > 1,
                            valueRange = 1f..floorMax.toFloat(),
                            steps = (floorMax - 2).coerceAtLeast(0),
                        )
                    }
                }
            }

            // Identity, Encryption & SOCKS5 settings
            item {
                NocCard {
                    SectionHeader(
                        title = "Tunnel & Encryption",
                        subtitle = activeProfile.effectiveConfigFileName,
                        icon = Icons.Rounded.Lock,
                    )
                    OutlinedTextField(
                        value = activeProfile.tunnelDomain,
                        onValueChange = { onUpdateProfile(activeProfile.copy(tunnelDomain = it)) },
                        label = { Text("Tunnel Domain (NS-delegated)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tunnel_domain_input"),
                    )
                    Text("DATA_ENCRYPTION_METHOD", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(EncryptionMethod.entries) { method ->
                            FilterChip(
                                selected = activeProfile.encryptionMethod == method,
                                onClick = { onUpdateProfile(activeProfile.copy(encryptionMethod = method)) },
                                label = { Text(method.label) },
                            )
                        }
                    }
                    if (activeProfile.encryptionMethod.requiresKey) {
                        OutlinedTextField(
                            value = activeProfile.encryptionKey,
                            onValueChange = { onUpdateProfile(activeProfile.copy(encryptionKey = it)) },
                            label = { Text("Shared ENCRYPTION_KEY") },
                            singleLine = true,
                            visualTransformation = if (showSecretKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showSecretKey = !showSecretKey }) {
                                    Icon(
                                        imageVector = if (showSecretKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = stringResource(R.string.cd_toggle_secret),
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("encryption_key_input"),
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = activeProfile.socksListenIp,
                            onValueChange = { onUpdateProfile(activeProfile.copy(socksListenIp = it)) },
                            label = { Text("SOCKS5 IP") },
                            singleLine = true,
                            modifier = Modifier.weight(1.3f),
                        )
                        OutlinedTextField(
                            value = activeProfile.socksListenPort.toString(),
                            onValueChange = { raw ->
                                raw.toIntOrNull()?.let { onUpdateProfile(activeProfile.copy(socksListenPort = it)) }
                            },
                            label = { Text("Port") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(0.7f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("SOCKS5 Auth (RFC 1929)", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = activeProfile.socksAuthEnabled,
                            onCheckedChange = { onUpdateProfile(activeProfile.copy(socksAuthEnabled = it)) },
                        )
                    }
                    if (activeProfile.socksAuthEnabled) {
                        OutlinedTextField(
                            value = activeProfile.socksUsername,
                            onValueChange = { onUpdateProfile(activeProfile.copy(socksUsername = it)) },
                            label = { Text("SOCKS5_USER") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = activeProfile.socksPassword,
                            onValueChange = { onUpdateProfile(activeProfile.copy(socksPassword = it)) },
                            label = { Text("SOCKS5_PASS") },
                            singleLine = true,
                            visualTransformation = if (showSocksPass) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showSocksPass = !showSocksPass }) {
                                    Icon(
                                        imageVector = if (showSocksPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = stringResource(R.string.cd_toggle_secret),
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Enable IPv6 TUN route (::/0)", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = activeProfile.enableIpv6Routing,
                            onCheckedChange = { onUpdateProfile(activeProfile.copy(enableIpv6Routing = it)) },
                        )
                    }
                    Text(
                        text = "TUN MTU: ${activeProfile.mtu}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Slider(
                        value = activeProfile.mtu.toFloat(),
                        onValueChange = { onUpdateProfile(activeProfile.copy(mtu = it.roundToInt())) },
                        valueRange = VpnConstants.MIN_MTU.toFloat()..VpnConstants.MAX_MTU.toFloat(),
                    )
                }
            }

            // Validation messages
            if (validation.issues.isNotEmpty()) {
                item {
                    NocCard(
                        borderColor = if (validation.isValid) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.error.copy(alpha = 0.6f),
                    ) {
                        validation.issues.forEach { issue ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = if (issue.isWarning) Icons.Rounded.WarningAmber else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (issue.isWarning) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = issue.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                    }
                }
            }

            // Independent TOML Preview (Redacted)
            item {
                NocCard {
                    SectionHeader(
                        title = "Generated TOML Preview",
                        subtitle = "Secrets redacted in preview",
                        icon = Icons.Rounded.Code,
                        trailing = {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText("MasterDnsVPN TOML", tomlPreview))
                                },
                            ) {
                                Icon(
                                    Icons.Rounded.ContentCopy,
                                    contentDescription = stringResource(R.string.cd_copy_config),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                    )
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            text = tomlPreview,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Normal,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = { onSaveConfig(activeProfile) },
                            enabled = validation.isValid,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("save_profile_toml_button"),
                        ) {
                            Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Write TOML")
                        }
                        OutlinedButton(
                            onClick = { onResetProfile(activeProfile.id) },
                            modifier = Modifier.testTag("reset_profile_button"),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reset")
                        }
                    }
                }
            }
        }
    }
}
