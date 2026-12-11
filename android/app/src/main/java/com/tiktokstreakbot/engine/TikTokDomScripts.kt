package com.tiktokstreakbot.engine

import org.json.JSONObject

object TikTokDomScripts {
    const val TIKTOK_MESSAGES_URL = "https://www.tiktok.com/messages"
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private const val JS_FIND_EDITOR_FN = """
        function findEditorBox() {
            return document.querySelector("div[data-e2e='dm-new-input-editor'] div[contenteditable='true']") ||
                   document.querySelector("div[data-e2e='chat-input'] div[contenteditable='true']") ||
                   document.querySelector("div[contenteditable='true'][role='textbox']") ||
                   document.querySelector("div[contenteditable='true']") ||
                   document.querySelector("div[data-e2e='chat-input']");
        }
        function readEditorText(box) {
            if (!box) return '';
            var dataNodes = box.querySelectorAll("[data-text='true']");
            if (dataNodes && dataNodes.length > 0) {
                var acc = '';
                for (var i = 0; i < dataNodes.length; i++) {
                    acc += (dataNodes[i].textContent || '');
                }
                return acc.replace(/[\u200B\uFEFF]/g, '').trim();
            }
            return (box.innerText || box.textContent || '').replace(/[\u200B\uFEFF]/g, '').trim();
        }
    """

    val SCRIPT_CHECK_LOGIN_STATE = """
        (function() {
            var href = (window.location && window.location.href ? window.location.href : '').toLowerCase();
            var onLogin = href.indexOf('login') !== -1;
            var sel = "header a[href*='@'], [data-e2e='profile-icon'], div[data-e2e='chat-item'], [data-e2e='dm-new-conversation-item'], div[class*='DivItemContainer'], [data-e2e='inbox-icon']";
            var el = document.querySelector(sel);
            var visible = false;
            if (el) {
                var r = el.getBoundingClientRect();
                visible = (r.width > 0 && r.height > 0);
            }
            return JSON.stringify({ onLoginPage: onLogin, hasPositiveSignal: !onLogin && visible });
        })();
    """.trimIndent()

    val SCRIPT_HAS_CONVERSATION_LIST = """
        (function() {
            var el = document.querySelector("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']");
            return JSON.stringify({ ready: !!el });
        })();
    """.trimIndent()

    val SCRIPT_HAS_INPUT_EDITOR = """
        (function() {
            $JS_FIND_EDITOR_FN
            var box = findEditorBox();
            if (!box) return JSON.stringify({ ready: false });
            var r = box.getBoundingClientRect();
            return JSON.stringify({ ready: (r.width > 0 && r.height > 0) });
        })();
    """.trimIndent()

    val SCRIPT_SCRAPE_CONVERSATIONS = """
        (function() {
            var items = document.querySelectorAll("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item']");
            var nickSel = "[data-e2e='dm-new-conversation-nickname'] [class*='SpanNicknameText'], [data-e2e='dm-new-conversation-nickname'], [class*='SpanNicknameText'], [class*='PInfoNickname'], [data-e2e='chat-item-name']";
            var previewSel = "[class*='SpanInfoExtract'], [class*='InfoExtract'], [data-e2e='conversation-extract']";
            var out = [];
            for (var i = 0; i < items.length; i++) {
                var item = items[i];
                var nickEl = item.querySelector(nickSel);
                var name = nickEl ? (nickEl.textContent || nickEl.innerText || '').trim() : '';
                var prevEl = item.querySelector(previewSel);
                var preview = (prevEl && prevEl !== nickEl) ? (prevEl.textContent || prevEl.innerText || '').trim() : '';
                var rawText = (item.innerText || item.textContent || '').trim();
                var convId = item.getAttribute('data-conv-id') || '';
                out.push({ id: convId, name: name, preview: preview, rawText: rawText });
            }
            return JSON.stringify(out);
        })();
    """.trimIndent()

    fun scriptScrollConversationList(stepPx: Int = 350): String = """
        (function() {
            var firstItem = document.querySelector("div[class*='DivItemContainer']");
            var list = document.querySelector("[data-e2e='dm-new-conversation-list']") ||
                       document.querySelector("[data-e2e='chat-list']") ||
                       (firstItem ? firstItem.parentElement : null);
            if (list) {
                list.scrollTop += $stepPx;
            } else {
                window.scrollBy(0, $stepPx);
            }
            return JSON.stringify({ scrolled: true });
        })();
    """.trimIndent()

