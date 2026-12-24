package com.tiktokstreakbot.engine

import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

object DomScriptParser {

    data class LoginCheckResult(
        val onLoginPage: Boolean,
        val hasPositiveSignal: Boolean
    )

    data class ActionBoolResult(
        val ok: Boolean,
        val detail: String = ""
    )

    data class ScrollResult(
        val scrolled: Boolean,
        val atEnd: Boolean
    )

    data class ActiveHeaderResult(
        val found: Boolean,
        val name: String = "",
        val rawText: String = "",
        val handle: String = "",
        val diag: String = ""
    )

    data class ConversationRowInspection(
        val found: Boolean,
        val index: Int = -1,
        val name: String = "",
        val preview: String = "",
        val handle: String = ""
    )

    data class NetworkFlightState(
        val installed: Boolean = false,
        val inFlight: Int = 0,
        val completedPosts: Int = 0,
        val lastStatus: Int = 0
    )

    data class ComposerTextResult(
        val present: Boolean,
        val placeholderVisible: Boolean = false,
        val text: String = "",
        val detail: String = ""
    )

    data class MessageCountSnapshot(
        val count: Int,
        val totalNodes: Int = -1,
        val untaggedCount: Int = 0
    )

    private val NOTIFICATION_ACTIVITY_PHRASES = listOf(
        "started following you",
        "liked your video",
        "mentioned you",
        "commented on",
        "system notifications"
    )

    private val SYSTEM_ROW_NAMES = setOf(
        "new followers",
        "activity",
        "system notifications",
        "message requests",
        "requests"
    )

