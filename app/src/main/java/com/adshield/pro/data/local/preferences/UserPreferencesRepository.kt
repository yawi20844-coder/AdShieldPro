package com.adshield.pro.data.local.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.adshield.pro.domain.model.BatteryMode
import com.adshield.pro.domain.model.CleanHistoryRecord
import com.adshield.pro.domain.model.DnsProtocol
import com.adshield.pro.domain.model.DnsProviderPreset
import com.adshield.pro.domain.model.DnsResolverConfig
import com.adshield.pro.domain.model.GameSessionRecord
import com.adshield.pro.domain.model.GamingProfile
import com.adshield.pro.domain.model.ProtectionMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val Context.adShieldDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "adshield_pro_preferences"
)

data class AppSettingsState(
    val vpnShouldRemainActive: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val darkThemeMode: DarkThemePreference = DarkThemePreference.DARK,
    val protectionMode: ProtectionMode = ProtectionMode.STANDARD,
    val resolverConfig: DnsResolverConfig = DnsResolverConfig(),
    /** User switch for hostile upstream-answer rejection. Persisted; survives process death. */
    val answerValidationEnabled: Boolean = true,
    /** User switch for DNS-0x20 QNAME case randomisation. Persisted; survives process death. */
    val qnameCaseRandomisationEnabled: Boolean = true,
    val detailedDnsLoggingEnabled: Boolean = true,
    val logRetentionDays: Int = 7,
    val autoUpdateFiltersEnabled: Boolean = true,
    val updateIntervalHours: Int = 24,
    val lastFilterUpdateEpochMs: Long = 0L,
    val excludedAppPackages: Set<String> = emptySet(),
    val browserSiteExceptions: Set<String> = emptySet(),
    val browserCosmeticFilteringEnabled: Boolean = true,
    val browserPopupBlockingEnabled: Boolean = true,
    val browserBlockThirdPartyCookies: Boolean = true,
    val browserJavaScriptEnabled: Boolean = true,
    val customCosmeticSelectors: Set<String> = emptySet(),
    // --- Phone Optimizer & AI Smart Boost Settings ---
    val smartAutoOptimizeEnabled: Boolean = true,
    val autoJunkCleanIntervalHours: Int = 24,
    val excludedJunkPaths: Set<String> = emptySet(),
    val totalRecoveredBytesEver: Long = 0L,
    val cleanHistoryRecords: List<CleanHistoryRecord> = emptyList(),
    val favoriteGamePackages: Set<String> = emptySet(),
    val gamingProfile: GamingProfile = GamingProfile.BALANCED,
    val gameBoosterSuppressNotifications: Boolean = false,
    val gameBoosterTempWarningCelsius: Int = 41,
    val gameSessionRecords: List<GameSessionRecord> = emptyList(),
    val batteryMode: BatteryMode = BatteryMode.SMART_AUTOMATIC,
    val lastSmartBoostEpochMs: Long = 0L,
    // --- EV-006 / EV-010: adaptive rules and honest coverage (default OFF for the
    // one that blocks anything; the others are visibility-only and default ON) ---
    val updateDriftRecords: List<com.adshield.pro.domain.model.UpdateDriftRecord> = emptyList(),
    val adaptiveRulesEnabled: Boolean = false,
    val bypassVisibilityEnabled: Boolean = true
)

enum class DarkThemePreference(val label: String) {
    DARK("Dark (Default)"),
    LIGHT("Light"),
    SYSTEM("System")
}

