package com.adshield.pro.core.intel

import com.adshield.pro.core.evidence.EvidenceKind
import com.adshield.pro.core.evidence.EvidencePolarity
import com.adshield.pro.core.evidence.EvidenceRecord
import com.adshield.pro.core.evidence.EvidenceSource

/**
 * Typosquatting and lookalike-domain detection.
 *
 * Technique inventory (each one produces its own named evidence so a user can see *why*):
 *  - Omission / repetition / transposition / substitution of a single character
 *  - Adjacent keyboard substitution
 *  - Homoglyph and mixed-script folding (Cyrillic/Greek look-alikes)
 *  - Hyphenation of a brand ("pay-pal")
 *  - TLD swap with an identical registrable name ("paypal.co", "paypal.tk")
 *  - Leading/trailing token noise ("secure-paypal-login")
 *  - Combosquatting with generic tokens ("paypal-support")
 *  - Subdomain-style squatting inside another registrable name
 *
 * IMPORTANT SCOPE: this is a heuristic similarity engine, not a verdict. A generated
 * candidate that merely *looks* like a brand is reported as "suspicious lookalike" at
 * confidence derived from the specific technique + TLD reputation, and the caller must
 * still verify with threat feeds or user confirmation before any blocking action.
 */
object TyposquatEngine {

    data class ProtectedBrand(
        val name: String,
        val displayName: String,
        val category: BrandCategory,
        /** Registrable domains legitimately owned by the brand. */
        val officialDomains: Set<String>
    )

    enum class BrandCategory(val label: String) {
        FINANCE("Banking & payments"),
        CRYPTO("Crypto & wallets"),
        TECH("Technology & accounts"),
        SOCIAL("Social & messaging"),
        COMMERCE("Shopping & delivery"),
        GOVERNMENT("Government & public services")
    }

