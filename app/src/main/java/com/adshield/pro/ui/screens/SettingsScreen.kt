package com.adshield.pro.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Policy
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adshield.pro.data.local.preferences.AppSettingsState
import com.adshield.pro.data.local.preferences.DarkThemePreference
import com.adshield.pro.domain.model.AppExclusionInfo
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import com.adshield.pro.domain.model.ResolverConfigValidator
import com.adshield.pro.ui.theme.CyberCyan
import com.adshield.pro.ui.theme.EmeraldPrimary
import com.adshield.pro.ui.components.SettingsSearchPanel
import com.adshield.pro.ui.theme.WarningAmber
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    showAboutScreen: Boolean,
    onOpenAbout: () -> Unit,
    onCloseAbout: () -> Unit,
    settings: AppSettingsState,
    installedApps: List<AppExclusionInfo>,
    onUpdateResolverConfig: (DnsResolverConfig) -> Unit,
    onLoadInstalledApps: () -> Unit,
    onToggleAppExclusion: (String, Boolean) -> Unit,
    onToggleAutoStartBoot: (Boolean) -> Unit,
    onChangeThemePreference: (DarkThemePreference) -> Unit,
    onExportBackupJson: suspend () -> String,
    onRestoreBackupJson: (String) -> Unit,
    // --- EV-006 / EV-008 / EV-010 (defaults keep any older call site compiling) ---
    adaptiveRules: List<com.adshield.pro.core.rules.AdaptiveRule> = emptyList(),
    appSummaries: List<com.adshield.pro.core.stats.AppSummary> = emptyList(),
    bypassStatus: String = "",
    onToggleAdaptiveRules: (Boolean) -> Unit = {},
    onToggleBypassVisibility: (Boolean) -> Unit = {},
    onAdaptiveConsent: (String, Boolean) -> Unit = { _, _ -> },
    onAdaptiveBreakage: (String) -> Unit = {},
    // --- R5-03: redacted DNS-engine diagnostics for the About screen ---
    dnsDiagnostics: String = "",
    // --- R10-11: quiet hours ---
    onToggleQuietHours: (Boolean) -> Unit = {},
    onChangeQuietHoursWindow: (Int, Int) -> Unit = { _, _ -> }
) {
    if (showAboutScreen) {
        AboutScreen(onBack = onCloseAbout, diagnostics = dnsDiagnostics)
        return
    }

    var showAppExclusionDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var showPrivacyPolicyDialog by remember { mutableStateOf(false) }
    var backupJsonBuffer by remember { mutableStateOf("") }

    var customDohInput by remember(settings.resolverConfig) {
        mutableStateOf(settings.resolverConfig.customDohUrl)
    }
    var customDotInput by remember(settings.resolverConfig) {
        mutableStateOf(settings.resolverConfig.customDotHost)
    }
    var customIpv4Input by remember(settings.resolverConfig) {
        mutableStateOf(settings.resolverConfig.customPrimaryIpv4)
    }
    var resolverError by rememberSaveable { mutableStateOf<String?>(null) }

    val coroutineScope = rememberCoroutineScope()

    fun validateResolver(candidate: DnsResolverConfig): Boolean {
        val error = ResolverConfigValidator.validate(candidate)
        resolverError = error
        return error == null
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Control Center",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Your network, privacy, apps, and recovery settings in one place.",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        EmeraldPrimary.copy(alpha = 0.18f),
                                        CyberCyan.copy(alpha = 0.08f),
                                        Color.Transparent
                                    )
                                )
                            )
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Active protection profile",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        SettingsSummaryRow(
                            icon = Icons.Default.Dns,
                            label = "Resolver",
                            value = "${settings.resolverConfig.protocol.label} • ${settings.resolverConfig.preset.displayName}",
                            tint = CyberCyan
                        )
                        SettingsSummaryRow(
                            icon = Icons.Default.Power,
                            label = "Filtering",
                            value = settings.protectionMode.title,
                            tint = EmeraldPrimary
                        )
                        SettingsSummaryRow(
                            icon = Icons.Default.Apps,
                            label = "App exclusions",
                            value = "${settings.excludedAppPackages.size} apps bypassing the VPN",
                            tint = WarningAmber
                        )
                    }
                }
            }
        }

        // R3-04: find a control without knowing which screen owns it.
        item { SettingsSearchPanel() }

        // Encrypted DNS Protocol & Resolver Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Dns, contentDescription = null, tint = CyberCyan)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Encrypted Upstream DNS Protocol",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    DnsProtocol.entries.forEach { protocol ->
                        val selected = settings.resolverConfig.protocol == protocol
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val candidate = settings.resolverConfig.copy(protocol = protocol)
                                    if (validateResolver(candidate)) onUpdateResolverConfig(candidate)
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = {
                                    val candidate = settings.resolverConfig.copy(protocol = protocol)
                                    if (validateResolver(candidate)) onUpdateResolverConfig(candidate)
                                }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = protocol.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = protocol.description,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Upstream DNS Provider (With Privacy Disclosure):",
                        style = MaterialTheme.typography.titleMedium
                    )

                    DnsProviderPreset.entries.forEach { preset ->
                        val selected = settings.resolverConfig.preset == preset
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) {
                                EmeraldPrimary.copy(alpha = 0.14f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    resolverError = null
                                    onUpdateResolverConfig(settings.resolverConfig.copy(preset = preset))
                                }
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = preset.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (selected) EmeraldPrimary else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = preset.primaryIpv4,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = CyberCyan
                                    )
                                }
                                Text(
                                    text = preset.providerSummary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Privacy: ${preset.privacyDisclosure}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (settings.resolverConfig.preset == DnsProviderPreset.CUSTOM) {
                        OutlinedTextField(
                            value = customDohInput,
                            onValueChange = {
                                resolverError = null
                                customDohInput = it
                            },
                            label = { Text("Custom DoH Endpoint (https://...)") },
                            singleLine = true,
                            isError = resolverError != null && settings.resolverConfig.protocol == DnsProtocol.DOH,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = customDotInput,
                            onValueChange = {
                                resolverError = null
                                customDotInput = it
                            },
                            label = { Text("Custom DoT Hostname (Port 853)") },
                            singleLine = true,
                            isError = resolverError != null && settings.resolverConfig.protocol == DnsProtocol.DOT,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = customIpv4Input,
                            onValueChange = {
                                resolverError = null
                                customIpv4Input = it
                            },
                            label = { Text("Custom Primary IPv4 Address") },
                            singleLine = true,
                            isError = resolverError != null && settings.resolverConfig.protocol != DnsProtocol.DOH,
                            modifier = Modifier.fillMaxWidth()
                        )
                        resolverError?.let { error ->
                            Text(
                                text = error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Button(
                            onClick = {
                                val candidate = settings.resolverConfig.copy(
                                    customDohUrl = customDohInput.trim(),
                                    customDotHost = customDotInput.trim().trimEnd('.'),
                                    customPrimaryIpv4 = customIpv4Input.trim()
                                )
                                if (validateResolver(candidate)) onUpdateResolverConfig(candidate)
                            }
                        ) {
                            Text("Save Custom Resolver")
                        }
                        Text(
                            text = "For DoH, the primary IPv4 server bootstraps custom DoH hostnames over protected DNS. DoT also uses this server; its hostname is used for TLS SNI and certificate verification.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = "IPv6 Dual-Stack DNS Routing",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Filters both IPv4 (A) and IPv6 (AAAA) DNS queries",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.resolverConfig.enableIpv6,
                            onCheckedChange = {
                                onUpdateResolverConfig(settings.resolverConfig.copy(enableIpv6 = it))
                            }
                        )
                    }
                }
            }
        }

        // Per-App VPN Controls & Streaming Compatibility Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Apps, contentDescription = null, tint = EmeraldPrimary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Per-App VPN Controls (Split Tunneling)",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "${settings.excludedAppPackages.size} app(s) currently excluded from VPN filtering",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Exclude specific banking, VoIP, or Android Auto applications if they require direct local LAN access. Only launchable apps visible under Android package-visibility rules are listed; no all-packages permission is requested.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = {
                            onLoadInstalledApps()
                            showAppExclusionDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Manage Per-App VPN Exclusions")
                    }
                }
            }
        }

        // Background Lifecycle & Visual Theme Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Power, contentDescription = null, tint = EmeraldPrimary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Auto-Restore Protection on Reboot",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "Automatically resumes foreground VPN after device restart",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Switch(
                            checked = settings.autoStartOnBoot,
                            onCheckedChange = onToggleAutoStartBoot
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Palette, contentDescription = null, tint = CyberCyan)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Interface Theme:",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DarkThemePreference.entries.forEach { pref ->
                            FilterChip(
                                selected = settings.darkThemeMode == pref,
                                onClick = { onChangeThemePreference(pref) },
                                label = {
                                    Text(
                                        text = pref.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Backup & Restore + Privacy Policy Disclosures Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Configuration Backup & Privacy Disclosures",
                        style = MaterialTheme.typography.titleMedium
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                coroutineScope.launch {
                                    backupJsonBuffer = onExportBackupJson()
                                    showBackupDialog = true
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Backup / Restore")
                        }

                        OutlinedButton(
                            onClick = { showPrivacyPolicyDialog = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Policy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Privacy Policy")
                        }
                    }
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAbout),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = EmeraldPrimary)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("About Us", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Version, privacy, and project links",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = "Open About Us", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        // Adaptive privacy: learned rules, consent, honest coverage (EV-006/008/010)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Policy, contentDescription = null, tint = CyberCyan)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Adaptive Privacy (Learned Rules)",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    Text(
                        text = "Rules learned from this device's own traffic. Nothing learned ever blocks without your consent, every rule auto-reverts if something breaks, and turning the master switch off rolls everything back immediately.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Adaptive rules (learned)",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Switch(
                            checked = settings.adaptiveRulesEnabled,
                            onCheckedChange = onToggleAdaptiveRules
                        )
                    }

                    Text(
                        text = bypassStatus,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    // R11-09: say which language the app is speaking, and how well.
                    val systemTag = androidx.compose.ui.platform.LocalConfiguration.current.locales
                        .let { list -> if (list.isEmpty) null else list[0].toLanguageTag() }
                    val localeInfo = androidx.compose.runtime.remember(systemTag) {
                        com.adshield.pro.core.presentation.LocaleTagNormalizer.normalize(systemTag)
                    }
                    Text(
                        text = "Language: ${localeInfo.tag} - ${localeInfo.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // R10-11: quiet hours, previously policy-only with no control.
                    Text(
                        text = "Quiet hours",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = "Alerts about list updates and housekeeping wait until morning. " +
                            "Protection-critical alerts - protection stopped or the resolver unreachable - always arrive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Silence routine alerts at night",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Switch(
                            checked = settings.quietHoursEnabled,
                            onCheckedChange = onToggleQuietHours
                        )
                    }
                    if (settings.quietHoursEnabled) {
                        Text(
                            text = String.format(
                                java.util.Locale.ROOT,
                                "Quiet from %02d:%02d to %02d:%02d.",
                                settings.quietHoursStartMinute / 60,
                                settings.quietHoursStartMinute % 60,
                                settings.quietHoursEndMinute / 60,
                                settings.quietHoursEndMinute % 60
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            QuietWindowPreset(
                                label = "22:00–07:00",
                                selected = settings.quietHoursStartMinute == 22 * 60 && settings.quietHoursEndMinute == 7 * 60,
                                onClick = { onChangeQuietHoursWindow(22 * 60, 7 * 60) }
                            )
                            QuietWindowPreset(
                                label = "23:00–08:00",
                                selected = settings.quietHoursStartMinute == 23 * 60 && settings.quietHoursEndMinute == 8 * 60,
                                onClick = { onChangeQuietHoursWindow(23 * 60, 8 * 60) }
                            )
                            QuietWindowPreset(
                                label = "21:00–06:00",
                                selected = settings.quietHoursStartMinute == 21 * 60 && settings.quietHoursEndMinute == 6 * 60,
                                onClick = { onChangeQuietHoursWindow(21 * 60, 6 * 60) }
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Report bypass coverage",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Switch(
                            checked = settings.bypassVisibilityEnabled,
                            onCheckedChange = onToggleBypassVisibility
                        )
                    }

                    adaptiveRules.forEach { rule ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "${rule.vendor} · ${rule.domains.joinToString(", ")}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "State: ${rule.state} · learned ${rule.extensions} time(s) · ${rule.provenance}" +
                                        if (rule.userReports > 0) " · ${rule.userReports} breakage report(s)" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "Consent (blocks only when on)",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Switch(
                                        checked = rule.state == com.adshield.pro.core.rules.RuleState.PROBATION ||
                                            rule.state == com.adshield.pro.core.rules.RuleState.PROMOTED,
                                        onCheckedChange = { onAdaptiveConsent(rule.id, it) },
                                        enabled = rule.state != com.adshield.pro.core.rules.RuleState.REVERTED
                                    )
                                }
                                TextButton(onClick = { onAdaptiveBreakage(rule.id) }) {
                                    Text("Report it broke something")
                                }
                            }
                        }
                    }

                    if (appSummaries.isNotEmpty()) {
                        Text(
                            text = "Per-app activity (7 days, on this device only)",
                            style = MaterialTheme.typography.titleSmall
                        )
                        appSummaries.take(5).forEach { app ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = app.appName,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = "${app.totalQueries} queries · ${app.blockedQueries} blocked",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAppExclusionDialog) {
        var appSearch by remember { mutableStateOf("") }
        val filteredApps = remember(installedApps, appSearch) {
            installedApps.filter {
                appSearch.isBlank() ||
                    it.appName.contains(appSearch, ignoreCase = true) ||
                    it.packageName.contains(appSearch, ignoreCase = true)
            }
        }

        AlertDialog(
            onDismissRequest = { showAppExclusionDialog = false },
            title = { Text("Per-App VPN Exclusions") },
            text = {
                Column(modifier = Modifier.height(420.dp)) {
                    OutlinedTextField(
                        value = appSearch,
                        onValueChange = { appSearch = it },
                        label = { Text("Search installed apps") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            Card(
                                modifier = Modifier.animateItem(),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = app.appName,
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Text(
                                                text = app.packageName,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Switch(
                                            checked = app.isExcludedFromVpn,
                                            onCheckedChange = { excluded ->
                                                onToggleAppExclusion(app.packageName, excluded)
                                            }
                                        )
                                    }

                                    if (app.compatibilityNote != null) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(verticalAlignment = Alignment.Top) {
                                            Icon(
                                                imageVector = Icons.Default.Warning,
                                                contentDescription = null,
                                                tint = WarningAmber,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = app.compatibilityNote,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = WarningAmber
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAppExclusionDialog = false }) {
                    Text("Done")
                }
            }
        )
    }

    if (showBackupDialog) {
        AlertDialog(
            onDismissRequest = { showBackupDialog = false },
            title = { Text("Backup & Restore Configuration (JSON)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Copy the JSON below to save your custom rules, protection mode, and exclusions, or paste a saved JSON backup to restore:",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = backupJsonBuffer,
                        onValueChange = { backupJsonBuffer = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRestoreBackupJson(backupJsonBuffer)
                        showBackupDialog = false
                    }
                ) {
                    Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Restore JSON")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBackupDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    if (showPrivacyPolicyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyPolicyDialog = false },
            title = { Text("Privacy, Security & Google Play Data Safety") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "1. Local-Only VpnService Processing: AdShield Pro uses Android VpnService exclusively to create a local on-device DNS firewall. Non-DNS application traffic bypasses the TUN interface directly.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "2. Zero HTTPS Interception or Root Certificates: AdShield Pro never installs a CA certificate and never decrypts or inspects HTTPS payloads.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "3. Zero Browsing Data Collection or Sale: All DNS query logs and statistics are stored strictly inside your local SQLite database and can be disabled or wiped at any time.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "4. DNS Protocol Disclosure: Allowed DNS queries use your selected DoH, DoT, or unencrypted UDP/TCP resolver. If DoH or DoT fails, DNS returns SERVFAIL rather than silently switching to plaintext.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "5. Encrypted DNS Bypass Limitation: Applications that use hardcoded proprietary DoH/QUIC resolvers may bypass OS DNS routing unless configured to use system DNS.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showPrivacyPolicyDialog = false }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun SettingsSummaryRow(
    icon: ImageVector,
    label: String,
    value: String,
    tint: Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .background(tint.copy(alpha = 0.14f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
        }
    }
}

/** Small preset chip for the quiet-hours window; keeps three windows one tap apart. */
@Composable
private fun QuietWindowPreset(label: String, selected: Boolean, onClick: () -> Unit) {
    val container = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = container
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