    fun scriptResetConversationScroll(): String = """
        (function() {
            var firstItem = document.querySelector("div[class*='DivItemContainer']");
            var list = document.querySelector("[data-e2e='dm-new-conversation-list']") ||
                       document.querySelector("[data-e2e='chat-list']") ||
                       (firstItem ? firstItem.parentElement : null);
            if (list) list.scrollTop = 0;
            return JSON.stringify({ reset: true });
        })();
    """.trimIndent()

    fun scriptSelectConversation(userId: String, name: String): String {
        val quotedId = JSONObject.quote(userId)
        val quotedName = JSONObject.quote(name)
        return """
            (function() {
                var uid = $quotedId;
                var targetName = $quotedName;
                var itemSel = "[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], div[class*='DivItemContainer']";
                var nickSel = "[data-e2e='dm-new-conversation-nickname'], [class*='SpanNicknameText'], [class*='PInfoNickname'], [data-e2e='chat-item-name']";

                function clickIfVisible(el) {
                    if (!el) return false;
                    var r = el.getBoundingClientRect();
                    if (r.width <= 0 || r.height <= 0) return false;
                    el.scrollIntoView({ block: 'center' });
                    el.click();
                    return true;
                }

                if (uid) {
                    var allByAttr = document.querySelectorAll('[data-conv-id]');
                    for (var k = 0; k < allByAttr.length; k++) {
                        if (allByAttr[k].getAttribute('data-conv-id') === uid && clickIfVisible(allByAttr[k])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                }

                if (targetName) {
                    var items = document.querySelectorAll(itemSel);
                    for (var i = 0; i < items.length; i++) {
                        var nick = items[i].querySelector(nickSel);
                        var txt = nick ? (nick.textContent || nick.innerText || '').trim() : '';
                        if (txt && txt === targetName && clickIfVisible(items[i])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                    for (var s = 0; s < items.length; s++) {
                        var nickSub = items[s].querySelector(nickSel);
                        var txtSub = nickSub ? (nickSub.textContent || nickSub.innerText || '').trim() : '';
                        if (txtSub && txtSub.indexOf(targetName) !== -1 && clickIfVisible(items[s])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                    for (var j = 0; j < items.length; j++) {
                        var raw = (items[j].innerText || items[j].textContent || '').trim();
                        if (raw.indexOf(targetName) !== -1 && clickIfVisible(items[j])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                }
                return JSON.stringify({ found: false });
            })();
        """.trimIndent()
    }