    val PROTECTED_BRANDS: List<ProtectedBrand> = listOf(
        ProtectedBrand("paypal", "PayPal", BrandCategory.FINANCE, setOf("paypal.com", "paypal.me", "paypalobjects.com")),
        ProtectedBrand("visa", "Visa", BrandCategory.FINANCE, setOf("visa.com", "visa.com.ph")),
        ProtectedBrand("mastercard", "Mastercard", BrandCategory.FINANCE, setOf("mastercard.com", "mastercard.us")),
        ProtectedBrand("stripe", "Stripe", BrandCategory.FINANCE, setOf("stripe.com", "stripe.network")),
        ProtectedBrand("wise", "Wise", BrandCategory.FINANCE, setOf("wise.com", "transferwise.com")),
        ProtectedBrand("revolut", "Revolut", BrandCategory.FINANCE, setOf("revolut.com")),
        ProtectedBrand("skrill", "Skrill", BrandCategory.FINANCE, setOf("skrill.com")),
        ProtectedBrand("payoneer", "Payoneer", BrandCategory.FINANCE, setOf("payoneer.com")),
        ProtectedBrand("westernunion", "Western Union", BrandCategory.FINANCE, setOf("westernunion.com")),
        ProtectedBrand("gcash", "GCash", BrandCategory.FINANCE, setOf("gcash.com", "mygcash.com.ph")),
        ProtectedBrand("maya", "Maya", BrandCategory.FINANCE, setOf("maya.ph", "paymaya.com")),
        ProtectedBrand("bpi", "BPI", BrandCategory.FINANCE, setOf("bpi.com.ph", "bpiexpressonline.com")),
        ProtectedBrand("bdo", "BDO", BrandCategory.FINANCE, setOf("bdo.com.ph")),
        ProtectedBrand("metrobank", "Metrobank", BrandCategory.FINANCE, setOf("metrobank.com.ph")),
        ProtectedBrand("landbank", "LANDBANK", BrandCategory.FINANCE, setOf("landbank.com")),
        ProtectedBrand("unionbank", "UnionBank", BrandCategory.FINANCE, setOf("unionbankph.com", "unionbank.com.ph")),
        ProtectedBrand("securitybank", "Security Bank", BrandCategory.FINANCE, setOf("securitybank.com")),
        ProtectedBrand("rcbc", "RCBC", BrandCategory.FINANCE, setOf("rcbc.com")),
        ProtectedBrand("hsbc", "HSBC", BrandCategory.FINANCE, setOf("hsbc.com", "hsbc.com.ph")),
        ProtectedBrand("chase", "Chase", BrandCategory.FINANCE, setOf("chase.com")),
        ProtectedBrand("citibank", "Citibank", BrandCategory.FINANCE, setOf("citibank.com", "citi.com")),
        ProtectedBrand("barclays", "Barclays", BrandCategory.FINANCE, setOf("barclays.co.uk", "barclays.com")),
        ProtectedBrand("santander", "Santander", BrandCategory.FINANCE, setOf("santander.com", "santander.co.uk")),
        ProtectedBrand("binance", "Binance", BrandCategory.CRYPTO, setOf("binance.com")),
        ProtectedBrand("coinbase", "Coinbase", BrandCategory.CRYPTO, setOf("coinbase.com", "coinbase.com.ph")),
        ProtectedBrand("kraken", "Kraken", BrandCategory.CRYPTO, setOf("kraken.com")),
        ProtectedBrand("kucoin", "KuCoin", BrandCategory.CRYPTO, setOf("kucoin.com")),
        ProtectedBrand("okx", "OKX", BrandCategory.CRYPTO, setOf("okx.com")),
        ProtectedBrand("bybit", "Bybit", BrandCategory.CRYPTO, setOf("bybit.com")),
        ProtectedBrand("metamask", "MetaMask", BrandCategory.CRYPTO, setOf("metamask.io")),
        ProtectedBrand("trustwallet", "Trust Wallet", BrandCategory.CRYPTO, setOf("trustwallet.com")),
        ProtectedBrand("ledger", "Ledger", BrandCategory.CRYPTO, setOf("ledger.com")),
        ProtectedBrand("apple", "Apple", BrandCategory.TECH, setOf("apple.com", "icloud.com")),
        ProtectedBrand("microsoft", "Microsoft", BrandCategory.TECH, setOf("microsoft.com", "live.com", "office.com", "office365.com")),
        ProtectedBrand("google", "Google", BrandCategory.TECH, setOf("google.com", "gmail.com", "youtube.com", "google.com.ph")),
        ProtectedBrand("netflix", "Netflix", BrandCategory.TECH, setOf("netflix.com")),
        ProtectedBrand("amazon", "Amazon", BrandCategory.COMMERCE, setOf("amazon.com", "amazon.ph", "amazon.co.uk")),
        ProtectedBrand("shopee", "Shopee", BrandCategory.COMMERCE, setOf("shopee.ph", "shopee.com")),
        ProtectedBrand("lazada", "Lazada", BrandCategory.COMMERCE, setOf("lazada.com.ph", "lazada.com")),
        ProtectedBrand("steam", "Steam", BrandCategory.COMMERCE, setOf("steampowered.com", "steamcommunity.com")),
        ProtectedBrand("dhl", "DHL", BrandCategory.COMMERCE, setOf("dhl.com", "dhl.de")),
        ProtectedBrand("fedex", "FedEx", BrandCategory.COMMERCE, setOf("fedex.com")),
        ProtectedBrand("facebook", "Facebook", BrandCategory.SOCIAL, setOf("facebook.com", "fb.com", "fbcdn.net")),
        ProtectedBrand("instagram", "Instagram", BrandCategory.SOCIAL, setOf("instagram.com")),
        ProtectedBrand("whatsapp", "WhatsApp", BrandCategory.SOCIAL, setOf("whatsapp.com", "whatsapp.net")),
        ProtectedBrand("telegram", "Telegram", BrandCategory.SOCIAL, setOf("telegram.org", "t.me")),
        ProtectedBrand("tiktok", "TikTok", BrandCategory.SOCIAL, setOf("tiktok.com")),
        ProtectedBrand("discord", "Discord", BrandCategory.SOCIAL, setOf("discord.com", "discord.gg")),
        ProtectedBrand("linkedin", "LinkedIn", BrandCategory.SOCIAL, setOf("linkedin.com")),
        ProtectedBrand("docusign", "DocuSign", BrandCategory.TECH, setOf("docusign.com", "docusign.net")),
        ProtectedBrand("dropbox", "Dropbox", BrandCategory.TECH, setOf("dropbox.com")),
        ProtectedBrand("adobe", "Adobe", BrandCategory.TECH, setOf("adobe.com")),
        ProtectedBrand("govph", "Philippine Government", BrandCategory.GOVERNMENT, setOf("gov.ph")),
        ProtectedBrand("irs", "US Internal Revenue Service", BrandCategory.GOVERNMENT, setOf("irs.gov")),
        ProtectedBrand("hmrc", "UK HMRC", BrandCategory.GOVERNMENT, setOf("gov.uk"))
    )

    private val BRAND_BY_NAME: Map<String, ProtectedBrand> = PROTECTED_BRANDS.associateBy { it.name }

