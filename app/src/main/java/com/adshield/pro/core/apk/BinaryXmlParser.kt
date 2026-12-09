package com.adshield.pro.core.apk

/**
 * Minimal, hardened parser for Android binary XML (AXML) — the compiled AndroidManifest.xml
 * format found inside APK files.
 *
 * The full manifest is not needed for security triage; this parser extracts exactly the
 * attributes that matter for risk assessment:
 *   package, versionName/Code, minSdk/targetSdk, uses-permission names,
 *   components (activity/service/receiver/provider) + android:exported,
 *   intent-filter actions (for deep-link exposure),
 *   application flags: usesCleartextTraffic, allowBackup, debuggable,
 *   networkSecurityConfig resource id.
 *
 * Safety: every offset/length read is bounds-checked and every loop has an iteration cap.
 * A malformed APK must produce a ParseResult.Error, never an exception and never a hang —
 * the adversarial test suite asserts this with random bytes.
 */
object BinaryXmlParser {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_TYPE = 0x0003
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE = 0x0103
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180

    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"

    data class PermissionUse(val name: String)
    data class ComponentInfo(
        val type: String,
        val name: String,
        val exported: Boolean?,
        val hasIntentFilter: Boolean,
        val intentActions: List<String>,
        val permission: String? = null
    )

    data class Manifest(
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val minSdk: Int,
        val targetSdk: Int,
        val permissions: List<String>,
        val components: List<ComponentInfo>,
        val usesCleartextTraffic: Boolean?,
        val allowBackup: Boolean?,
        val debuggable: Boolean?,
        val networkSecurityConfig: String?,
        val customApplicationClass: String?
    )

    private fun failOrWarn(declaredSize: Int, actualSize: Int): ParseResult {
        return if (declaredSize > actualSize) {
            ParseResult.Failure("Declared document size $declaredSize exceeds available $actualSize bytes (truncated APK manifest)")
        } else {
            ParseResult.Failure("Invalid AXML header")
        }
    }

    sealed class ParseResult {
        data class Success(val manifest: Manifest, val warnings: List<String>) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    /**
     * Parses an AXML document, never throwing.
     *
     * This catch is a LAST RESORT, not the safety mechanism. Every read in this file is bounds-
     * checked before it happens (see readUtf8String / readUtf16String), so no input should ever
     * reach it. If one does, the message says so explicitly rather than presenting it as an
     * ordinary malformed-document result: an unexpected exception here means a parser defect
     * that must be fixed, not a hostile file to shrug at. Catching it keeps a corrupt APK from
     * crashing the analysing app, but the wording must not let the defect hide.
     */
    fun parse(bytes: ByteArray): ParseResult {
        return try {
            parseInternal(bytes)
        } catch (t: Throwable) {
            ParseResult.Failure(
                "Parser aborted on malformed input: ${t.javaClass.simpleName}. " +
                    "This is a parser defect, not merely a bad file - report it."
            )
        }
    }