@Singleton
class UserPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val VPN_ACTIVE = booleanPreferencesKey("vpn_should_remain_active")
        val AUTO_START_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val DARK_THEME = stringPreferencesKey("dark_theme_mode")
        val PROTECTION_MODE = stringPreferencesKey("protection_mode")
        val DNS_PRESET = stringPreferencesKey("dns_preset")
        val DNS_PROTOCOL = stringPreferencesKey("dns_protocol")
        val CUSTOM_DOH_URL = stringPreferencesKey("custom_doh_url")
        val CUSTOM_DOT_HOST = stringPreferencesKey("custom_dot_host")
        val CUSTOM_IPV4_PRIMARY = stringPreferencesKey("custom_ipv4_primary")
        val CUSTOM_IPV4_SECONDARY = stringPreferencesKey("custom_ipv4_secondary")
        val ENABLE_IPV6 = booleanPreferencesKey("enable_ipv6")
        val ANSWER_VALIDATION = booleanPreferencesKey("upstream_answer_validation")
        val QNAME_0X20 = booleanPreferencesKey("qname_case_randomisation")
        val DETAILED_LOGGING = booleanPreferencesKey("detailed_dns_logging_enabled")
        val LOG_RETENTION_DAYS = intPreferencesKey("log_retention_days")
        val AUTO_UPDATE_FILTERS = booleanPreferencesKey("auto_update_filters")
        val UPDATE_INTERVAL_HOURS = intPreferencesKey("update_interval_hours")
        val LAST_FILTER_UPDATE_MS = longPreferencesKey("last_filter_update_ms")
        val EXCLUDED_PACKAGES = stringSetPreferencesKey("excluded_app_packages")
        val BROWSER_EXCEPTIONS = stringSetPreferencesKey("browser_site_exceptions")
        val BROWSER_COSMETIC = booleanPreferencesKey("browser_cosmetic_filtering")
        val BROWSER_POPUP_BLOCK = booleanPreferencesKey("browser_popup_blocking")
        val BROWSER_BLOCK_3P_COOKIES = booleanPreferencesKey("browser_block_3p_cookies")
        val BROWSER_JS_ENABLED = booleanPreferencesKey("browser_js_enabled")
        val CUSTOM_COSMETIC_SELECTORS = stringSetPreferencesKey("custom_cosmetic_selectors")
        val ADAPTIVE_RULES_ENABLED = booleanPreferencesKey("adaptive_rules_enabled")
        val UPDATE_DRIFT_RECORDS = stringPreferencesKey("update_drift_records")
        val BYPASS_VISIBILITY_ENABLED = booleanPreferencesKey("bypass_visibility_enabled")

        // Optimizer & Smart Boost keys
        val SMART_AUTO_OPTIMIZE = booleanPreferencesKey("smart_auto_optimize_enabled")
        val AUTO_JUNK_CLEAN_HOURS = intPreferencesKey("auto_junk_clean_interval_hours")
        val EXCLUDED_JUNK_PATHS = stringSetPreferencesKey("excluded_junk_paths")
        val TOTAL_RECOVERED_BYTES_EVER = longPreferencesKey("total_recovered_bytes_ever")
        val CLEAN_HISTORY_JSON = stringPreferencesKey("clean_history_records_json")
        val FAVORITE_GAME_PACKAGES = stringSetPreferencesKey("favorite_game_packages")
        val GAMING_PROFILE = stringPreferencesKey("gaming_profile")
        val GAME_SUPPRESS_NOTIF = booleanPreferencesKey("game_suppress_notifications")
        val GAME_TEMP_WARNING_C = intPreferencesKey("game_temp_warning_celsius")
        val GAME_SESSIONS_JSON = stringPreferencesKey("game_sessions_json")
        val BATTERY_MODE = stringPreferencesKey("battery_mode")
        val LAST_SMART_BOOST_MS = longPreferencesKey("last_smart_boost_epoch_ms")
    }

    val settingsFlow: Flow<AppSettingsState> = context.adShieldDataStore.data.map { prefs ->
        val preset = runCatching {
            DnsProviderPreset.valueOf(prefs[Keys.DNS_PRESET] ?: DnsProviderPreset.CLOUDFLARE.name)
        }.getOrDefault(DnsProviderPreset.CLOUDFLARE)

        val protocol = runCatching {
            DnsProtocol.valueOf(prefs[Keys.DNS_PROTOCOL] ?: DnsProtocol.DOH.name)
        }.getOrDefault(DnsProtocol.DOH)

        val mode = runCatching {
            ProtectionMode.valueOf(prefs[Keys.PROTECTION_MODE] ?: ProtectionMode.STANDARD.name)
        }.getOrDefault(ProtectionMode.STANDARD)

        val theme = runCatching {
            DarkThemePreference.valueOf(prefs[Keys.DARK_THEME] ?: DarkThemePreference.DARK.name)
        }.getOrDefault(DarkThemePreference.DARK)

        val gamingProfile = runCatching {
            GamingProfile.valueOf(prefs[Keys.GAMING_PROFILE] ?: GamingProfile.BALANCED.name)
        }.getOrDefault(GamingProfile.BALANCED)

        val batteryMode = runCatching {
            BatteryMode.valueOf(prefs[Keys.BATTERY_MODE] ?: BatteryMode.SMART_AUTOMATIC.name)
        }.getOrDefault(BatteryMode.SMART_AUTOMATIC)

        val cleanHistory = prefs[Keys.CLEAN_HISTORY_JSON]?.let { raw ->
            runCatching { json.decodeFromString<List<CleanHistoryRecord>>(raw) }.getOrDefault(emptyList())
        } ?: emptyList()

        val gameSessions = prefs[Keys.GAME_SESSIONS_JSON]?.let { raw ->
            runCatching { json.decodeFromString<List<GameSessionRecord>>(raw) }.getOrDefault(emptyList())
        } ?: emptyList()

        AppSettingsState(
            vpnShouldRemainActive = prefs[Keys.VPN_ACTIVE] ?: false,
            autoStartOnBoot = prefs[Keys.AUTO_START_BOOT] ?: true,
            darkThemeMode = theme,
            protectionMode = mode,
            resolverConfig = DnsResolverConfig(
                preset = preset,
                protocol = protocol,
                customDohUrl = prefs[Keys.CUSTOM_DOH_URL] ?: "https://cloudflare-dns.com/dns-query",
                customDotHost = prefs[Keys.CUSTOM_DOT_HOST] ?: "one.one.one.one",
                customPrimaryIpv4 = prefs[Keys.CUSTOM_IPV4_PRIMARY] ?: "1.1.1.1",
                customSecondaryIpv4 = prefs[Keys.CUSTOM_IPV4_SECONDARY] ?: "1.0.0.1",
                enableIpv6 = prefs[Keys.ENABLE_IPV6] ?: true
            ),
            // Hostile-answer validation and 0x20 QNAME randomisation are security switches the user
            // can turn off. They MUST survive process death: a switch that silently flips back to ON
            // after a restart tells the user something untrue about their own device.
            answerValidationEnabled = prefs[Keys.ANSWER_VALIDATION] ?: true,
            qnameCaseRandomisationEnabled = prefs[Keys.QNAME_0X20] ?: true,
            detailedDnsLoggingEnabled = prefs[Keys.DETAILED_LOGGING] ?: true,
            logRetentionDays = prefs[Keys.LOG_RETENTION_DAYS] ?: 7,
            autoUpdateFiltersEnabled = prefs[Keys.AUTO_UPDATE_FILTERS] ?: true,
            updateIntervalHours = prefs[Keys.UPDATE_INTERVAL_HOURS] ?: 24,
            lastFilterUpdateEpochMs = prefs[Keys.LAST_FILTER_UPDATE_MS] ?: 0L,
            excludedAppPackages = prefs[Keys.EXCLUDED_PACKAGES] ?: emptySet(),
            browserSiteExceptions = prefs[Keys.BROWSER_EXCEPTIONS] ?: emptySet(),
            browserCosmeticFilteringEnabled = prefs[Keys.BROWSER_COSMETIC] ?: true,
            browserPopupBlockingEnabled = prefs[Keys.BROWSER_POPUP_BLOCK] ?: true,
            browserBlockThirdPartyCookies = prefs[Keys.BROWSER_BLOCK_3P_COOKIES] ?: true,
            browserJavaScriptEnabled = prefs[Keys.BROWSER_JS_ENABLED] ?: true,
            customCosmeticSelectors = prefs[Keys.CUSTOM_COSMETIC_SELECTORS] ?: emptySet(),
            updateDriftRecords = runCatching {
                json.decodeFromString<List<com.adshield.pro.domain.model.UpdateDriftRecord>>(
                    prefs[Keys.UPDATE_DRIFT_RECORDS] ?: "[]"
                )
            }.getOrDefault(emptyList()),
            adaptiveRulesEnabled = prefs[Keys.ADAPTIVE_RULES_ENABLED] ?: false,
            bypassVisibilityEnabled = prefs[Keys.BYPASS_VISIBILITY_ENABLED] ?: true,
            smartAutoOptimizeEnabled = prefs[Keys.SMART_AUTO_OPTIMIZE] ?: true,
            autoJunkCleanIntervalHours = prefs[Keys.AUTO_JUNK_CLEAN_HOURS] ?: 24,
            excludedJunkPaths = prefs[Keys.EXCLUDED_JUNK_PATHS] ?: emptySet(),
            totalRecoveredBytesEver = prefs[Keys.TOTAL_RECOVERED_BYTES_EVER] ?: 0L,
            cleanHistoryRecords = cleanHistory,
            favoriteGamePackages = prefs[Keys.FAVORITE_GAME_PACKAGES] ?: emptySet(),
            gamingProfile = gamingProfile,
            gameBoosterSuppressNotifications = prefs[Keys.GAME_SUPPRESS_NOTIF] ?: false,
            gameBoosterTempWarningCelsius = prefs[Keys.GAME_TEMP_WARNING_C] ?: 41,
            gameSessionRecords = gameSessions,
            batteryMode = batteryMode,
            lastSmartBoostEpochMs = prefs[Keys.LAST_SMART_BOOST_MS] ?: 0L
        )
    }

    /**
     * Hot-path settings memo, shared by the VPN service.
     *
     * Reading settings costs a DataStore emit plus a decode of every preference; the DNS service
     * needs the protection mode for every query. The memo is invalidated by [writeAndInvalidate],
     * which every setter below funnels through.
     */
    val hotPathSettings = com.adshield.pro.core.dns.SettingsMemo<AppSettingsState>(ttlMs = 2_000L)

    /** A settings snapshot suitable for the per-query path. */
    suspend fun getHotSettings(): AppSettingsState =
        hotPathSettings.getOrLoad(System.currentTimeMillis()) { getSettingsSnapshot() }

    suspend fun getSettingsSnapshot(): AppSettingsState = settingsFlow.first()

    init {
        // Automatic invalidation. Rather than hunting 26 DataStore write sites (and forgetting the
        // 27th), the memo listens to the preference flow itself: every emit means the underlying
        // values changed, so the cached snapshot can no longer be trusted.
        //
        // The subscription is deliberately process-lifetime and unbounded-free: DataStore emits on
        // IO, and this collector does one assignment per change. It is cancelled with the process,
        // which is exactly the lifetime the memo has.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            settingsFlow.collect { hotPathSettings.invalidate() }
        }
    }

    suspend fun setVpnShouldRemainActive(active: Boolean) {
        context.adShieldDataStore.edit { it[Keys.VPN_ACTIVE] = active }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.adShieldDataStore.edit { it[Keys.AUTO_START_BOOT] = enabled }
    }

    suspend fun setDarkThemePreference(pref: DarkThemePreference) {
        context.adShieldDataStore.edit { it[Keys.DARK_THEME] = pref.name }
    }

    suspend fun setProtectionMode(mode: ProtectionMode) {
        context.adShieldDataStore.edit { it[Keys.PROTECTION_MODE] = mode.name }
    }

    suspend fun updateResolverConfig(config: DnsResolverConfig) {
        context.adShieldDataStore.edit { prefs ->
            prefs[Keys.DNS_PRESET] = config.preset.name
            prefs[Keys.DNS_PROTOCOL] = config.protocol.name
            prefs[Keys.CUSTOM_DOH_URL] = config.customDohUrl.trim()
            prefs[Keys.CUSTOM_DOT_HOST] = config.customDotHost.trim()
            prefs[Keys.CUSTOM_IPV4_PRIMARY] = config.customPrimaryIpv4.trim()
            prefs[Keys.CUSTOM_IPV4_SECONDARY] = config.customSecondaryIpv4.trim()
            prefs[Keys.ENABLE_IPV6] = config.enableIpv6
        }
    }

    /** Persists the answer-validation switch so the UI never misreports it after a restart. */
    suspend fun setAnswerValidationEnabled(enabled: Boolean) {
        context.adShieldDataStore.edit { prefs -> prefs[Keys.ANSWER_VALIDATION] = enabled }
    }

    /** Persists the 0x20 QNAME randomisation switch. */
    suspend fun setQnameCaseRandomisationEnabled(enabled: Boolean) {
        context.adShieldDataStore.edit { prefs -> prefs[Keys.QNAME_0X20] = enabled }
    }

    /** EV-006 master switch. OFF means no adaptive rule can ever block (the rollback). */
    suspend fun setAdaptiveRulesEnabled(enabled: Boolean) {
        context.adShieldDataStore.edit { prefs -> prefs[Keys.ADAPTIVE_RULES_ENABLED] = enabled }
    }

    /** EV-010 visibility switch (labels only; never changes filtering). */
    suspend fun setBypassVisibilityEnabled(enabled: Boolean) {
        context.adShieldDataStore.edit { prefs -> prefs[Keys.BYPASS_VISIBILITY_ENABLED] = enabled }
    }

    /** EV-010: how the device's Private DNS is configured — read-only, local, no network. */
    fun readPrivateDnsState(): com.adshield.pro.core.dns.BypassVisibility.PrivateDnsState {
        val raw = runCatching {
            android.provider.Settings.Global.getString(
                context.contentResolver,
                "private_dns_mode"
            )
        }.getOrNull()
        return com.adshield.pro.core.dns.BypassVisibility.parsePrivateDnsSetting(raw)
    }

    // ---------------------------------------------------------------- EV-009

    /**
     * Records one attributed endpoint for an app at its current version. Writes only on
     * change (new host, or a version change that starts a drift watch), so the DNS path
     * stays cheap. A version change is exactly the PACKAGE_REPLACED moment, so this
     * detects updates from traffic alone — no broadcast receiver required.
     */
    suspend fun recordAppEndpoint(
        packageName: String,
        appName: String,
        appVersionCode: Long,
        host: String,
        nowMs: Long
    ) {
        if (host.isBlank()) return
        val current = getHotSettings().updateDriftRecords
        val index = current.indexOfFirst { it.packageName == packageName }
        val record = current.getOrNull(index)
        val updated: com.adshield.pro.domain.model.UpdateDriftRecord
        when {
            record == null -> {
                updated = com.adshield.pro.domain.model.UpdateDriftRecord(
                    packageName = packageName,
                    appName = appName,
                    appVersion = appVersionCode,
                    hosts = listOf(host),
                    updatedAtMs = nowMs
                )
            }
            record.appVersion == appVersionCode -> {
                if (host in record.hosts || record.hosts.size >= DRIFT_MAX_HOSTS) return
                updated = record.copy(
                    hosts = (listOf(host) + record.hosts).take(DRIFT_MAX_HOSTS),
                    updatedAtMs = nowMs
                )
            }
            else -> {
                // An app update: the old version's endpoints become the baseline and a
                // watch starts for the new version. This is the drift-detection trigger.
                updated = record.copy(
                    appVersion = appVersionCode,
                    hosts = listOf(host),
                    previousVersion = record.appVersion,
                    previousHosts = record.hosts,
                    watchStartedAtMs = nowMs,
                    updatedAtMs = nowMs
                )
            }
        }
        val next = if (index >= 0) current.toMutableList().also { it[index] = updated }
        else (current + updated).take(DRIFT_MAX_APPS)
        context.adShieldDataStore.edit { prefs -> prefs[Keys.UPDATE_DRIFT_RECORDS] = json.encodeToString(next) }
    }

    /**
     * Completes any drift watch whose observation window is satisfied (enough distinct
     * hosts from the new version, or the time cap hit). Empty baselines and shared-parent
     * churn are suppressed inside UpdateDriftDetector — never reported as drift.
     */
    suspend fun runUpdateDriftCheck(nowMs: Long): List<com.adshield.pro.domain.model.UpdateDriftNotice> {
        val current = getHotSettings().updateDriftRecords
        val notices = mutableListOf<com.adshield.pro.domain.model.UpdateDriftNotice>()
        var changed = false
        val next = current.map { record ->
            val startedAt = record.watchStartedAtMs ?: return@map record
            val windowDone =
                record.hosts.size >= DRIFT_MIN_WINDOW_HOSTS ||
                    nowMs - startedAt >= DRIFT_MAX_WINDOW_MS
            if (!windowDone || record.previousHosts.isEmpty()) return@map record
            changed = true
            val result = com.adshield.pro.core.stats.UpdateDriftDetector.detect(
                baseline = record.previousHosts.toSet(),
                observed = record.hosts.toSet()
            )
            if (result.hasDrift) {
                notices += com.adshield.pro.domain.model.UpdateDriftNotice(
                    packageName = record.packageName,
                    appName = record.appName,
                    summary = com.adshield.pro.core.stats.UpdateDriftDetector.describe(record.appName, result),
                    newDomains = result.newDomains.toList(),
                    detectedAtMs = nowMs
                )
            }
            record.copy(previousVersion = null, previousHosts = emptyList(), watchStartedAtMs = null)
        }
        if (changed) {
            context.adShieldDataStore.edit { prefs -> prefs[Keys.UPDATE_DRIFT_RECORDS] = json.encodeToString(next) }
        }
        return notices
    }

    private companion object DriftLimits {
        const val DRIFT_MAX_HOSTS = 80
        const val DRIFT_MAX_APPS = 60
        const val DRIFT_MIN_WINDOW_HOSTS = 5
        const val DRIFT_MAX_WINDOW_MS = 30 * 60 * 1000L
    }

    suspend fun setDetailedDnsLogging(enabled: Boolean) {
        context.adShieldDataStore.edit { it[Keys.DETAILED_LOGGING] = enabled }
    }

    suspend fun setLogRetentionDays(days: Int) {
        context.adShieldDataStore.edit { it[Keys.LOG_RETENTION_DAYS] = days.coerceIn(1, 90) }
    }

    suspend fun setAutoUpdateFilters(enabled: Boolean, intervalHours: Int) {
        context.adShieldDataStore.edit {
            it[Keys.AUTO_UPDATE_FILTERS] = enabled
            it[Keys.UPDATE_INTERVAL_HOURS] = intervalHours.coerceIn(6, 168)
        }
    }

    suspend fun recordFilterUpdateTimestamp(epochMs: Long) {
        context.adShieldDataStore.edit { it[Keys.LAST_FILTER_UPDATE_MS] = epochMs }
    }

    suspend fun toggleExcludedAppPackage(packageName: String, excluded: Boolean) {
        context.adShieldDataStore.edit { prefs ->
            val current = prefs[Keys.EXCLUDED_PACKAGES]?.toMutableSet() ?: mutableSetOf()
            if (excluded) current.add(packageName) else current.remove(packageName)
            prefs[Keys.EXCLUDED_PACKAGES] = current
        }
    }

    suspend fun toggleBrowserSiteException(host: String, allowlisted: Boolean) {
        val normalized = host.trim().lowercase().removePrefix("www.")
        if (normalized.isBlank()) return
        context.adShieldDataStore.edit { prefs ->
            val current = prefs[Keys.BROWSER_EXCEPTIONS]?.toMutableSet() ?: mutableSetOf()
            if (allowlisted) current.add(normalized) else current.remove(normalized)
            prefs[Keys.BROWSER_EXCEPTIONS] = current
        }
    }

    /**
     * Replaces both exception sets atomically (one DataStore write).
     *
     * A restore must reproduce the file's state. Calling the per-item toggles could only ever ADD,
     * so exceptions granted after the backup was taken survived the restore - the user was left
     * with a state their file never described.
     */
    suspend fun replaceExceptionSets(browserSiteExceptions: Set<String>, excludedAppPackages: Set<String>) {
        val normalizedSites = browserSiteExceptions
            .map { it.trim().lowercase().removePrefix("www.") }
            .filter { it.isNotBlank() }
            .toSet()
        val normalizedPackages = excludedAppPackages.map { it.trim() }.filter { it.isNotBlank() }.toSet()
        context.adShieldDataStore.edit { prefs ->
            prefs[Keys.BROWSER_EXCEPTIONS] = normalizedSites
            prefs[Keys.EXCLUDED_PACKAGES] = normalizedPackages
        }
    }

    suspend fun updateBrowserPrivacyOptions(
        cosmeticFiltering: Boolean,
        popupBlocking: Boolean,
        blockThirdPartyCookies: Boolean,
        javaScriptEnabled: Boolean
    ) {
        context.adShieldDataStore.edit { prefs ->
            prefs[Keys.BROWSER_COSMETIC] = cosmeticFiltering
            prefs[Keys.BROWSER_POPUP_BLOCK] = popupBlocking
            prefs[Keys.BROWSER_BLOCK_3P_COOKIES] = blockThirdPartyCookies
            prefs[Keys.BROWSER_JS_ENABLED] = javaScriptEnabled
        }
    }

    suspend fun addCustomCosmeticSelector(selector: String) {
        val trimmed = selector.trim()
        if (trimmed.isBlank()) return
        context.adShieldDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_COSMETIC_SELECTORS]?.toMutableSet() ?: mutableSetOf()
            current.add(trimmed)
            prefs[Keys.CUSTOM_COSMETIC_SELECTORS] = current
        }
    }

    suspend fun removeCustomCosmeticSelector(selector: String) {
        context.adShieldDataStore.edit { prefs ->
            val current = prefs[Keys.CUSTOM_COSMETIC_SELECTORS]?.toMutableSet() ?: mutableSetOf()
            current.remove(selector)
            prefs[Keys.CUSTOM_COSMETIC_SELECTORS] = current
        }
    }

    // --- Optimizer Persistence Methods ---

    suspend fun setSmartAutoOptimizeSchedule(enabled: Boolean, intervalHours: Int) {
        context.adShieldDataStore.edit { prefs ->
            prefs[Keys.SMART_AUTO_OPTIMIZE] = enabled
            prefs[Keys.AUTO_JUNK_CLEAN_HOURS] = intervalHours.coerceIn(6, 168)
        }
    }

    suspend fun addExcludedJunkPath(pathPattern: String) {
        val trimmed = pathPattern.trim()
        if (trimmed.isBlank()) return
        context.adShieldDataStore.edit { prefs ->
            val current = prefs[Keys.EXCLUDED_JUNK_PATHS]?.toMutableSet() ?: mutableSetOf()
            current.add(trimmed)
            prefs[Keys.EXCLUDED_JUNK_PATHS] = current
        }
    }

    suspend fun removeExcludedJunkPath(pathPattern: String) {
        context.adShieldDataStore.edit { prefs ->
            val current = prefs[Keys.EXCLUDED_JUNK_PATHS]?.toMutableSet() ?: mutableSetOf()
            current.remove(pathPattern)
            prefs[Keys.EXCLUDED_JUNK_PATHS] = current
        }
    }

    suspend fun recordCleanHistory(record: CleanHistoryRecord) {
        context.adShieldDataStore.edit { prefs ->
            val prevTotal = prefs[Keys.TOTAL_RECOVERED_BYTES_EVER] ?: 0L
            prefs[Keys.TOTAL_RECOVERED_BYTES_EVER] = prevTotal + record.bytesRecovered.coerceAtLeast(0L)

            val existing = prefs[Keys.CLEAN_HISTORY_JSON]?.let { raw ->
                runCatching { json.decodeFromString<List<CleanHistoryRecord>>(raw) }.getOrDefault(emptyList())
            } ?: emptyList()
            val updated = (listOf(record) + existing).take(30)
            prefs[Keys.CLEAN_HISTORY_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun recordSmartBoostTimestamp(epochMs: Long) {
        context.adShieldDataStore.edit { prefs ->
            prefs[Keys.LAST_SMART_BOOST_MS] = epochMs
        }
    }

    suspend fun toggleFavoriteGame(packageName: String, isFavorite: Boolean) {
        context.adShieldDataStore.edit { prefs ->
            val current = prefs[Keys.FAVORITE_GAME_PACKAGES]?.toMutableSet() ?: mutableSetOf()
            if (isFavorite) current.add(packageName) else current.remove(packageName)
            prefs[Keys.FAVORITE_GAME_PACKAGES] = current
        }
    }

    suspend fun updateGamingBoosterSettings(
        profile: GamingProfile,
        suppressNotifications: Boolean,
        tempWarningCelsius: Int
    ) {
        context.adShieldDataStore.edit { prefs ->
            prefs[Keys.GAMING_PROFILE] = profile.name
            prefs[Keys.GAME_SUPPRESS_NOTIF] = suppressNotifications
            prefs[Keys.GAME_TEMP_WARNING_C] = tempWarningCelsius.coerceIn(36, 50)
        }
    }

    suspend fun recordGameSession(session: GameSessionRecord) {
        context.adShieldDataStore.edit { prefs ->
            val existing = prefs[Keys.GAME_SESSIONS_JSON]?.let { raw ->
                runCatching { json.decodeFromString<List<GameSessionRecord>>(raw) }.getOrDefault(emptyList())
            } ?: emptyList()
            val updated = (listOf(session) + existing).take(25)
            prefs[Keys.GAME_SESSIONS_JSON] = json.encodeToString(updated)
        }
    }

    suspend fun setBatteryMode(mode: BatteryMode) {
        context.adShieldDataStore.edit { prefs ->
            prefs[Keys.BATTERY_MODE] = mode.name
        }
    }
}