    enum class Technique(val label: String) {
        HOMOGLYPH("Homoglyph / mixed-script"),
        TYPO_SUBSTITUTION("Character substitution"),
        TYPO_TRANSPOSITION("Transposed characters"),
        TYPO_OMISSION("Missing character"),
        TYPO_REPETITION("Repeated character"),
        KEYBOARD_NEIGHBOUR("Adjacent-key replacement"),
        HYPHENATION("Hyphenated brand"),
        TLD_SWAP("Same name, different TLD"),
        COMBO_SQUAT("Brand combined with a lure word"),
        SUBDOMAIN_SQUAT("Brand hidden in another domain"),
        HYBRID("Compound brand resemblance")
    }

    data class LookalikeResult(
        val brand: ProtectedBrand,
        val technique: Technique,
        val candidate: String,
        /** 0..1 similarity/technique strength used as EvidenceRecord weight. */
        val strength: Double,
        val targetDomain: String
    )

    private val KEYBOARD_NEIGHBOURS: Map<Char, String> = mapOf(
        'a' to "sqzw", 'b' to "vghn", 'c' to "xdfv", 'd' to "sfecx", 'e' to "wrsdf",
        'f' to "dgrtvc", 'g' to "fhtyb", 'h' to "gjyun", 'i' to "ujko", 'j' to "hkuim",
        'k' to "jliom", 'l' to "kop", 'm' to "njk", 'n' to "bhjm", 'o' to "ipkl",
        'p' to "ol", 'q' to "wa", 'r' to "etdf", 's' to "adwxe", 't' to "rygf",
        'u' to "yihj", 'v' to "cfgb", 'w' to "qeasd", 'x' to "zsdc", 'y' to "tugh",
        'z' to "asx"
    )

    /**
     * Shortest brand name eligible for the digit-forgery comparison. Below this, two-letter
     * confussion distances are too easy to hit by accident and the accusation would be noise.
     */
    private const val MIN_DIGIT_FORGERY_BRAND_LENGTH = 4

    private val LURE_WORDS = setOf(
        "secure", "login", "signin", "verify", "verification", "account", "update",
        "support", "help", "service", "official", "online", "app", "auth", "wallet",
        "recovery", "unlock", "billing", "payment", "confirm", "alert", "notice",
        "ph", "asia", "global", "care", "center", "portal", "team", "admin"
    )

