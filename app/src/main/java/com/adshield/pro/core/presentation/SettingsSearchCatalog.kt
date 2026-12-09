package com.adshield.pro.core.presentation

/**
 * The real settings that exist in AdShield Pro today (R3-04, Round 3).
 *
 * A search field is only honest if it indexes controls the app actually has. This catalog is
 * therefore derived from the shipped screens, not from a wish list: every entry names the screen
 * that owns it, and anything not yet implemented (quiet hours, per-app budgets) is deliberately
 * absent until it is wired.
 */
object SettingsSearchCatalog {

    private fun entry(
        id: String,
        title: String,
        screen: String,
        keywords: List<String>,
        description: String,
    ) = SettingsSearchIndex.Entry(id, title, screen, keywords, description)

    val entries: List<SettingsSearchIndex.Entry> = listOf(
        entry("protection_mode", "Protection mode", "Home", listOf("standard", "strict", "privacy", "custom"), "Choose how aggressive filtering is"),
        entry("pause_protection", "Pause protection", "Home", listOf("pause", "resume", "timer"), "Temporarily stop filtering"),
        entry("battery_mode", "Battery mode", "Settings", listOf("battery", "power", "saver", "thermal"), "Background work and power limits"),
        entry("resolver", "DNS resolver", "Settings", listOf("dns", "resolver", "provider", "doh", "dot", "udp"), "Pick the upstream DNS provider"),
        entry("custom_doh", "Custom DoH endpoint", "Settings", listOf("doh", "https", "encrypted", "custom"), "Use your own DNS-over-HTTPS URL"),
        entry("custom_dot", "Custom DoT host", "Settings", listOf("dot", "tls", "encrypted", "custom"), "Use your own DNS-over-TLS host"),
        entry("ipv6", "IPv6 protection", "Settings", listOf("ipv6", "v6", "tunnel"), "Route IPv6 DNS through the filter"),
        entry("app_exclusions", "App exclusions", "Settings", listOf("apps", "exclude", "per-app", "vpn"), "Choose apps that bypass the VPN"),
        entry("auto_start", "Start on boot", "Settings", listOf("boot", "restart", "startup"), "Restore protection after a reboot"),
        entry("theme", "Appearance", "Settings", listOf("theme", "dark", "light", "colours"), "Dark, light or system theme"),
        entry("adaptive_privacy", "Adaptive privacy rules", "Settings", listOf("adaptive", "learned", "rules", "consent"), "Opt-in rules learned from local evidence"),
        entry("bypass_visibility", "Private DNS bypass check", "Settings", listOf("bypass", "private dns", "detection"), "Detect DNS that skips AdShield"),
        entry("export_settings", "Export settings", "Settings", listOf("backup", "export", "json", "share"), "Save a configuration file"),
        entry("restore_settings", "Restore settings", "Settings", listOf("restore", "import", "backup", "json"), "Load a saved configuration file"),
        entry("privacy_policy", "Privacy policy", "Settings", listOf("privacy", "policy", "data"), "What leaves the device and what does not"),
        entry("retention", "History retention", "Activity", listOf("retention", "history", "prune", "days"), "How long DNS activity is kept"),
        entry("detailed_logging", "Detailed logging", "Activity", listOf("logging", "history", "verbose"), "Record per-query activity locally"),
        entry("filter_sources", "Filter list sources", "Filters", listOf("filters", "lists", "easylist", "sources"), "Enable or add blocklists"),
        entry("auto_update_lists", "Automatic list updates", "Filters", listOf("auto", "update", "schedule", "sync"), "Refresh lists in the background"),
        entry("add_list", "Add custom list URL", "Filters", listOf("custom", "url", "list", "https"), "Add your own filter list source"),
        entry("custom_rules", "Custom rules", "Rules", listOf("rules", "allow", "block", "wildcard"), "Add your own block or allow rules"),
        entry("rule_sandbox", "Test a domain", "Rules", listOf("test", "sandbox", "domain", "check"), "Check which rule matches a domain"),
        entry("browser", "Privacy browser", "Browser", listOf("browser", "web", "popup", "cookies"), "Browsing with tracker blocking"),
        entry("optimizer", "Smart Boost", "Optimizer", listOf("optimize", "speed", "ram", "clean"), "Memory, storage and cache tools"),
        entry("game_booster", "Game Booster", "Optimizer", listOf("game", "booster", "profiles"), "Per-game workload profiles"),
        entry("check_updates", "Check for updates", "Home", listOf("update", "version", "apk", "release"), "Look for a newer release"),
        entry("about", "About and permissions", "Settings", listOf("about", "permissions", "version", "licences"), "What the app is allowed to do and why"),
    )

    fun index(): SettingsSearchIndex = SettingsSearchIndex(entries)

    fun locationFor(id: String): String {
        val entry = entries.firstOrNull { it.id == id } ?: return "Settings"
        return "${entry.screen} → ${entry.title}"
    }
}