    fun unquoteJsEvalResult(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val trimmed = raw.trim()
        if (trimmed == "null") return ""
        if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            return try {
                JSONArray("[$trimmed]").getString(0)
            } catch (_: Exception) {
                trimmed.removeSurrounding("\"")
            }
        }
        return trimmed
    }

    fun parseLoginCheck(rawEvalResult: String?): LoginCheckResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return LoginCheckResult(onLoginPage = false, hasPositiveSignal = false)
        return try {
            val obj = JSONObject(text)
            LoginCheckResult(
                onLoginPage = obj.optBoolean("onLoginPage", false),
                hasPositiveSignal = obj.optBoolean("hasPositiveSignal", false)
            )
        } catch (_: Exception) {
            LoginCheckResult(onLoginPage = false, hasPositiveSignal = false)
        }
    }

    fun parseSelfHandle(rawEvalResult: String?): String? {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return null
        return runCatching {
            ConfigStore.normalizeHandle(JSONObject(text).safeOptString("handle"))
        }.getOrNull()
    }

    fun parseReadyCheck(rawEvalResult: String?): Boolean {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return false
        return runCatching { JSONObject(text).optBoolean("ready", false) }.getOrDefault(false)
    }

    internal fun shortNameHash(name: String, length: Int = 12): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(name.trim().toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            hex.append(Character.forDigit((b.toInt() shr 4) and 0xF, 16))
            hex.append(Character.forDigit(b.toInt() and 0xF, 16))
        }
        return hex.substring(0, length.coerceIn(1, hex.length))
    }

    private data class ParsedRow(
        val attrId: String,
        val name: String,
        val preview: String,
        val slug: String,
        val handle: String?
    )

    fun parseConversationsJson(rawEvalResult: String?): List<ConversationSummary> {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return emptyList()
        val arr = try {
            JSONArray(text)
        } catch (_: Exception) {
            return emptyList()
        }

        val candidates = ArrayList<ParsedRow>()
        val namesBySlug = HashMap<String, MutableSet<String>>()

        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val rawLower = obj.safeOptString("rawText").lowercase()
            if (NOTIFICATION_ACTIVITY_PHRASES.any { rawLower.contains(it) }) {
                continue
            }

            val name = obj.safeOptString("name").trim()
            if (name.isEmpty() || ConfigStore.isDisallowedName(name) || name.lowercase() in SYSTEM_ROW_NAMES) {
                continue
            }

            val preview = obj.safeOptString("preview").trim()
            if (preview.isNotEmpty() && name == preview) {
                continue
            }

            val attrId = obj.safeOptString("id").trim()
            val slug = if (attrId.isEmpty()) {
                name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_')
            } else {
                ""
            }
            if (attrId.isEmpty() && slug.isNotEmpty()) {
                namesBySlug.getOrPut(slug) { HashSet() }.add(name)
            }
            val handle = ConfigStore.normalizeHandle(obj.safeOptString("handle"))
            candidates.add(
                ParsedRow(
                    attrId = attrId,
                    name = name,
                    preview = preview,
                    slug = slug,
                    handle = handle
                )
            )
        }

        val seenIds = HashSet<String>()
        val results = ArrayList<ConversationSummary>()

        for (row in candidates) {
            val convId = when {
                row.attrId.isNotEmpty() -> row.attrId
                row.slug.isEmpty() -> "chat_h_${shortNameHash(row.name, 12)}"
                (namesBySlug[row.slug]?.size ?: 0) > 1 -> "chat_${row.slug}_${shortNameHash(row.name, 8)}"
                else -> "chat_${row.slug}"
            }

            if (seenIds.add(convId)) {
                results.add(
                    ConversationSummary(
                        id = convId,
                        name = row.name,
                        lastMessagePreview = row.preview.ifEmpty { null },
                        handle = row.handle
                    )
                )
            }
        }
        return results
    }

    fun parseSelectResult(rawEvalResult: String?): Boolean {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return false
        return runCatching { JSONObject(text).optBoolean("found", false) }.getOrDefault(false)
    }

    private fun extractHandleFromRawLines(rawText: String): String {
        val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.startsWith("@")) {
                val norm = ConfigStore.normalizeHandle(line)
                if (norm != null) return norm
            }
        }
        return ""
    }

    fun parseActiveHeaderResult(rawEvalResult: String?): ActiveHeaderResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return ActiveHeaderResult(found = false)
        return try {
            val obj = JSONObject(text)
            val raw = obj.safeOptString("rawText").trim()
            val explicitHandle = ConfigStore.normalizeHandle(obj.safeOptString("handle"))
            val resolvedHandle = explicitHandle ?: extractHandleFromRawLines(raw)
            ActiveHeaderResult(
                found = obj.optBoolean("found", false),
                name = obj.safeOptString("name").trim(),
                rawText = raw,
                handle = resolvedHandle,
                diag = obj.safeOptString("diag").trim()
            )
        } catch (_: Exception) {
            ActiveHeaderResult(found = false)
        }
    }

    fun parseConversationRowInspection(rawEvalResult: String?): ConversationRowInspection {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return ConversationRowInspection(found = false)
        return try {
            val obj = JSONObject(text)
            ConversationRowInspection(
                found = obj.optBoolean("found", false),
                index = obj.optInt("index", -1),
                name = obj.safeOptString("name").trim(),
                preview = obj.safeOptString("preview").trim(),
                handle = ConfigStore.normalizeHandle(obj.safeOptString("handle")).orEmpty()
            )
        } catch (_: Exception) {
            ConversationRowInspection(found = false)
        }
    }

    fun parseNetworkFlightState(rawEvalResult: String?): NetworkFlightState {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return NetworkFlightState()
        return try {
            val obj = JSONObject(text)
            NetworkFlightState(
                installed = obj.optBoolean("installed", false),
                inFlight = obj.optInt("inFlight", 0).coerceAtLeast(0),
                completedPosts = obj.optInt("completedPosts", 0).coerceAtLeast(0),
                lastStatus = obj.optInt("lastStatus", 0)
            )
        } catch (_: Exception) {
            NetworkFlightState()
        }
    }

    private fun normalizeMatchName(value: String): String =
        value.replace("\u200B", "")
            .replace("\uFEFF", "")
            .replace('\u00A0', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase()

    private fun extractTruncationPrefix(normalized: String): String? {
        val stripped = when {
            normalized.endsWith("...") -> normalized.removeSuffix("...")
            normalized.endsWith("…") -> normalized.removeSuffix("…")
            else -> return null
        }.trimEnd('.', '…', ' ')
        return stripped.takeIf { it.length >= 4 }
    }

    fun doesHeaderMatchTarget(
        header: ActiveHeaderResult,
        targetName: String,
        targetHandle: String? = null
    ): Boolean {
        if (!header.found) return false
        val headerName = normalizeMatchName(header.name)
        if (headerName.isEmpty() || headerName == "messages") return false
        val target = normalizeMatchName(targetName)
        if (target.isNotEmpty()) {
            if (headerName == target) return true
            val headerPrefix = extractTruncationPrefix(headerName)
            if (headerPrefix != null && target.startsWith(headerPrefix)) return true
            val targetPrefix = extractTruncationPrefix(target)
            if (targetPrefix != null && headerName.startsWith(targetPrefix)) return true
        }
        val expectedHandle = ConfigStore.normalizeHandle(targetHandle)
        val actualHandle = ConfigStore.normalizeHandle(header.handle)
        if (expectedHandle != null && actualHandle != null && expectedHandle == actualHandle) {
            return true
        }
        return false
    }

    fun parseScrollResult(rawEvalResult: String?): ScrollResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return ScrollResult(scrolled = false, atEnd = true)
        return try {
            val obj = JSONObject(text)
            ScrollResult(
                scrolled = obj.optBoolean("scrolled", false),
                atEnd = obj.optBoolean("atEnd", true)
            )
        } catch (_: Exception) {
            ScrollResult(scrolled = false, atEnd = true)
        }
    }

    fun parseTypeAndSendResult(rawEvalResult: String?): ActionBoolResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return ActionBoolResult(false, "empty-eval")
        return try {
            val obj = JSONObject(text)
            ActionBoolResult(
                ok = obj.optBoolean("ok", false),
                detail = obj.safeOptString("detail")
            )
        } catch (_: Exception) {
            ActionBoolResult(false, "parse-error")
        }
    }

    fun parseComposerTextResult(rawEvalResult: String?): ComposerTextResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return ComposerTextResult(present = false, detail = "empty-eval")
        return try {
            val obj = JSONObject(text)
            ComposerTextResult(
                present = obj.optBoolean("present", false),
                placeholderVisible = obj.optBoolean("placeholderVisible", false),
                text = obj.safeOptString("text"),
                detail = obj.safeOptString("detail")
            )
        } catch (_: Exception) {
            ComposerTextResult(present = false, detail = "parse-error")
        }
    }

    data class InputClearedResult(
        val cleared: Boolean,
        val remaining: String = "",
        val placeholderVisible: Boolean = false
    )

    fun parseInputClearedDetail(rawEvalResult: String?): InputClearedResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return InputClearedResult(false, "empty-eval")
        return try {
            val obj = JSONObject(text)
            InputClearedResult(
                cleared = obj.optBoolean("cleared", false),
                remaining = obj.safeOptString("remaining"),
                placeholderVisible = obj.optBoolean("placeholderVisible", false)
            )
        } catch (_: Exception) {
            InputClearedResult(false, "parse-error")
        }
    }

    fun parseInputClearedResult(rawEvalResult: String?): Boolean =
        parseInputClearedDetail(rawEvalResult).cleared

    fun parseMessageSnapshot(rawEvalResult: String?): MessageCountSnapshot {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return MessageCountSnapshot(count = -1, totalNodes = -1, untaggedCount = 0)
        return try {
            val obj = JSONObject(text)
            MessageCountSnapshot(
                count = obj.optInt("count", -1),
                totalNodes = obj.optInt("totalNodes", -1),
                untaggedCount = obj.optInt("untaggedCount", 0).coerceAtLeast(0)
            )
        } catch (_: Exception) {
            MessageCountSnapshot(count = -1, totalNodes = -1, untaggedCount = 0)
        }
    }

    fun parseMessageCount(rawEvalResult: String?): Int =
        parseMessageSnapshot(rawEvalResult).count

    private fun JSONObject.safeOptString(key: String): String =
        if (isNull(key)) "" else optString(key, "")
}
