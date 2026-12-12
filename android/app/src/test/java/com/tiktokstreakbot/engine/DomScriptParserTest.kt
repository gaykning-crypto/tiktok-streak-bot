package com.tiktokstreakbot.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DomScriptParserTest {

    @Test
    fun unquotesChromiumEvaluateJavascriptStringResult() {
        val inner = """{"onLoginPage":false,"hasPositiveSignal":true}"""
        val chromiumQuoted = JSONObject.quote(inner)
        val parsed = DomScriptParser.parseLoginCheck(chromiumQuoted)

        assertFalse(parsed.onLoginPage)
        assertTrue(parsed.hasPositiveSignal)
    }

    @Test
    fun parsesAndFiltersScrapedConversations() {
        val rawJson = """
            [
              {"id":"conv_1","name":"Alice","preview":"🔥","rawText":"Alice 🔥"},
              {"id":"conv_2","name":"Bob","preview":"Bob","rawText":"Bob"},
              {"id":"conv_3","name":"Carol","preview":"Hey","rawText":"Carol liked your video"},
              {"id":"","name":"Dave 🔥","preview":"hi","rawText":"Dave 🔥 hi"},
              {"id":"conv_1","name":"Alice Duplicate","preview":"yo","rawText":"Alice Duplicate yo"},
              {"id":"conv_4","name":"You sent a sticker","preview":"x","rawText":"You sent a sticker"}
            ]
        """.trimIndent()

        val result = DomScriptParser.parseConversationsJson(JSONObject.quote(rawJson))

        assertEquals(2, result.size)
        assertEquals("conv_1", result[0].id)
        assertEquals("Alice", result[0].name)
        assertEquals("🔥", result[0].lastMessagePreview)
        assertEquals("chat_dave", result[1].id)
        assertEquals("Dave 🔥", result[1].name)
        assertEquals("hi", result[1].lastMessagePreview)
    }

    @Test
    fun generatesStableUnicodeFallbackIdsForThaiNicknamesWithoutDataConvId() {
        val rawJson = """
            [
              {"id":"","name":"สมชาย","preview":"hi","rawText":"สมชาย hi"},
              {"id":"","name":"มานะ 99","preview":"🔥","rawText":"มานะ 99 🔥"}
            ]
        """.trimIndent()

        val result = DomScriptParser.parseConversationsJson(JSONObject.quote(rawJson))

        assertEquals(2, result.size)
        assertEquals("chat_สมชาย", result[0].id)
        assertEquals("สมชาย", result[0].name)
        assertEquals("chat_มานะ_99", result[1].id)
        assertEquals("มานะ 99", result[1].name)
    }

    @Test
    fun parsesSelectTypeAndClearResultsSafely() {
        assertTrue(DomScriptParser.parseSelectResult(JSONObject.quote("""{"found":true}""")))
        assertFalse(DomScriptParser.parseSelectResult("null"))

        val typed = DomScriptParser.parseTypeAndSendResult(
            JSONObject.quote("""{"ok":true,"detail":"enter+button"}""")
        )
        assertTrue(typed.ok)
        assertEquals("enter+button", typed.detail)

        assertTrue(DomScriptParser.parseInputClearedResult(JSONObject.quote("""{"cleared":true}""")))
        assertFalse(DomScriptParser.parseInputClearedResult(JSONObject.quote("""{"cleared":false}""")))

        val clearedDetail = DomScriptParser.parseInputClearedDetail(
            JSONObject.quote("""{"cleared":false,"remaining":"🔥"}""")
        )
        assertFalse(clearedDetail.cleared)
        assertEquals("🔥", clearedDetail.remaining)
    }

    @Test
    fun handlesNullJsonFieldsAndInvalidPayloadsWithoutLiteralNullStrings() {
        val rawWithNulls = """
            [
              {"id":null,"name":"Eve","preview":null,"rawText":null},
              {"id":"conv_null_name","name":null,"preview":"hi","rawText":"hi"}
            ]
        """.trimIndent()

        val conversations = DomScriptParser.parseConversationsJson(JSONObject.quote(rawWithNulls))
        assertEquals(1, conversations.size)
        assertEquals("chat_eve", conversations[0].id)
        assertEquals("Eve", conversations[0].name)

        val emptyTyped = DomScriptParser.parseTypeAndSendResult("null")
        assertFalse(emptyTyped.ok)
        assertEquals("empty-eval", emptyTyped.detail)

        val nullDetailTyped = DomScriptParser.parseTypeAndSendResult(
            JSONObject.quote("""{"ok":false,"detail":null}""")
        )
        assertFalse(nullDetailTyped.ok)
        assertEquals("", nullDetailTyped.detail)

        assertTrue(DomScriptParser.parseReadyCheck(JSONObject.quote("""{"ready":true}""")))
        assertFalse(DomScriptParser.parseReadyCheck("  null  "))
        assertFalse(DomScriptParser.parseReadyCheck("not-json"))

        val scrollOk = DomScriptParser.parseScrollResult(JSONObject.quote("""{"scrolled":true,"atEnd":false}"""))
        assertTrue(scrollOk.scrolled)
        assertFalse(scrollOk.atEnd)
        val scrollBad = DomScriptParser.parseScrollResult("null")
        assertFalse(scrollBad.scrolled)
        assertTrue(scrollBad.atEnd)
    }

    @Test
    fun escapesMessageAndTargetStringsInDomScripts() {
        val insertScript = TikTokDomScripts.scriptInsertMessage("Hi \"Alex\"\\\n🔥")
        assertTrue(insertScript.contains(JSONObject.quote("Hi \"Alex\"\\\n🔥")))
        assertTrue(insertScript.contains("ClipboardEvent('paste'"))
        assertTrue(insertScript.contains("DataTransfer"))

        assertTrue(TikTokDomScripts.SCRIPT_TRIGGER_SEND.contains("[data-e2e='message-send']"))
        assertFalse(TikTokDomScripts.SCRIPT_TRIGGER_SEND.contains("pointerdown"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("chat-room-header"))

        val verifyScript = TikTokDomScripts.scriptVerifyInputCleared("🔥")
        assertTrue(verifyScript.contains(JSONObject.quote("🔥")))

        val selectScript = TikTokDomScripts.scriptSelectConversation("id\"1", "Alice's Chat")
        assertTrue(selectScript.contains(JSONObject.quote("id\"1")))
        assertTrue(selectScript.contains(JSONObject.quote("Alice's Chat")))

        val exactIdx = selectScript.indexOf("txt === targetName")
        val subIdx = selectScript.indexOf("indexOf(targetName)")
        assertTrue(exactIdx in 0 until subIdx)
        assertTrue(selectScript.contains("collectConversationItems"))
        assertFalse(selectScript.contains("fields.rawText"))
        assertTrue(TikTokDomScripts.SCRIPT_SCRAPE_CONVERSATIONS.contains("collectConversationItems"))
        assertTrue(TikTokDomScripts.scriptScrollConversationList(400).contains("new Event('scroll'"))
    }

    @Test
    fun parsesAndMatchesActiveChatHeaderSafely() {
        val header = DomScriptParser.parseActiveHeaderResult(
            JSONObject.quote("""{"found":true,"name":"Sillaphat","rawText":"Sillaphat\n@sillaphat"}""")
        )
        assertTrue(header.found)
        assertEquals("Sillaphat", header.name)
        assertTrue(DomScriptParser.doesHeaderMatchTarget(header, "Sillaphat"))
        assertTrue(DomScriptParser.doesHeaderMatchTarget(header, "sillaphat"))
        assertFalse(DomScriptParser.doesHeaderMatchTarget(header, "Alice"))
        assertFalse(DomScriptParser.doesHeaderMatchTarget(DomScriptParser.parseActiveHeaderResult("null"), "Sillaphat"))
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Messages", rawText = "Messages"),
                "Alice"
            )
        )
        assertEquals(3, DomScriptParser.parseMessageCount(JSONObject.quote("""{"count":3}""")))
        assertEquals(-1, DomScriptParser.parseMessageCount("null"))
        assertTrue(TikTokDomScripts.scriptInsertViaPaste("🔥").contains("ClipboardEvent('paste'"))
        assertFalse(TikTokDomScripts.scriptInsertViaPaste("🔥").contains("execCommand('insertText'"))
        assertTrue(TikTokDomScripts.scriptInsertViaExecCommand("🔥").contains("execCommand('insertText'"))
        assertTrue(TikTokDomScripts.scriptCountChatMessageMatches("🔥").contains("composerRoot"))
    }
}
