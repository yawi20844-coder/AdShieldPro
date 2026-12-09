package com.adshield.pro.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.adshield.pro.BuildConfig
import com.adshield.pro.core.audit.PermissionExplainer
import com.adshield.pro.core.backup.ExportRedactor
import com.adshield.pro.core.lists.ListHealthScorecard
import com.adshield.pro.core.presentation.DigestPresenter
import com.adshield.pro.core.presentation.ProtectionBannerModel
import com.adshield.pro.core.presentation.SettingsSearchCatalog
import com.adshield.pro.domain.model.TimeBucketStat
import com.adshield.pro.ui.theme.AlertRed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.adshield.pro.core.presentation.AnnouncementPolicy
import com.adshield.pro.core.presentation.ContrastCalculator
import com.adshield.pro.core.presentation.ScreenReaderLabels
import com.adshield.pro.ui.theme.CyberCyan
import com.adshield.pro.ui.theme.EmeraldPrimary
import com.adshield.pro.ui.theme.WarningAmber
import java.util.Locale

/**
 * Round 3 panels: thin Compose shells over the tested core presenters.
 *
 * Every decision (tone, wording, grade, score, what to redact) is made in `core/` where it has a
 * JUnit test. These composables only paint the result and forward the single action.
 */

@Composable
fun ProtectionBannerCard(
    banner: ProtectionBannerModel.Banner,
    onAction: (ProtectionBannerModel.Action) -> Unit,
) {
    if (!banner.visible) return
    val accent = when (banner.tone) {
        ProtectionBannerModel.Tone.CRITICAL -> AlertRed
        ProtectionBannerModel.Tone.WARN -> WarningAmber
        ProtectionBannerModel.Tone.INFO -> CyberCyan
        ProtectionBannerModel.Tone.OK -> EmeraldPrimary
    }
    // R10-07: the palette is a starting point, not a guarantee. Amber on a light surface fails
    // WCAG AA, so the title colour is pushed until it passes.
    val surface = MaterialTheme.colorScheme.surface
    val surfaceIsLight = surface.luminance() > 0.5f
    val accentText = Color(
        ContrastCalculator.ensureRatio(
            color = accent.toArgb(),
            background = surface.toArgb(),
            target = ContrastCalculator.AA_NORMAL,
            towardWhite = !surfaceIsLight
        )
    )
    // R10-08: a screen reader must announce a protection change immediately, and must not repeat
    // a banner it has already read.
    val announcement = AnnouncementPolicy.modeFor(
        if (banner.tone == ProtectionBannerModel.Tone.CRITICAL) {
            AnnouncementPolicy.Event.PROTECTION_STOPPED
        } else {
            AnnouncementPolicy.Event.COUNTER_CHANGED
        }
    )
    val spoken = ScreenReaderLabels.protectionStatus(banner.title, banner.detail)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics {
                contentDescription = spoken
                if (announcement != AnnouncementPolicy.Mode.NONE) {
                    liveRegion = if (announcement == AnnouncementPolicy.Mode.ASSERTIVE) {
                        LiveRegionMode.Assertive
                    } else {
                        LiveRegionMode.Polite
                    }
                }
            },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = accent.copy(alpha = 0.12f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(text = banner.title, style = MaterialTheme.typography.titleSmall, color = accentText, fontWeight = FontWeight.Bold)
            if (banner.detail.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = banner.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (banner.actionLabel != null) {
                Spacer(Modifier.height(8.dp))
                Button(onClick = { onAction(banner.action) }) {
                    Text(banner.actionLabel)
                }
            }
        }
    }
}

@Composable
fun FilterHealthChip(card: ListHealthScorecard.Scorecard, headline: String?) {
    val accent = when {
        !card.usable -> AlertRed
        card.score >= 80 -> EmeraldPrimary
        card.score >= 50 -> WarningAmber
        else -> AlertRed
    }
    Column(modifier = Modifier.padding(top = 8.dp)) {
        Surface(color = accent.copy(alpha = 0.16f), shape = RoundedCornerShape(6.dp)) {
            Text(
                text = "Health ${card.grade} · ${card.score}",
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (headline != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = headline,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun WeeklyDigestCard(buckets: List<TimeBucketStat>, nowMs: Long) {
    val digest = remember(buckets, nowMs) { DigestPresenter.weekly(buckets, nowMs) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("This Week", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                text = digest.headline,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            digest.bullets.forEach { bullet ->
                Spacer(Modifier.height(4.dp))
                Text("• $bullet", style = MaterialTheme.typography.labelMedium)
            }
            if (digest.insufficientData) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "AdShield will not report a rate until there is enough data to mean something.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun DigestLine(buckets: List<TimeBucketStat>, nowMs: Long) {
    val line = remember(buckets, nowMs) { DigestPresenter.oneLine(buckets, nowMs) }
    Text(
        text = line,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun SettingsSearchPanel() {
    var query by remember { mutableStateOf("") }
    val index = remember { SettingsSearchCatalog.index() }
    val hits = remember(query) { if (query.isBlank()) emptyList() else index.search(query, limit = 6) }

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text("Search settings") },
            placeholder = { Text("DNS, backup, rules, battery…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (query.isNotBlank() && hits.isEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "No setting matches \"$query\".",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        hits.forEach { hit ->
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(hit.entry.title, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "${hit.entry.screen} · ${hit.entry.description}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { query = hit.entry.title }) {
                    Text("Use")
                }
            }
        }
    }
}

@Composable
fun DnsDiagnosticsPanel(text: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("DNS engine", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(text))
                    copied = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (copied) "Copied" else "Copy engine diagnostics")
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Counters and cache use only. No domains, app names or identifiers.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun PermissionAuditPanel() {
    val report = remember { PermissionExplainer.audit(DECLARED_PERMISSIONS) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Permissions and why", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                text = report.summary,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            report.explained.forEach { entry ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = entry.permission.substringAfterLast('.'),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = entry.purpose,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (entry.risk == PermissionExplainer.Risk.HIGH) AlertRed else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun RedactedDiagnosticsButton() {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val report = remember { buildDiagnostics() }

    Column(modifier = Modifier.fillMaxWidth()) {
        Button(
            onClick = {
                clipboard.setText(AnnotatedString(report))
                copied = true
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (copied) "Copied (redacted)" else "Copy redacted diagnostics")
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "Version, permissions and feature flags only. No browsing history, domains or device identifiers.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The manifest's declared permissions, kept next to the panel that explains them. */
private val DECLARED_PERMISSIONS = listOf(
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.RECEIVE_BOOT_COMPLETED",
)

private fun buildDiagnostics(): String {
    val raw = mapOf(
        "app" to "AdShield Pro",
        "version" to BuildConfig.VERSION_NAME,
        "versionCode" to BuildConfig.VERSION_CODE,
        "channel" to BuildConfig.GITHUB_UPDATE_REPOSITORY,
        "permissions" to DECLARED_PERMISSIONS,
        "history" to emptyList<String>(),
        "deviceId" to "",
    )
    val redacted = ExportRedactor.redact(raw)
    val body = redacted.data.entries.joinToString("\n") { (key, value) -> "$key: $value" }
    return String.format(Locale.ROOT, "AdShield diagnostics\n%s\n\nRedaction: %s", body, redacted.summary)
}