    /**
     * Checks a single hostname against the protected brand corpus.
     *
     * @param knownOfficial an additional set of domains the operator explicitly trusts
     *        (from configuration); never widened automatically.
     */
    fun analyze(host: String, knownOfficial: Set<String> = emptySet()): List<LookalikeResult> {
        val normalized = DomainUtils.normalize(host)
        if (normalized.isEmpty() || DomainUtils.isIpLiteral(normalized)) return emptyList()
        val reg = DomainUtils.registrableDomain(normalized)
        // DomainUtils deliberately returns the ASCII/Punycode registrable form for stable
        // same-site comparisons. Decode that exact form here so confusable folding sees the
        // Unicode label instead of accidentally feeding it back through IDN.toASCII().
        val regUnicode = Homoglyph.decodeIdnLabel(reg)
        val regName = regUnicode.substringBefore('.')
        val tld = regUnicode.substringAfterLast('.')
        // Text skeleton (digits preserved) for typo distance; full skeleton for homoglyphs.
        val skeletonName = Homoglyph.skeletonText(regName)
        // Skeleton of the registrable NAME only. Skeletonning the whole registrable domain
        // ("g00gle.com") yields "google.com", which can never equal a brand name - which is
        // exactly why this value was computed and then never used.
        val regSkeleton = Homoglyph.skeleton(regName)
        val results = ArrayList<LookalikeResult>()

        for (brand in PROTECTED_BRANDS) {
            if (brand.officialDomains.contains(reg) || knownOfficial.contains(reg)) continue
            if (normalized.endsWith(".${brand.name}")) continue

            // 0. Exact registrable match under a non-official TLD is a TLD swap.
            // 1. Homoglyph / mixed script.
            if (Homoglyph.containsNonAscii(regUnicode) || Homoglyph.containsNonAscii(normalized)) {
                // Compare the brand name against the foldable portion of the registrable
                // name. Translating the whole FQDN would also map '.' to '.', which is
                // version-fragile; splitting on '.' keeps the comparison exact.
                val foldedName = regName.split('.').joinToString("") { part ->
                    Homoglyph.foldConfusables(part)
                }
                if (foldedName == brand.name || foldedName.replace("-", "") == brand.name) {
                    results.add(
                        LookalikeResult(
                            brand = brand,
                            technique = if (Homoglyph.containsMixedScript(regUnicode)) Technique.HOMOGLYPH else Technique.TYPO_SUBSTITUTION,
                            candidate = reg,
                            strength = 0.85,
                            targetDomain = reg
                        )
                    )
                    continue
                }
            }

            // 2. Punycode that decodes to a brand-like skeleton.
            if (normalized.split('.').any { it.startsWith("xn--") } && skeletonName == brand.name) {
                results.add(LookalikeResult(brand, Technique.HOMOGLYPH, reg, 0.9, reg))
                continue
            }

            // 3. Separator insertion: "pay-pal", "pay_pal".
            //
            // This runs BEFORE the generic edit-distance check on purpose. Inserting one '-'
            // into "paypal" is also a single-character insertion, so the edit-distance branch
            // claimed every such name first and reported it as a typo. That left HYPHENATION
            // as a technique that no input could ever reach - a category in the UI that was
            // documented, tested for existence elsewhere, and impossible. The specific
            // explanation is the honest one: an inserted separator is hyphenation.
            //
            // A DOUBLED separator is not hyphenation. "pay--pal.com" repeats the brand's own
            // character (the 'p'); "pay-pal.com" inserts a separator into a name that had none.
            // The first is a forgery, the second is frequently a brand's own defensive
            // registration. Reporting both as HYPHENATION collapsed a forgery and a
            // plausible-looking registration into one category.
            val hasSeparator = regName.any { it == '-' || it == '_' }
            val dehyphenated = regName.replace("-", "").replace("_", "")
            if (hasSeparator && (dehyphenated == brand.name || Homoglyph.skeleton(dehyphenated) == brand.name)) {
                val doubledSeparator = Regex("[-_]{2,}").containsMatchIn(regName)
                val technique = if (doubledSeparator) Technique.TYPO_REPETITION else Technique.HYPHENATION
                results.add(LookalikeResult(brand, technique, reg, 0.75, reg))
                continue
            }

            // 3. Direct typo distance 1 on the registrable name (pure-ASCII brands only).
            if (skeletonName != brand.name && brand.name.all { it in 'a'..'z' }) {
                val distance = editDistanceAtMost(skeletonName, brand.name, 1)
                if (distance == 1) {
                    results.add(LookalikeResult(brand, classifySingleEdit(skeletonName, brand.name), reg, 0.7, reg))
                    continue
                }
            }

            // 3b. Digit-forged brand name: "g00gle", "app1e", "micros0ft", "faceb00k".
            //
            // `regSkeleton` (the full confusable skeleton, digits folded) was computed above and
            // then never read, so this whole class of forgery was invisible: the only path that
            // folded digits before comparison was the non-ASCII homoglyph branch, and these names
            // are pure ASCII. The skeleton is built from the registrable name only, so a lure word
            // elsewhere in the host cannot make an unrelated domain match.
            //
            // Against short brands an accidental collision is possible ("1xbet" skeletons to
            // "lxbet"), so a minimum brand length applies. Brands that legitimately contain digits
            // ("1password") are excluded outright: their skeleton renames them, and comparing
            // against the renamed form would accuse the brand's own customers.
            val brandIsAlphabetic = brand.name.all { it in 'a'..'z' }
            if (brandIsAlphabetic && brand.name.length >= MIN_DIGIT_FORGERY_BRAND_LENGTH &&
                regSkeleton == brand.name && regName != brand.name
            ) {
                val digitForged = regName.any { it.isDigit() }
                val technique = if (digitForged) Technique.HOMOGLYPH else Technique.TYPO_SUBSTITUTION
                results.add(LookalikeResult(brand, technique, reg, 0.8, reg))
                continue
            }

            // 5. Combosquatting: brand + lure word, e.g. "paypal-support", "support-paypal",
            // "verify-apple". The brand must appear as a whole separator-delimited token so
            // common words like "maya" inside "mayacare" are not flagged unless they really
            // are the leading/trailing token.
            if (brand.name.length >= 4) {
                val tokens = regName.split('-', '_', '.').filter { it.isNotEmpty() }
                val brandTokenPresent = tokens.size >= 2 && tokens.any { it == brand.name }
                val lureTokenPresent = tokens.any { it in LURE_WORDS }
                if (brandTokenPresent && lureTokenPresent) {
                    results.add(LookalikeResult(brand, Technique.COMBO_SQUAT, reg, 0.55, reg))
                    continue
                }
            }

            // 6. Brand hidden as a subdomain of a third-party registrable name.
            //
            // Only an EXACT brand label used to match, so "paypa1.othershop.com" - the shape
            // every free-hosting phishing page uses - was reported as clean, because "paypa1" is
            // not "paypal". Typosquat, homoglyph and one-edit variants of the brand are now
            // recognized in a subdomain position too. The label is compared on its own skeleton,
            // never the whole host, so a lure word elsewhere cannot make an unrelated domain match.
            val subLabels = DomainUtils.subdomainLabels(normalized)
            val squattedLabel = subLabels.any { label ->
                val plain = label.replace("-", "").replace("_", "")
                plain == brand.name ||
                    Homoglyph.skeleton(plain) == brand.name ||
                    (brand.name.all { it in 'a'..'z' } &&
                        editDistanceAtMost(Homoglyph.skeletonText(plain), brand.name, 1) == 1)
            }
            if (squattedLabel) {
                results.add(LookalikeResult(brand, Technique.SUBDOMAIN_SQUAT, normalized, 0.6, reg))
                continue
            }

            // 7. TLD swap: registrable name == brand, suffix not official. Restricted to
            //    high-abuse TLDs because a complete list of every brand's legitimate ccTLDs
            //    does not exist; flagging "paypal.de" would be guesswork.
            if (regName == brand.name && tld in DomainUtils.HIGH_ABUSE_TLDS) {
                results.add(LookalikeResult(brand, Technique.TLD_SWAP, reg, 0.8, reg))
            }
        }
        return results
    }