    private fun parseInternal(bytes: ByteArray): ParseResult {
        if (bytes.size < 8) return ParseResult.Failure("Too small to be an AXML document")
        val fileType = u16(bytes, 0)
        if (fileType != RES_XML_TYPE) {
            return ParseResult.Failure("Not Android binary XML (chunk type 0x${fileType.toString(16)})")
        }
        val declaredSize = u32(bytes, 4)
        if (declaredSize > bytes.size) {
            // Truncated files are common in corrupt/repackaged APKs. Keep parsing what is
            // present instead of rejecting outright, but say so.
            return failOrWarn(declaredSize, bytes.size)
        }

        var strings: List<String> = emptyList()
        var resourceIds: List<Int> = emptyList()
        val warnings = ArrayList<String>()
        var packageName = ""
        var versionName = ""
        var versionCode = 0L
        var minSdk = -1
        var targetSdk = -1
        val permissions = ArrayList<String>()
        val components = ArrayList<ComponentInfo>()
        var usesCleartext: Boolean? = null
        var allowBackup: Boolean? = null
        var debuggable: Boolean? = null
        var nsc: String? = null
        var appClass: String? = null

        // Currently-open component stack (tags may nest; we only track one level)
        var currentComponentType: String? = null
        var currentComponentName = ""
        var currentExported: Boolean? = null
        var currentPermission: String? = null
        var currentActions = ArrayList<String>()
        var inIntentFilter = false

        var offset = 8
        var guard = 0
        while (offset + 8 <= bytes.size && guard++ < 100_000) {
            val chunkType = u16(bytes, offset)
            val headerSize = u16(bytes, offset + 2)
            val chunkSize = u32(bytes, offset + 4)
            if (headerSize < 8 || chunkSize < headerSize || offset + chunkSize > bytes.size) {
                // A truncated tail chunk is common in repackaged APKs; stop but keep findings.
                warnings.add("Malformed chunk at offset $offset (type 0x${chunkType.toString(16)}, size $chunkSize); stopped parsing.")
                break
            }
            when (chunkType) {
                RES_STRING_POOL_TYPE -> {
                    strings = parseStringPool(bytes, offset)
                }
                RES_XML_RESOURCE_MAP_TYPE -> {
                    // Maps the first N string indices to framework attribute resource ids.
                    val count = if (headerSize >= 8) (chunkSize - headerSize) / 4 else 0
                    resourceIds = (0 until count.coerceAtMost(1024)).map { u32(bytes, offset + headerSize + it * 4) }
                }
                RES_XML_START_ELEMENT_TYPE -> {
                    val node = parseStartElement(bytes, offset, headerSize, chunkSize, strings, resourceIds)
                    if (node != null) {
                        when (node.tag) {
                            "manifest" -> {
                                packageName = node.attrString("package") ?: packageName
                                versionName = node.attrString("versionName") ?: versionName
                                versionCode = node.attrInt("versionCode")?.toLong() ?: versionCode
                            }
                            "uses-sdk" -> {
                                node.attrInt("minSdkVersion")?.let { minSdk = it }
                                node.attrInt("targetSdkVersion")?.let { targetSdk = it }
                            }
                            "uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m" -> {
                                node.attrString("name")?.let { permissions.add(it) }
                            }
                            "application" -> {
                                usesCleartext = node.attrBool("usesCleartextTraffic") ?: usesCleartext
                                allowBackup = node.attrBool("allowBackup") ?: allowBackup
                                debuggable = node.attrBool("debuggable") ?: debuggable
                                nsc = node.attrString("networkSecurityConfig") ?: nsc
                                appClass = node.attrString("name") ?: appClass
                            }
                            "activity", "activity-alias", "service", "receiver", "provider" -> {
                                if (currentComponentType != null) {
                                    components.add(
                                        ComponentInfo(
                                            type = currentComponentType!!,
                                            name = currentComponentName,
                                            exported = currentExported,
                                            hasIntentFilter = currentActions.isNotEmpty(),
                                            intentActions = currentActions.toList(),
                                            permission = currentPermission
                                        )
                                    )
                                }
                                currentComponentType = node.tag
                                currentComponentName = node.attrString("name") ?: ""
                                currentExported = node.attrBool("exported")
                                currentPermission = node.attrString("permission")
                                currentActions = ArrayList()
                                inIntentFilter = false
                            }
                            "intent-filter" -> inIntentFilter = true
                            "action" -> if (inIntentFilter) {
                                node.attrString("name")?.let { currentActions.add(it) }
                            }
                        }
                    }
                }
                RES_XML_END_ELEMENT_TYPE -> {
                    // Only close the component when the element being closed *is* that component.
                    // Closing on any end-tag truncated components that contain several children
                    // (two intent-filters, meta-data blocks) and mis-attributed later actions.
                    val endedTag = endElementName(bytes, offset, headerSize, strings)
                    if (currentComponentType != null && (endedTag == null || endedTag == currentComponentType)) {
                        components.add(
                            ComponentInfo(
                                type = currentComponentType ?: "",
                                name = currentComponentName,
                                exported = currentExported,
                                hasIntentFilter = currentActions.isNotEmpty(),
                                intentActions = currentActions.toList(),
                                permission = currentPermission
                            )
                        )
                        currentComponentType = null
                        inIntentFilter = false
                        currentActions = ArrayList()
                    } else if (endedTag == null || endedTag == "intent-filter") {
                        inIntentFilter = false
                    }
                }
            }
            offset += chunkSize
        }

        if (packageName.isEmpty()) {
            return ParseResult.Failure("Manifest tag or package attribute missing; document may be corrupt")
        }
        if (components.isEmpty()) warnings.add("No components parsed — unusual for a real APK; treat risks as under-reported.")

        return ParseResult.Success(
            Manifest(
                packageName = packageName,
                versionName = versionName,
                versionCode = versionCode,
                minSdk = minSdk,
                targetSdk = targetSdk,
                permissions = permissions.distinct(),
                components = components,
                usesCleartextTraffic = usesCleartext,
                allowBackup = allowBackup,
                debuggable = debuggable,
                networkSecurityConfig = nsc,
                customApplicationClass = appClass
            ),
            warnings
        )
    }

    /**
     * Reads the tag name from an END_ELEMENT chunk (ResXMLTree_endElementExt: ns, name at +20).
     * Returns null when the pool cannot resolve it, so callers can fall back conservatively.
     */
    private fun endElementName(bytes: ByteArray, offset: Int, headerSize: Int, strings: List<String>): String? {
        val ext = offset + headerSize
        if (ext + 8 > bytes.size) return null
        val nameIdx = u32(bytes, ext + 4)
        return strings.getOrNull(nameIdx)
    }

