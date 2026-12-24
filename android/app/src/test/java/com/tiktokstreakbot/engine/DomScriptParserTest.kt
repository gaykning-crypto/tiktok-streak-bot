package com.tiktokstreakbot.engine

import com.tiktokstreakbot.data.SessionStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun generatesDeterministicIdsForEmojiOnlyAndSameSlugFriendsWithoutCollisions() {
        val batchA = """
            [
              {"id":"","name":"🔥","preview":"yo","rawText":"🔥 yo"},
              {"id":"","name":"💀","preview":"hi","rawText":"💀 hi"},
              {"id":"","name":"Alex 🔥","preview":"hey","rawText":"Alex 🔥 hey"},
              {"id":"","name":"Alex 💀","preview":"sup","rawText":"Alex 💀 sup"}
            ]
        """.trimIndent()

        val batchB = """
            [
              {"id":"","name":"Alex 💀","preview":"sup","rawText":"Alex 💀 sup"},
              {"id":"","name":"💀","preview":"hi","rawText":"💀 hi"},
              {"id":"","name":"Alex 🔥","preview":"hey","rawText":"Alex 🔥 hey"},
              {"id":"","name":"🔥","preview":"yo","rawText":"🔥 yo"}
            ]
        """.trimIndent()

        val resA = DomScriptParser.parseConversationsJson(JSONObject.quote(batchA))
        val resB = DomScriptParser.parseConversationsJson(JSONObject.quote(batchB))

        assertEquals(4, resA.size)
        assertEquals(4, resB.size)

        val mapA = resA.associateBy { it.name }
        val mapB = resB.associateBy { it.name }

        // Emoji-only friends use deterministic chat_h_<12hex> IDs, never unstable contact_$i
        val fireId = mapA["🔥"]!!.id
        val skullId = mapA["💀"]!!.id
        assertTrue(fireId.startsWith("chat_h_"))
        assertEquals(19, fireId.length) // "chat_h_" (7) + 12 hex
        assertTrue(skullId.startsWith("chat_h_"))
        assertNotEquals(fireId, skullId)
        assertEquals(fireId, mapB["🔥"]!!.id)
        assertEquals(skullId, mapB["💀"]!!.id)

        // Same-slug collisions ("Alex 🔥" vs "Alex 💀") get distinct, order-independent hash suffixes
        val alexFireId = mapA["Alex 🔥"]!!.id
        val alexSkullId = mapA["Alex 💀"]!!.id
        assertTrue(alexFireId.startsWith("chat_alex_"))
        assertTrue(alexSkullId.startsWith("chat_alex_"))
        assertNotEquals(alexFireId, alexSkullId)
        assertEquals(alexFireId, mapB["Alex 🔥"]!!.id)
        assertEquals(alexSkullId, mapB["Alex 💀"]!!.id)
    }

    @Test
    fun parsesSelectTypeComposerAndClearResultsSafely() {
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
            JSONObject.quote("""{"cleared":false,"remaining":"🔥","placeholderVisible":true}""")
        )
        assertFalse(clearedDetail.cleared)
        assertEquals("🔥", clearedDetail.remaining)
        assertTrue(clearedDetail.placeholderVisible)

        // Fail-closed composer presence check
        val presentOk = DomScriptParser.parseComposerTextResult(
            JSONObject.quote("""{"present":true,"placeholderVisible":false,"text":"🔥","detail":"ok:len=2"}""")
        )
        assertTrue(presentOk.present)
        assertFalse(presentOk.placeholderVisible)
        assertEquals("🔥", presentOk.text)

        val presentPlaceholder = DomScriptParser.parseComposerTextResult(
            JSONObject.quote("""{"present":false,"placeholderVisible":true,"text":"🔥","detail":"placeholder-visible:len=2"}""")
        )
        assertFalse(presentPlaceholder.present)
        assertTrue(presentPlaceholder.placeholderVisible)

        assertFalse(DomScriptParser.parseComposerTextResult("null").present)
        assertFalse(DomScriptParser.parseComposerTextResult("").present)
        assertFalse(DomScriptParser.parseComposerTextResult("not-json").present)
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
        assertTrue(TikTokDomScripts.SCRIPT_TRIGGER_SEND.contains("ok: false, detail: \"already-cleared\""))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("chat-room-header"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("dm-new-chat-nickname"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("chat-uniqueid"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("dm-new-chatbox"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("isInsideMessageList"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("isSiteTopNav"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("querySelectorAll"))
        assertTrue(TikTokDomScripts.SCRIPT_GET_ACTIVE_CHAT_HEADER.contains("leftList"))

        // A-C4: SCRIPT_CHECK_LOGIN_STATE must NOT use generic DivItemContainer and must check login modals
        assertFalse(TikTokDomScripts.SCRIPT_CHECK_LOGIN_STATE.contains("DivItemContainer"))
        assertTrue(TikTokDomScripts.SCRIPT_CHECK_LOGIN_STATE.contains("login-modal"))

        val checkTextScript = TikTokDomScripts.scriptCheckComposerHasText("Daily check-in 👋")
        assertTrue(checkTextScript.contains(JSONObject.quote("Daily check-in 👋")))
        assertTrue(checkTextScript.contains("getComputedStyle"))
        assertTrue(checkTextScript.contains("\\u00A0"))
        assertTrue(checkTextScript.contains("hasNormalizedText && !placeholderVisible"))

        val verifyScript = TikTokDomScripts.scriptVerifyInputCleared("🔥")
        assertTrue(verifyScript.contains(JSONObject.quote("🔥")))
        assertTrue(verifyScript.contains("isPlaceholderVisiblyRendered"))
        assertTrue(verifyScript.contains("!hasExpectedText"))
        assertTrue(TikTokDomScripts.SCRIPT_VERIFY_INPUT_CLEARED.contains("isPlaceholderVisiblyRendered"))

        // A-C2: Exact matching only by default; no arbitrary indexOf(targetName) substring match
        val selectScript = TikTokDomScripts.scriptSelectConversation("id\"1", "Alice's Chat")
        assertTrue(selectScript.contains(JSONObject.quote("id\"1")))
        assertTrue(selectScript.contains(JSONObject.quote("Alice's Chat")))
        assertTrue(selectScript.contains("txt === targetName"))
        assertFalse(selectScript.contains("indexOf(targetName)"))
        assertTrue(selectScript.contains("allowTruncated = false"))
        assertTrue(selectScript.contains("collectConversationItems"))
        assertFalse(selectScript.contains("fields.rawText"))

        val selectTruncScript = TikTokDomScripts.scriptSelectConversation("id1", "Alexander", allowTruncatedPrefix = true)
        assertTrue(selectTruncScript.contains("allowTruncated = true"))
        assertTrue(selectTruncScript.contains("matchesTruncatedPrefix"))

        assertTrue(TikTokDomScripts.SCRIPT_SCRAPE_CONVERSATIONS.contains("collectConversationItems"))
        val scrollScript = TikTokDomScripts.scriptScrollConversationList(400)
        assertTrue(scrollScript.contains("new Event('scroll'"))
        assertTrue(scrollScript.contains("behavior: 'instant'"))
    }

    @Test
    fun parsesAndMatchesActiveChatHeaderSafely() {
        val header = DomScriptParser.parseActiveHeaderResult(
            JSONObject.quote("""{"found":true,"name":"Sillaphat","rawText":"Sillaphat\n@sillaphat"}""")
        )
        assertTrue(header.found)
        assertEquals("Sillaphat", header.name)
        assertEquals("sillaphat", header.handle)
        assertTrue(DomScriptParser.doesHeaderMatchTarget(header, "Sillaphat"))
        assertTrue(DomScriptParser.doesHeaderMatchTarget(header, "sillaphat"))
        assertTrue(DomScriptParser.doesHeaderMatchTarget(header, "  Sillaphat\u00A0 "))
        // Handle-based fallback match when display nickname changed ("Sillaphat" -> "Silla 🎄")
        val renamedHeader = DomScriptParser.ActiveHeaderResult(
            found = true,
            name = "Silla 🎄",
            rawText = "Silla 🎄\n@sillaphat",
            handle = "sillaphat"
        )
        assertTrue(DomScriptParser.doesHeaderMatchTarget(renamedHeader, "Sillaphat", targetHandle = "sillaphat"))
        assertFalse(DomScriptParser.doesHeaderMatchTarget(renamedHeader, "Sillaphat", targetHandle = "other_user"))
        assertFalse(DomScriptParser.doesHeaderMatchTarget(renamedHeader, "Sillaphat", targetHandle = null))
        assertFalse(DomScriptParser.doesHeaderMatchTarget(header, "Alice"))
        val unavailableHeader = DomScriptParser.parseActiveHeaderResult(
            JSONObject.quote("""{"found":false,"name":"","rawText":"","handle":"","diag":"no-editor"}""")
        )
        assertFalse(unavailableHeader.found)
        assertEquals("no-editor", unavailableHeader.diag)
        assertFalse(DomScriptParser.doesHeaderMatchTarget(DomScriptParser.parseActiveHeaderResult("null"), "Sillaphat"))
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Messages", rawText = "Messages"),
                "Alice"
            )
        )

        // A-C2: Reject arbitrary substring, reverse-substring, and subtitle/@handle matches
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Alexander", rawText = "Alexander\n@alex"),
                "Alex"
            )
        )
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Alex & Sam", rawText = "Alex & Sam"),
                "Alex"
            )
        )
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Al", rawText = "Al"),
                "Alice"
            )
        )
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "🔥", rawText = "🔥"),
                "Alex 🔥"
            )
        )
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Bob", rawText = "Bob\n@alex"),
                "Alex"
            )
        )

        // A-C2: Allow explicit truncation prefix ('...' or '…') with >= 4 stripped chars
        assertTrue(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Alexander...", rawText = "Alexander..."),
                "Alexander The Great"
            )
        )
        assertTrue(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Alexander The Great", rawText = "Alexander The Great"),
                "Alexander…"
            )
        )
        assertFalse(
            DomScriptParser.doesHeaderMatchTarget(
                DomScriptParser.ActiveHeaderResult(found = true, name = "Ale...", rawText = "Ale..."),
                "Alexander"
            )
        )

        // A-C3: Message snapshot & bubble script checks (including untaggedCount for virtualized chats)
        assertEquals(3, DomScriptParser.parseMessageCount(JSONObject.quote("""{"count":3,"totalNodes":42,"untaggedCount":1}""")))
        val snap = DomScriptParser.parseMessageSnapshot(JSONObject.quote("""{"count":3,"totalNodes":42,"untaggedCount":1}"""))
        assertEquals(3, snap.count)
        assertEquals(42, snap.totalNodes)
        assertEquals(1, snap.untaggedCount)
        assertEquals(-1, DomScriptParser.parseMessageCount("null"))
        assertEquals(-1, DomScriptParser.parseMessageSnapshot("null").totalNodes)
        assertEquals(0, DomScriptParser.parseMessageSnapshot("null").untaggedCount)

        val rowInspect = DomScriptParser.parseConversationRowInspection(
            JSONObject.quote("""{"found":true,"index":0,"name":"PurinS.","preview":"You: 🔥","handle":"@PurinS"}""")
        )
        assertTrue(rowInspect.found)
        assertEquals(0, rowInspect.index)
        assertEquals("You: 🔥", rowInspect.preview)
        assertEquals("purins", rowInspect.handle)

        val netState = DomScriptParser.parseNetworkFlightState(
            JSONObject.quote("""{"installed":true,"inFlight":1,"completedPosts":2,"lastStatus":200}""")
        )
        assertTrue(netState.installed)
        assertEquals(1, netState.inFlight)
        assertEquals(2, netState.completedPosts)
        assertEquals(200, netState.lastStatus)

        assertTrue(TikTokDomScripts.SCRIPT_INSTALL_NETWORK_OBSERVER.contains("__tsbNet"))
        assertTrue(TikTokDomScripts.SCRIPT_DETECT_SELF_HANDLE.contains("header a[href*='/@']"))
        assertEquals("gaykning", DomScriptParser.parseSelfHandle(JSONObject.quote("""{"handle":"@GayKning"}""")))
        assertEquals(null, DomScriptParser.parseSelfHandle(JSONObject.quote("""{"handle":""}""")))
        assertTrue(TikTokDomScripts.scriptInspectConversationRow("u1", "PurinS.", "purins").contains("collectConversationItems"))
        assertTrue(TikTokDomScripts.scriptCountChatMessageMatches("🔥", markExisting = true).contains("data-tsb-pre"))

        // A-H3: Split paste / execCommand / beforeinput scripts
        assertTrue(TikTokDomScripts.scriptInsertViaPaste("🔥").contains("ClipboardEvent('paste'"))
        assertTrue(TikTokDomScripts.scriptInsertViaPaste("🔥").contains("readEditorText(box).length > 0"))
        assertFalse(TikTokDomScripts.scriptInsertViaPaste("🔥").contains("execCommand('insertText'"))
        assertTrue(TikTokDomScripts.scriptInsertViaExecCommand("🔥").contains("execCommand('insertText'"))
        assertFalse(TikTokDomScripts.scriptInsertViaExecCommand("🔥").contains("beforeinput"))
        assertTrue(TikTokDomScripts.scriptInsertViaBeforeInput("🔥").contains("beforeinput"))
        assertFalse(TikTokDomScripts.scriptInsertViaBeforeInput("🔥").contains("execCommand('insertText'"))

        val bubbleScript = TikTokDomScripts.scriptCountChatMessageMatches("🔥")
        assertTrue(bubbleScript.contains("composerRoot"))
        assertTrue(bubbleScript.contains("extractNodeTextWithImg"))
        assertTrue(bubbleScript.contains("dm-new-message-list"))
        assertTrue(bubbleScript.contains("DivChatMain"))
        assertTrue(bubbleScript.contains("hasLeftSidebar"))
        assertTrue(bubbleScript.contains("geometryFilter"))
        assertTrue(bubbleScript.contains("count: -1"))
        assertFalse(bubbleScript.contains("var scope = document.body"))
    }

    @Test
    fun parsesSessionCookiesStrictly() {
        assertTrue(SessionStore.parseHasValidSessionCookie("sessionid=abc123def; tt_csrf_token=xyz"))
        assertTrue(SessionStore.parseHasValidSessionCookie("foo=bar; sessionid_ss=tok_999"))
        assertTrue(SessionStore.parseHasValidSessionCookie("sid_tt=abc=def==; path=/"))
        assertTrue(SessionStore.parseHasValidSessionCookie("uid_tt=71234567890"))

        assertFalse(SessionStore.parseHasValidSessionCookie(null))
        assertFalse(SessionStore.parseHasValidSessionCookie(""))
        assertFalse(SessionStore.parseHasValidSessionCookie("sessionid=; foo=bar"))
        assertFalse(SessionStore.parseHasValidSessionCookie("sessionid=   ; sid_tt="))
        assertFalse(SessionStore.parseHasValidSessionCookie("sessionid=deleted; foo=bar"))
        assertFalse(SessionStore.parseHasValidSessionCookie("sessionid=\"deleted\""))
        assertFalse(SessionStore.parseHasValidSessionCookie("sessionid=null"))
        assertFalse(SessionStore.parseHasValidSessionCookie("my_sessionid=abc123; custom_uid_tt=999"))
    }
}
