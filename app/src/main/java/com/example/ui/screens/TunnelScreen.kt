package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.DuplicationNegotiator
import com.example.core.ProfileTelemetry
import com.example.core.TunnelPhase
import com.example.core.VpnConstants
import com.example.core.VpnErrorCode
import com.example.core.VpnProfile
import com.example.ui.components.ArchitecturePipelineBar
import com.example.ui.components.MetricTile
import com.example.ui.components.NocCard
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.formatUptime
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.vpn.NativeArtifactStatus

@Composable
fun TunnelScreen(
    profiles: List<VpnProfile>,
    activeProfile: VpnProfile,
    telemetry: ProfileTelemetry?,
    phase: TunnelPhase,
    statusDetail: String,
    lastErrorCode: VpnErrorCode?,
    lastErrorMessage: String?,
    networkSummary: String,
    uptimeSeconds: Long,
    nativeStatus: NativeArtifactStatus,
    onToggleConnect: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenResolvers: () -> Unit,
    onProbeSocks: () -> Unit,
) {
    val negotiation = DuplicationNegotiator.negotiate(
        activeProfile.packetDuplicationCount,
        activeProfile.setupPacketDuplicationCount,
        activeProfile.serverCapability,
    )

    val ringColor by animateColorAsState(
        targetValue = when (phase) {
            TunnelPhase.CONNECTED -> MaterialTheme.colorScheme.primary
            TunnelPhase.ERROR -> MaterialTheme.colorScheme.error
            TunnelPhase.DISCONNECTED -> MaterialTheme.colorScheme.outline
            else -> MaterialTheme.colorScheme.secondary
        },
        label = "ring_color",
    )

    val pulse = rememberInfiniteTransition(label = "pulse")
    val pulseRadius by pulse.animateFloat(
        initialValue = 1f,
        targetValue = 1.14f,
        animationSpec = infiniteRepeatable(tween(1200), RepeatMode.Reverse),
        label = "pulse_scale",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        ringColor.copy(alpha = 0.08f),
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.background,
                    )
                )
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header bar
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "VICTOR-SALAKI",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = "VpnService · tun2socks ${VpnConstants.TUN2SOCKS_PINNED_TAG} · MasterDnsVPN",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    StatusPill(
                        label = networkSummary,
                        color = MaterialTheme.colorScheme.secondary,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    )
                }
            }

            // Hero Connect Ring
            item {
                val toggleCd = stringResource(R.string.cd_vpn_toggle)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(164.dp)
                            .drawBehind {
                                val baseRadius = size.minDimension / 2f
                                val outerR = if (phase.isTransitioning || phase == TunnelPhase.CONNECTED) {
                                    baseRadius * pulseRadius
                                } else {
                                    baseRadius
                                }
                                drawCircle(
                                    color = ringColor.copy(alpha = 0.12f),
                                    radius = outerR,
                                )
                                drawCircle(
                                    color = ringColor.copy(alpha = 0.55f),
                                    radius = baseRadius - 6.dp.toPx(),
                                    style = Stroke(width = 3.dp.toPx()),
                                )
                            }
                            .padding(18.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(
                                        ringColor.copy(alpha = 0.24f),
                                        MaterialTheme.colorScheme.surfaceContainer,
                                    )
                                )
                            )
                            .semantics { contentDescription = toggleCd }
                            .clickable(role = Role.Button, onClick = onToggleConnect)
                            .testTag("vpn_connect_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = ringColor,
                                modifier = Modifier.size(44.dp),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = when {
                                    phase == TunnelPhase.CONNECTED -> stringResource(R.string.vpn_disconnect)
                                    phase.isTransitioning -> stringResource(R.string.vpn_cancel)
                                    else -> stringResource(R.string.vpn_connect)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    Text(
                        text = phase.label.uppercase(),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = ringColor,
                    )
                    Text(
                        text = statusDetail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }

            // Structured error callout if present
            if (lastErrorCode != null) {
                item {
                    NocCard(
                        borderColor = MaterialTheme.colorScheme.error.copy(alpha = 0.6f),
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = lastErrorCode.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(
                            text = lastErrorMessage ?: lastErrorCode.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            // Native engine readiness banner (honest status when Go AAR/SO not bundled yet)
            if (!nativeStatus.fullyReadyForRealTraffic) {
                item {
                    NocCard(
                        borderColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.25f),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Native Go Artifacts Pending CI Build",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        Text(
                            text = "${nativeStatus.tun2SocksDetail}. ${nativeStatus.masterDnsDetail}. " +
                                "Real packet forwarding activates automatically once the GitHub Actions workflow stages the ARM64/ARMv7 libraries.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            }

            // Exact 3-Profile Selector
            item {
                NocCard {
                    SectionHeader(
                        title = "Active Profile (3 Total)",
                        subtitle = "Each profile keeps independent TOML, resolvers & duplication",
                        icon = Icons.Rounded.Security,
                        trailing = {
                            OutlinedButton(
                                onClick = onOpenProfiles,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.testTag("manage_profiles_button"),
                            ) {
                                Text("Edit", style = MaterialTheme.typography.labelLarge)
                            }
                        },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        profiles.forEach { profile ->
                            val isSelected = profile.id == activeProfile.id
                            val pNeg = DuplicationNegotiator.negotiate(
                                profile.packetDuplicationCount,
                                profile.setupPacketDuplicationCount,
                                profile.serverCapability,
                            )
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectProfile(profile.id) }
                                    .testTag("select_${profile.id}"),
                                shape = MaterialTheme.shapes.small,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                ),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Rounded.CheckCircle,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                            Text(
                                                text = profile.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Text(
                                            text = "${profile.resolverBalancingStrategy.label} · ${profile.encryptionMethod.label}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    StatusPill(
                                        label = if (pNeg.isNormalCappedByServer) {
                                            "DUP ${pNeg.effectiveDuplication}/${pNeg.requestedDuplication}"
                                        } else {
                                            "DUP ${pNeg.effectiveDuplication}x"
                                        },
                                        color = if (pNeg.isNormalCappedByServer) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                                        containerColor = if (pNeg.isNormalCappedByServer) {
                                            MaterialTheme.colorScheme.tertiaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.primaryContainer
                                        },
                                        showDot = false,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Traffic Pipeline Card
            item {
                NocCard {
                    SectionHeader(
                        title = "Traffic Architecture Path",
                        subtitle = "Strict VpnService → tun2socks → MasterDnsVPN",
                        icon = Icons.Rounded.NetworkCheck,
                    )
                    ArchitecturePipelineBar(
                        phase = phase,
                        socksEndpoint = activeProfile.socksEndpoint,
                        duplicationEffective = negotiation.effectiveDuplication,
                    )
                }
            }

            // Quick Metrics Grid
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Uptime",
                        value = formatUptime(uptimeSeconds),
                        accentColor = if (phase == TunnelPhase.CONNECTED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Duplication",
                        value = "${negotiation.effectiveDuplication}x",
                        unit = "setup ${negotiation.effectiveSetupDuplication}x",
                        accentColor = if (negotiation.isNormalCappedByServer) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Avg Latency",
                        value = telemetry?.avgResolverLatencyMs?.let { "%.1f".format(it) } ?: "—",
                        unit = if (telemetry?.avgResolverLatencyMs != null) "ms" else "",
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Resolvers",
                        value = "${activeProfile.resolvers.count { it.enabled }}/${activeProfile.resolvers.size}",
                        unit = "enabled",
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Quick diagnostic actions
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenResolvers,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("quick_test_resolvers_button"),
                    ) {
                        Icon(Icons.Rounded.Dns, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Resolvers")
                    }
                    OutlinedButton(
                        onClick = onProbeSocks,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("probe_socks5_button"),
                    ) {
                        Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Probe SOCKS5")
                    }
                }
            }
        }
    }
}