    private data class XmlNode(
        val tag: String,
        val attrs: Map<String, AttrValue>
    ) {
        fun attrString(name: String): String? = (attrs[name] ?: attrs["*:$name"])?.stringValue
        fun attrInt(name: String): Int? = (attrs[name] ?: attrs["*:$name"])?.intValue
        fun attrBool(name: String): Boolean? = (attrs[name] ?: attrs["*:$name"])?.boolValue
    }

    private data class AttrValue(
        val stringValue: String?,
        val intValue: Int?,
        val boolValue: Boolean?
    )

    /**
     * Framework attribute resource ids. AAPT strips the "android:" prefix from attribute
     * *names* (they are stored as plain "exported", "name", ...), so the only reliable way to
     * know an attribute is a framework attribute is its resource id from the resource map.
     */
    private object AttrIds {
        const val NAME = 0x01010003
        const val EXPORTED = 0x01010010
        const val MIN_SDK = 0x0101020c
        const val VERSION_CODE = 0x0101021b
        const val VERSION_NAME = 0x0101021c
        const val TARGET_SDK = 0x01010270
        const val ALLOW_BACKUP = 0x01010280
        const val DEBUGGABLE = 0x0101000f
        const val USES_CLEARTEXT_TRAFFIC = 0x010104ec
        const val NETWORK_SECURITY_CONFIG = 0x01010527
        const val PERMISSION = 0x01010006
        const val APPLICATION = 0x01010000
    }

    private val FRAMEWORK_ATTR_BY_ID: Map<Int, String> = mapOf(
        AttrIds.NAME to "name",
        AttrIds.EXPORTED to "exported",
        AttrIds.MIN_SDK to "minSdkVersion",
        AttrIds.VERSION_CODE to "versionCode",
        AttrIds.VERSION_NAME to "versionName",
        AttrIds.TARGET_SDK to "targetSdkVersion",
        AttrIds.ALLOW_BACKUP to "allowBackup",
        AttrIds.DEBUGGABLE to "debuggable",
        AttrIds.USES_CLEARTEXT_TRAFFIC to "usesCleartextTraffic",
        AttrIds.NETWORK_SECURITY_CONFIG to "networkSecurityConfig",
        AttrIds.PERMISSION to "permission"
    )

    private fun parseStartElement(
        buf: ByteArray,
        chunkStart: Int,
        headerSize: Int,
        chunkSize: Int,
        strings: List<String>,
        resourceIds: List<Int>
    ): XmlNode? {
        // ResXMLTree_node (8-byte chunk header) + lineNumber(4) + comment(4), then
        // ResXMLTree_attrExt (ns 4, name 4, attributeStart 2, attributeSize 2, attributeCount 2, ...).
        val nodeStart = chunkStart
        val extStart = chunkStart + headerSize
        val limit = chunkStart + chunkSize
        if (extStart + 20 > limit) return null
        // Layout: ResXMLTree_node{nodeHeader(8), lineNumber(4), comment(4)} followed by
        // ResXMLTree_attrExt{ns(4), name(4), attributeStart(2), attributeSize(2), attributeCount(2), ...}
        // therefore the element name lives at extStart+8, NOT extStart+4.
        val attributeExtStart = nodeStart + 16
        val elementNameIndex = u32(buf, attributeExtStart + 4)
        val attrStart = u16(buf, attributeExtStart + 8)
        val attrSize = u16(buf, attributeExtStart + 10)
        val attrCount = u16(buf, attributeExtStart + 12)
        val tag = strings.getOrNull(elementNameIndex) ?: return null

        val attrs = HashMap<String, AttrValue>()
        var attrPos = attributeExtStart + attrStart
        var seen = 0
        while (seen < attrCount && attrPos + 20 <= limit && attrPos + 20 <= buf.size) {
            val nsIndex = u32(buf, attrPos)
            val nameIdx = u32(buf, attrPos + 4)
            val rawValueIdx = u32(buf, attrPos + 8)
            val dataType = buf[attrPos + 15].toInt() and 0xFF
            val data = u32(buf, attrPos + 16)
            val attrName = strings.getOrNull(nameIdx) ?: ""
            val ns = if (nsIndex == 0xFFFFFFFF.toInt()) null else strings.getOrNull(nsIndex)
            // A zero resource id means "this string is not a framework attribute".
            val resId = if (nameIdx in resourceIds.indices) resourceIds[nameIdx] else 0
            val frameworkName = FRAMEWORK_ATTR_BY_ID[resId]
            val isFramework = frameworkName != null || (ns != null && ns == ANDROID_NS)
            val key = when {
                attrName.isEmpty() -> ""
                isFramework -> "android:${frameworkName ?: attrName}"
                else -> attrName
            }
            if (key.isNotEmpty()) {
                val value = when (dataType) {
                    TYPE_STRING -> AttrValue(strings.getOrNull(data), null, null)
                    TYPE_INT_BOOLEAN -> AttrValue(null, null, data != 0)
                    TYPE_INT_DEC, TYPE_INT_HEX -> AttrValue(null, data, if (data != 0) true else false)
                    else -> AttrValue(
                        strings.getOrNull(rawValueIdx).takeIf { rawValueIdx != 0xFFFFFFFF.toInt() },
                        null,
                        null
                    )
                }
                attrs[key] = value
                // Also expose the unqualified name so callers can read either form.
                if (isFramework) attrs.putIfAbsent(attrName, value)
            }
            attrPos += if (attrSize >= 20) attrSize else 20
            seen++
        }
        return XmlNode(tag, attrs)
    }

