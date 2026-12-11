package com.tiktokstreakbot.engine

import org.json.JSONObject

object TikTokDomScripts {
    const val TIKTOK_MESSAGES_URL = "https://www.tiktok.com/messages"
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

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

    fun scriptTypeAndSend(message: String): String {
        val quotedMsg = JSONObject.quote(message)
        return """
            (function() {
                var msg = $quotedMsg;
                var box = document.querySelector("div[data-e2e='dm-new-input-editor'] div[contenteditable='true']") ||
                          document.querySelector("div[data-e2e='chat-input'] div[contenteditable='true']") ||
                          document.querySelector("div[data-e2e='chat-input']") ||
                          document.querySelector("div[contenteditable='true']");
                if (!box) {
                    return JSON.stringify({ ok: false, detail: "input-not-found" });
                }
                box.focus();
                try {
                    var range = document.createRange();
                    range.selectNodeContents(box);
                    var sel = window.getSelection();
                    sel.removeAllRanges();
                    sel.addRange(range);
                    document.execCommand('delete', false, null);
                } catch (e) {}

                var inserted = false;
                try {
                    inserted = document.execCommand('insertText', false, msg);
                } catch (e) {}

                var currentText = (box.innerText || box.textContent || '').trim();
                if (!inserted || currentText.length === 0) {
                    try {
                        var bi = new InputEvent('beforeinput', {
                            inputType: 'insertText',
                            data: msg,
                            bubbles: true,
                            cancelable: true
                        });
                        box.dispatchEvent(bi);
                    } catch (e) {}
                    if ((box.innerText || box.textContent || '').trim().length === 0) {
                        box.textContent = msg;
                    }
                    try {
                        var inp = new InputEvent('input', {
                            inputType: 'insertText',
                            data: msg,
                            bubbles: true
                        });
                        box.dispatchEvent(inp);
                    } catch (e) {}
                }

                var enterDown = new KeyboardEvent('keydown', {
                    key: 'Enter',
                    code: 'Enter',
                    keyCode: 13,
                    which: 13,
                    bubbles: true,
                    cancelable: true
                });
                box.dispatchEvent(enterDown);
                var enterUp = new KeyboardEvent('keyup', {
                    key: 'Enter',
                    code: 'Enter',
                    keyCode: 13,
                    which: 13,
                    bubbles: true
                });
                box.dispatchEvent(enterUp);

                var sendBtn = document.querySelector("[data-e2e='dm-new-send-button'], [data-e2e='message-send-button'], button[aria-label*='Send']");
                var clickedBtn = false;
                if (sendBtn && (box.innerText || box.textContent || '').trim().length > 0) {
                    sendBtn.click();
                    clickedBtn = true;
                }
                return JSON.stringify({ ok: true, detail: clickedBtn ? "enter+button" : "enter" });
            })();
        """.trimIndent()
    }

    val SCRIPT_VERIFY_INPUT_CLEARED = """
        (function() {
            var box = document.querySelector("div[data-e2e='dm-new-input-editor'] div[contenteditable='true']") ||
                      document.querySelector("div[data-e2e='chat-input'] div[contenteditable='true']") ||
                      document.querySelector("div[data-e2e='chat-input']") ||
                      document.querySelector("div[contenteditable='true']");
            if (!box) return JSON.stringify({ cleared: false });
            var txt = (box.innerText || box.textContent || '').replace(/\u200B/g, '').trim();
            return JSON.stringify({ cleared: txt.length === 0 });
        })();
    """.trimIndent()
}