    /**
     * Step 1 of sending: focus composer and insert message via React/Draft.js/Lexical-compatible
     * ClipboardEvent('paste') -> execCommand('insertText') -> InputEvent('beforeinput').
     * Deliberately does NOT press Enter synchronously so React 18 can commit EditorState first.
     */
    fun scriptInsertMessage(message: String): String {
        val quotedMsg = JSONObject.quote(message)
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                var msg = $quotedMsg;
                var box = findEditorBox();
                if (!box) {
                    return JSON.stringify({ ok: false, detail: "input-not-found" });
                }

                function selectAllInBox() {
                    try {
                        box.click();
                        box.focus();
                        var range = document.createRange();
                        range.selectNodeContents(box);
                        var sel = window.getSelection();
                        sel.removeAllRanges();
                        sel.addRange(range);
                    } catch (e) {}
                }

                selectAllInBox();
                try { document.execCommand('delete', false, null); } catch (e) {}

                var method = "none";

                // 1. Primary: synthetic ClipboardEvent('paste') with DataTransfer (updates Draft.js & Lexical state even offscreen)
                try {
                    var dt = new DataTransfer();
                    dt.setData('text/plain', msg);
                    var pasteEvt = new ClipboardEvent('paste', {
                        clipboardData: dt,
                        bubbles: true,
                        cancelable: true
                    });
                    box.dispatchEvent(pasteEvt);
                    if (readEditorText(box).indexOf(msg.trim()) !== -1) {
                        method = "paste";
                    }
                } catch (e) {}

                // 2. Fallback: execCommand('insertText')
                if (method === "none") {
                    try {
                        selectAllInBox();
                        var okExec = document.execCommand('insertText', false, msg);
                        if (okExec && readEditorText(box).indexOf(msg.trim()) !== -1) {
                            method = "execCommand";
                        }
                    } catch (e) {}
                }

                // 3. Fallback: beforeinput + input (still React-friendly without stuffing raw textContent)
                if (method === "none") {
                    try {
                        selectAllInBox();
                        var dt2 = new DataTransfer();
                        dt2.setData('text/plain', msg);
                        var bi = new InputEvent('beforeinput', {
                            inputType: 'insertFromPaste',
                            data: msg,
                            dataTransfer: dt2,
                            bubbles: true,
                            cancelable: true
                        });
                        box.dispatchEvent(bi);
                        if (readEditorText(box).indexOf(msg.trim()) !== -1) {
                            method = "beforeinput";
                        }
                    } catch (e) {}
                }

                var finalTxt = readEditorText(box);
                var hasText = finalTxt.indexOf(msg.trim()) !== -1;
                return JSON.stringify({
                    ok: hasText,
                    detail: method + ":len=" + finalTxt.length
                });
            })();
        """.trimIndent()
    }

    /**
     * Step 2 of sending (invoked after React 18 commits EditorState):
     * Clicks TikTok's Send button (including SVG icon [data-e2e='message-send']) and dispatches Enter.
     */
    val SCRIPT_TRIGGER_SEND = """
        (function() {
            $JS_FIND_EDITOR_FN
            var box = findEditorBox();
            if (!box) {
                return JSON.stringify({ ok: false, detail: "input-not-found" });
            }
            if (readEditorText(box).length === 0) {
                return JSON.stringify({ ok: true, detail: "already-cleared" });
            }

            function fireClick(el) {
                if (!el) return false;
                try {
                    el.dispatchEvent(new MouseEvent('pointerdown', { bubbles: true, cancelable: true, view: window }));
                    el.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true, view: window }));
                    el.dispatchEvent(new MouseEvent('pointerup', { bubbles: true, cancelable: true, view: window }));
                    el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true, view: window }));
                    el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
                    return true;
                } catch (e) {
                    return false;
                }
            }

            var sendSel = "[data-e2e='message-send'], svg[data-e2e='message-send'], [data-e2e='dm-new-send-button'], [data-e2e='message-send-button'], [data-e2e='dm-send-btn'], [class*='StyledSendButton'], [class*='SendButton'], button[aria-label*='Send']";
            var sendBtn = document.querySelector(sendSel);
            if (!sendBtn) {
                var editorRoot = document.querySelector("div[data-e2e='dm-new-input-editor']") || box.parentElement;
                var container = editorRoot ? (editorRoot.parentElement || editorRoot) : null;
                if (container) {
                    sendBtn = container.querySelector("svg[data-e2e], [class*='Send'], button[type='submit']");
                }
            }

            var clicked = false;
            var btnTag = "none";
            if (sendBtn) {
                var r = sendBtn.getBoundingClientRect();
                if (r.width > 0 && r.height > 0) {
                    btnTag = (sendBtn.tagName || 'EL') + "(" + (sendBtn.getAttribute('data-e2e') || sendBtn.getAttribute('class') || '').slice(0, 24) + ")";
                    clicked = fireClick(sendBtn);
                }
            }

            // Also dispatch Enter key sequence on focused composer if text still present
            var sentEnter = false;
            if (readEditorText(box).length > 0) {
                box.focus();
                var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, charCode: 13, bubbles: true, cancelable: true };
                box.dispatchEvent(new KeyboardEvent('keydown', opts));
                box.dispatchEvent(new KeyboardEvent('keypress', opts));
                box.dispatchEvent(new KeyboardEvent('keyup', opts));
                sentEnter = true;
            }

            return JSON.stringify({
                ok: clicked || sentEnter,
                detail: (clicked ? "btn:" + btnTag : "no-btn") + (sentEnter ? "+enter" : "")
            });
        })();
    """.trimIndent()

    /**
     * Step 3: Verify our message actually left the composer (ignoring placeholder text).
     */
    fun scriptVerifyInputCleared(expectedMessage: String = ""): String {
        val quotedExpected = JSONObject.quote(expectedMessage.trim())
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                var expected = $quotedExpected;
                var box = findEditorBox();
                if (!box) return JSON.stringify({ cleared: false, remaining: "no-box" });
                var txt = readEditorText(box);
                var cleared = (txt.length === 0) || (expected.length > 0 && txt.indexOf(expected) === -1);
                return JSON.stringify({ cleared: cleared, remaining: txt.slice(0, 40) });
            })();
        """.trimIndent()
    }

    // Legacy compatibility alias for unit tests referencing static verify script
    val SCRIPT_VERIFY_INPUT_CLEARED: String = scriptVerifyInputCleared("")

    // Legacy compatibility helper for unit tests referencing combined script
    fun scriptTypeAndSend(message: String): String = scriptInsertMessage(message)
}