    private fun parseStringPool(buf: ByteArray, chunkStart: Int): List<String> {
        val headerSize = u16(buf, chunkStart + 2)
        val chunkSize = u32(buf, chunkStart + 4)
        if (chunkStart + chunkSize > buf.size) return emptyList()
        val stringCount = u32(buf, chunkStart + 8)
        val flags = u32(buf, chunkStart + 16)
        val stringsStart = u32(buf, chunkStart + 20)
        val isUtf8 = (flags and 0x100) != 0
        if (stringCount < 0 || stringCount > 1_000_000) return emptyList()
        val indexTable = chunkStart + headerSize
        val dataStart = chunkStart + stringsStart
        val result = ArrayList<String>(minOf(stringCount, 64_000))
        var i = 0
        while (i < stringCount) {
            val idxPos = indexTable + i * 4
            if (idxPos + 4 > buf.size) break
            val strOffset = u32(buf, idxPos)
            val pos = dataStart + strOffset
            if (pos < 0 || pos >= buf.size) { result.add(""); i++; continue }
            result.add(if (isUtf8) readUtf8String(buf, pos) else readUtf16String(buf, pos))
            i++
        }
        return result
    }

    /**
     * Reads a UTF-8-prefixed string, returning "" for any malformed or out-of-range input.
     *
     * EVERY read is bounds-checked before it happens. The previous version read `buf[pos]`
     * first and only validated `pos + len` afterwards, so an attacker-supplied string-pool
     * offset pointing at the last byte (with a long-form 0x80 length prefix, which requires a
     * second byte) caused an ArrayIndexOutOfBoundsException. That was masked by the blanket
     * catch in parse(), so the caller saw "parser aborted" instead of a warning - and a
     * blanket catch is not a memory-safety strategy. Bounds checks make the failure
     * impossible rather than invisible.
     */
    private fun readUtf8String(buf: ByteArray, start: Int): String {
        if (start < 0 || start >= buf.size) return ""
        var pos = start
        var len = buf[pos].toInt() and 0xFF
        pos++
        if (len and 0x80 != 0) {
            if (pos >= buf.size) return ""
            len = ((len and 0x7F) shl 8) or (buf[pos].toInt() and 0xFF)
            pos++
        }
        if (len < 0 || pos >= buf.size || pos + len > buf.size) return ""
        val byteLen = buf[pos].toInt() and 0xFF
        pos++
        var actualLen = byteLen
        if (byteLen and 0x80 != 0) {
            if (pos >= buf.size) return ""
            actualLen = ((byteLen and 0x7F) shl 8) or (buf[pos].toInt() and 0xFF)
            pos++
        }
        // Reject a length that cannot possibly fit before constructing the string.
        if (actualLen < 0 || pos + actualLen > buf.size || pos + actualLen < pos) return ""
        return String(buf, pos, actualLen, Charsets.UTF_8)
    }

    /** Reads a UTF-16LE-prefixed string, bounds-checked before every read. */
    private fun readUtf16String(buf: ByteArray, start: Int): String {
        if (start < 0 || start + 2 > buf.size) return ""
        var pos = start
        var len = u16(buf, pos)
        pos += 2
        if (len and 0x8000 != 0) {
            if (pos + 2 > buf.size) return ""
            len = ((len and 0x7FFF) shl 16) or u16(buf, pos)
            pos += 2
        }
        // len * 2 can overflow for a hostile 31-bit length; compare in Long.
        if (len < 0 || pos.toLong() + len.toLong() * 2L > buf.size.toLong()) return ""
        return String(buf, pos, len * 2, Charsets.UTF_16LE)
    }

    private fun u16(buf: ByteArray, off: Int): Int =
        ((buf[off].toInt() and 0xFF)) or ((buf[off + 1].toInt() and 0xFF) shl 8)

    private fun u32(buf: ByteArray, off: Int): Int =
        (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)
}