    /** One Arabic-Indic digit (٠..٩, U+0660..U+0669) maps to the same-looking Latin '0'. */
    private fun isDigitLookalike(ch: Char): Boolean =
        ch.isDigit() && ch !in '0'..'9'

    private fun classifySingleEdit(candidate: String, brand: String): Technique {
        if (candidate.length == brand.length) {
            val diffs = candidate.indices.filter { candidate[it] != brand[it] }
            if (diffs.size == 1 && isDigitLookalike(candidate[diffs[0]])) {
                return Technique.HOMOGLYPH
            }
        }
        if (candidate.length == brand.length) {
            // transposition
            val diffs = candidate.indices.filter { candidate[it] != brand[it] }
            if (diffs.size == 2 && diffs[1] == diffs[0] + 1 &&
                candidate[diffs[0]] == brand[diffs[1]] && candidate[diffs[1]] == brand[diffs[0]]
            ) return Technique.TYPO_TRANSPOSITION
            val idx = diffs.first()
            if (KEYBOARD_NEIGHBOURS[brand[idx]]?.contains(candidate[idx]) == true) {
                return Technique.KEYBOARD_NEIGHBOUR
            }
            return Technique.TYPO_SUBSTITUTION
        }
        if (candidate.length == brand.length - 1) return Technique.TYPO_OMISSION
        if (candidate.length == brand.length + 1) return Technique.TYPO_REPETITION
        return Technique.HYBRID
    }

    /** Levenshtein distance capped at [max]; returns max+1 when exceeded (early exit). */
    fun editDistanceAtMost(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < rowMin) rowMin = cur[j]
            }
            if (rowMin > max) return max + 1
            System.arraycopy(cur, 0, prev, 0, cur.size)
        }
        return prev[b.length].let { if (it > max) max + 1 else it }
    }

    /** Jaccard similarity of label bigrams, used for brand-free clustering in NEXUS. */
    fun shingleSimilarity(a: String, b: String): Double {
        val sa = DomainUtils.labelShingles(a)
        val sb = DomainUtils.labelShingles(b)
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        val inter = sa.count { it in sb }
        val union = sa.size + sb.size - inter
        return if (union == 0) 0.0 else inter.toDouble() / union
    }

    /** Converts lookalike results into evidence records for the threat engine. */
    fun toEvidence(results: List<LookalikeResult>, host: String, nowMs: Long): List<EvidenceRecord> =
        results.map { r ->
            EvidenceRecord(
                kind = EvidenceKind.DERIVED,
                source = EvidenceSource.HOSTNAME_HEURISTIC,
                summary = "${r.technique.label} resembling ${r.brand.displayName}",
                detail = "'$host' resembles the protected brand '${r.brand.name}' " +
                    "(${r.brand.category.label}). Official domains: " +
                    r.brand.officialDomains.joinToString().take(160) +
                    ". Similarity technique: ${r.technique.name}.",
                polarity = EvidencePolarity.SUPPORTS,
                weight = r.strength,
                observedAtMs = nowMs,
                subject = host
            )
        }
}
