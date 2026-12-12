package com.tiktokstreakbot.engine

import com.tiktokstreakbot.data.ConfigStore
import com.tiktokstreakbot.data.ConversationSummary
import org.json.JSONArray
import org.json.JSONObject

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
        val rawText: String = ""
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

    fun parseReadyCheck(rawEvalResult: String?): Boolean {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return false
        return runCatching { JSONObject(text).optBoolean("ready", false) }.getOrDefault(false)
    }

    fun parseConversationsJson(rawEvalResult: String?): List<ConversationSummary> {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return emptyList()
        val arr = try {
            JSONArray(text)
        } catch (_: Exception) {
            return emptyList()
        }

        val seenIds = HashSet<String>()
        val results = ArrayList<ConversationSummary>()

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
            val convId = if (attrId.isNotEmpty()) {
                attrId
            } else {
                val slug = name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "_").trim('_')
                if (slug.isNotEmpty()) "chat_$slug" else "contact_$i"
            }

            if (seenIds.add(convId)) {
                results.add(
                    ConversationSummary(
                        id = convId,
                        name = name,
                        lastMessagePreview = preview.ifEmpty { null }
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

    fun parseActiveHeaderResult(rawEvalResult: String?): ActiveHeaderResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return ActiveHeaderResult(found = false)
        return try {
            val obj = JSONObject(text)
            ActiveHeaderResult(
                found = obj.optBoolean("found", false),
                name = obj.safeOptString("name").trim(),
                rawText = obj.safeOptString("rawText").trim()
            )
        } catch (_: Exception) {
            ActiveHeaderResult(found = false)
        }
    }

    fun doesHeaderMatchTarget(header: ActiveHeaderResult, targetName: String): Boolean {
        val target = targetName.trim().lowercase()
        if (target.isEmpty() || !header.found) return false
        val headerName = header.name.trim().lowercase()
        val headerRaw = header.rawText.trim().lowercase()
        if (headerName == "messages") return false
        return headerName == target ||
            (headerName.length >= 2 && (headerName.contains(target) || target.contains(headerName))) ||
            headerRaw.contains(target)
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

    data class InputClearedResult(
        val cleared: Boolean,
        val remaining: String = ""
    )

    fun parseInputClearedDetail(rawEvalResult: String?): InputClearedResult {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return InputClearedResult(false, "empty-eval")
        return try {
            val obj = JSONObject(text)
            InputClearedResult(
                cleared = obj.optBoolean("cleared", false),
                remaining = obj.safeOptString("remaining")
            )
        } catch (_: Exception) {
            InputClearedResult(false, "parse-error")
        }
    }

    fun parseInputClearedResult(rawEvalResult: String?): Boolean =
        parseInputClearedDetail(rawEvalResult).cleared

    fun parseMessageCount(rawEvalResult: String?): Int {
        val text = unquoteJsEvalResult(rawEvalResult)
        if (text.isBlank()) return -1
        return runCatching { JSONObject(text).optInt("count", -1) }.getOrDefault(-1)
    }

    private fun JSONObject.safeOptString(key: String): String =
        if (isNull(key)) "" else optString(key, "")
}
