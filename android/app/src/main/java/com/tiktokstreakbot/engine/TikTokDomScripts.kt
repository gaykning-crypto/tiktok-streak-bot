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
            var el = document.querySelector("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], [data-e2e='chat-list-item'], [data-e2e*='conversation-item'], div[class*='DivItemWrapper'], div[class*='DivItemContainer'], div[class*='DivChatItem'], div[class*='DivConversationItem'], li[class*='ChatItem']");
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

    private const val JS_FIND_SCROLL_CONTAINER_FN = """
        var CHAT_ITEM_SEL = "[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], [data-e2e='chat-list-item'], [data-e2e*='conversation-item'], div[class*='DivItemWrapper'], div[class*='DivItemContainer'], div[class*='DivChatItem'], div[class*='DivConversationItem'], li[class*='ChatItem']";
        function findConversationScrollList() {
            var explicit = document.querySelector("[data-e2e='dm-new-conversation-list']") ||
                           document.querySelector("[data-e2e='chat-list']") ||
                           document.querySelector("div[class*='DivChatList']") ||
                           document.querySelector("div[class*='DivConversationList']");
            if (explicit && explicit.scrollHeight > explicit.clientHeight + 4) {
                return explicit;
            }
            var firstItem = document.querySelector(CHAT_ITEM_SEL);
            var cur = firstItem ? firstItem.parentElement : null;
            while (cur && cur !== document.body && cur !== document.documentElement) {
                var style = window.getComputedStyle ? window.getComputedStyle(cur) : null;
                var overflowY = style ? (style.overflowY || '') : '';
                if ((cur.scrollHeight > cur.clientHeight + 8) &&
                    (overflowY === 'auto' || overflowY === 'scroll' || overflowY === 'overlay' || cur.scrollTop > 0)) {
                    return cur;
                }
                cur = cur.parentElement;
            }
            return explicit || (firstItem ? firstItem.parentElement : null);
        }
    """

    private const val JS_CONVERSATION_HELPERS_FN = """
        $JS_FIND_SCROLL_CONTAINER_FN
        var NICK_SELECTORS = [
            "[data-e2e='dm-new-conversation-nickname'] [class*='SpanNicknameText']",
            "[data-e2e='dm-new-conversation-nickname']",
            "[data-e2e='chat-item-name']",
            "[data-e2e*='nickname']",
            "[class*='SpanNicknameText']",
            "[class*='PInfoNickname']",
            "[class*='Nickname']",
            "[class*='UserName']"
        ];
        var PREVIEW_SELECTORS = [
            "[data-e2e='conversation-extract']",
            "[class*='SpanInfoExtract']",
            "[class*='InfoExtract']",
            "[class*='MessageExtract']",
            "[class*='LastMessage']",
            "[class*='PInfoMessage']"
        ];
        function isMetaLine(line) {
            if (!line) return true;
            var l = line.trim();
            if (!l) return true;
            if (/^\d+\+?$/.test(l)) return true;
            if (/^(\d{1,2}:\d{2}(\s?[AP]M)?|\d+[smhdw]|just now|yesterday|today|mon|tue|wed|thu|fri|sat|sun|\d{1,2}[\/-]\d{1,2}([\/-]\d{2,4})?)$/i.test(l)) return true;
            if (l === '·' || l === '•' || l === '...') return true;
            return false;
        }
        function isInsideNav(el) {
            return !!(el && el.closest && el.closest('header, nav'));
        }
        function collectConversationItems() {
            var rawNodes = Array.prototype.slice.call(document.querySelectorAll(CHAT_ITEM_SEL));
            var sized = [];
            for (var i = 0; i < rawNodes.length; i++) {
                var node = rawNodes[i];
                if (isInsideNav(node)) continue;
                var txt = (node.innerText || node.textContent || '').trim();
                if (!txt) continue;
                var r = node.getBoundingClientRect ? node.getBoundingClientRect() : null;
                if (r && (r.width > 0 || r.height > 0)) {
                    if (r.height < 24 || r.height > 240 || r.width < 80) continue;
                }
                sized.push(node);
            }

            var nonMulti = [];
            for (var a = 0; a < sized.length; a++) {
                var outer = sized[a];
                var innerChildren = [];
                for (var b = 0; b < sized.length; b++) {
                    if (a !== b && outer.contains(sized[b])) {
                        innerChildren.push(sized[b]);
                    }
                }
                var hasSiblingPair = false;
                for (var x = 0; x < innerChildren.length && !hasSiblingPair; x++) {
                    for (var y = x + 1; y < innerChildren.length; y++) {
                        if (!innerChildren[x].contains(innerChildren[y]) && !innerChildren[y].contains(innerChildren[x])) {
                            hasSiblingPair = true;
                            break;
                        }
                    }
                }
                if (!hasSiblingPair) nonMulti.push(outer);
            }

            var items = [];
            for (var k = 0; k < nonMulti.length; k++) {
                var cand = nonMulti[k];
                var hasAncestor = false;
                for (var m = 0; m < nonMulti.length; m++) {
                    if (k !== m && nonMulti[m].contains(cand)) {
                        hasAncestor = true;
                        break;
                    }
                }
                if (!hasAncestor) items.push(cand);
            }

            var containers = [];
            if (items.length > 0) {
                var p = items[0].parentElement;
                for (var depth = 0; depth < 2 && p && p !== document.body && p !== document.documentElement; depth++) {
                    if (!isInsideNav(p) && p.children && p.children.length >= 2) {
                        containers.push(p);
                        break;
                    }
                    p = p.parentElement;
                }
            }
            var scrollList = findConversationScrollList();
            if (scrollList && containers.indexOf(scrollList) === -1 && !isInsideNav(scrollList)) {
                containers.push(scrollList);
            }

            for (var ci = 0; ci < containers.length; ci++) {
                var children = containers[ci].children || [];
                for (var chIdx = 0; chIdx < children.length; chIdx++) {
                    var ch = children[chIdx];
                    if (isInsideNav(ch)) continue;
                    var overlaps = false;
                    for (var ex = 0; ex < items.length; ex++) {
                        if (items[ex] === ch || items[ex].contains(ch) || ch.contains(items[ex])) {
                            overlaps = true;
                            break;
                        }
                    }
                    if (overlaps) continue;
                    var chRect = ch.getBoundingClientRect ? ch.getBoundingClientRect() : null;
                    if (chRect && (chRect.width > 0 || chRect.height > 0)) {
                        if (chRect.height < 36 || chRect.height > 180 || chRect.width < 120) continue;
                    }
                    var chText = (ch.innerText || ch.textContent || '').trim();
                    if (!chText) continue;
                    var hasAvatar = !!ch.querySelector("img, svg, [class*='Avatar'], [class*='avatar']");
                    var chLines = chText.split(/\r?\n/).map(function(s) { return s.trim(); }).filter(function(s) { return !isMetaLine(s); });
                    if (hasAvatar || chLines.length >= 2) {
                        items.push(ch);
                    }
                }
            }

            items.sort(function(elA, elB) {
                var rA = elA.getBoundingClientRect ? elA.getBoundingClientRect().top : 0;
                var rB = elB.getBoundingClientRect ? elB.getBoundingClientRect().top : 0;
                return rA - rB;
            });
            return items;
        }
        function firstSelectorMatch(root, selectors, skipEl) {
            for (var s = 0; s < selectors.length; s++) {
                var el = root.querySelector(selectors[s]);
                if (!el || el === skipEl) continue;
                var raw = (el.textContent || el.innerText || '').trim();
                if (!raw) continue;
                var parts = raw.split(/\r?\n/).map(function(v) { return v.trim(); }).filter(function(v) { return !isMetaLine(v); });
                var clean = parts.length > 0 ? parts[0] : raw.split(/\r?\n/)[0].trim();
                if (clean) return { el: el, text: clean };
            }
            return { el: null, text: '' };
        }
        function extractRowFields(item) {
            var nickMatch = firstSelectorMatch(item, NICK_SELECTORS, null);
            var name = nickMatch.text;
            var prevMatch = firstSelectorMatch(item, PREVIEW_SELECTORS, nickMatch.el);
            var preview = prevMatch.text;
            var rawText = (item.innerText || item.textContent || '').trim();
            var lines = rawText.split(/\r?\n/).map(function(s) { return s.trim(); }).filter(function(s) { return !isMetaLine(s); });
            if (!name && lines.length > 0) {
                for (var li = 0; li < lines.length; li++) {
                    if (lines[li] !== preview) {
                        name = lines[li];
                        break;
                    }
                }
            }
            if (!preview && lines.length > 1) {
                for (var pi = 0; pi < lines.length; pi++) {
                    if (lines[pi] !== name) {
                        preview = lines[pi];
                        break;
                    }
                }
            }
            var convId = item.getAttribute('data-conv-id') || '';
            if (!convId && item.closest) {
                var closestIdEl = item.closest('[data-conv-id]');
                if (closestIdEl) convId = closestIdEl.getAttribute('data-conv-id') || '';
            }
            if (!convId) {
                var nestedIdEl = item.querySelector('[data-conv-id]');
                if (nestedIdEl) convId = nestedIdEl.getAttribute('data-conv-id') || '';
            }
            return { id: convId, name: name, preview: preview, rawText: rawText };
        }
    """

    val SCRIPT_SCRAPE_CONVERSATIONS = """
        (function() {
            $JS_CONVERSATION_HELPERS_FN
            var items = collectConversationItems();
            var out = [];
            for (var i = 0; i < items.length; i++) {
                out.push(extractRowFields(items[i]));
            }
            return JSON.stringify(out);
        })();
    """.trimIndent()

    fun scriptScrollConversationList(stepPx: Int = 350): String = """
        (function() {
            $JS_FIND_SCROLL_CONTAINER_FN
            var list = findConversationScrollList();
            if (list) {
                var before = list.scrollTop;
                list.scrollTop = before + $stepPx;
                try { list.dispatchEvent(new Event('scroll', { bubbles: true })); } catch (e) {}
                var after = list.scrollTop;
                var maxScroll = Math.max(0, list.scrollHeight - list.clientHeight);
                var atEnd = (after <= before + 2) || (after >= maxScroll - 4);
                return JSON.stringify({ scrolled: after > before, scrollTop: after, maxScroll: maxScroll, atEnd: atEnd });
            } else {
                var beforeY = window.scrollY || 0;
                window.scrollBy(0, $stepPx);
                var afterY = window.scrollY || 0;
                return JSON.stringify({ scrolled: afterY > beforeY, scrollTop: afterY, maxScroll: 0, atEnd: afterY <= beforeY + 2 });
            }
        })();
    """.trimIndent()

    fun scriptResetConversationScroll(): String = """
        (function() {
            $JS_FIND_SCROLL_CONTAINER_FN
            var list = findConversationScrollList();
            if (list) {
                list.scrollTop = 0;
                try { list.dispatchEvent(new Event('scroll', { bubbles: true })); } catch (e) {}
            }
            return JSON.stringify({ reset: true });
        })();
    """.trimIndent()

    fun scriptSelectConversation(userId: String, name: String): String {
        val quotedId = JSONObject.quote(userId)
        val quotedName = JSONObject.quote(name)
        return """
            (function() {
                $JS_CONVERSATION_HELPERS_FN
                var uid = $quotedId;
                var targetName = $quotedName;
                var targetLower = (targetName || '').trim().toLowerCase();

                function pickClickTarget(row) {
                    if (!row) return null;
                    var inner = row.querySelector("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], [data-e2e='chat-list-item']");
                    if (inner) return inner;
                    var nick = firstSelectorMatch(row, NICK_SELECTORS, null).el;
                    return nick || row;
                }

                function clickIfVisible(el) {
                    if (!el) return false;
                    var r = el.getBoundingClientRect();
                    if (r.width <= 0 || r.height <= 0) return false;
                    el.scrollIntoView({ block: 'center' });
                    var target = pickClickTarget(el);
                    try {
                        target.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
                    } catch (e) {
                        target.click();
                    }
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

                if (targetLower) {
                    var items = collectConversationItems();
                    var extracted = [];
                    for (var e = 0; e < items.length; e++) {
                        extracted.push({ el: items[e], fields: extractRowFields(items[e]) });
                    }
                    for (var i = 0; i < extracted.length; i++) {
                        var txt = (extracted[i].fields.name || '').trim();
                        if (txt && txt === targetName && clickIfVisible(extracted[i].el)) {
                            return JSON.stringify({ found: true });
                        }
                    }
                    for (var ci = 0; ci < extracted.length; ci++) {
                        var txtCi = (extracted[ci].fields.name || '').trim().toLowerCase();
                        if (txtCi && txtCi === targetLower && clickIfVisible(extracted[ci].el)) {
                            return JSON.stringify({ found: true });
                        }
                    }
                    for (var s = 0; s < extracted.length; s++) {
                        var txtSub = (extracted[s].fields.name || '').trim();
                        if (txtSub && txtSub.indexOf(targetName) !== -1 && clickIfVisible(extracted[s].el)) {
                            return JSON.stringify({ found: true });
                        }
                    }
                }
                return JSON.stringify({ found: false });
            })();
        """.trimIndent()
    }

    val SCRIPT_GET_ACTIVE_CHAT_HEADER = """
        (function() {
            var headerSels = [
                "[data-e2e='chat-room-header'] [data-e2e*='nickname']",
                "[data-e2e='chat-room-header'] [class*='Nickname']",
                "[data-e2e='chat-room-header'] a[href*='@']",
                "[data-e2e='dm-chat-header'] [class*='Nickname']",
                "[class*='DivChatHeader'] [class*='PHeaderNickname']",
                "[class*='DivChatHeader'] [class*='SpanHeaderNickname']",
                "[class*='DivChatHeader'] [class*='Nickname']",
                "[class*='ChatHeader'] [class*='Nickname']",
                "[class*='ChatHeader'] a[href*='@']",
                "[class*='PHeaderNickname']",
                "[class*='SpanHeaderNickname']",
                "[data-e2e='chat-room-header']",
                "[data-e2e='dm-chat-header']",
                "[class*='DivChatHeader']"
            ];
            for (var i = 0; i < headerSels.length; i++) {
                var el = document.querySelector(headerSels[i]);
                if (!el) continue;
                var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                if (r && (r.width <= 0 || r.height <= 0)) continue;
                var raw = (el.innerText || el.textContent || '').trim();
                if (!raw) continue;
                var lines = raw.split(/\r?\n/).map(function(v) { return v.trim(); }).filter(function(v) { return v.length > 0; });
                var name = lines.length > 0 ? lines[0] : raw;
                return JSON.stringify({ found: true, name: name, rawText: raw.slice(0, 120) });
            }
            return JSON.stringify({ found: false, name: '', rawText: '' });
        })();
    """.trimIndent()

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
     * Fires STRICTLY ONE send trigger — clicks TikTok's visible Send button ONCE and returns
     * immediately, or falls back to a single Enter keydown ONLY when no Send button is found.
     * Never fires both synchronously so React 18 cannot submit duplicate messages.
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

            var sendSel = "[data-e2e='message-send'], svg[data-e2e='message-send'], [data-e2e='dm-new-send-button'], [data-e2e='message-send-button'], [data-e2e='dm-send-btn'], [class*='StyledSendButton'], [class*='SendButton'], button[aria-label*='Send']";
            var sendBtn = document.querySelector(sendSel);
            if (!sendBtn) {
                var editorRoot = document.querySelector("div[data-e2e='dm-new-input-editor']") || box.parentElement;
                var container = editorRoot ? (editorRoot.parentElement || editorRoot) : null;
                if (container) {
                    sendBtn = container.querySelector("svg[data-e2e], [class*='Send'], button[type='submit']");
                }
            }

            if (sendBtn) {
                var r = sendBtn.getBoundingClientRect();
                if (r.width > 0 && r.height > 0) {
                    var btnTag = (sendBtn.tagName || 'EL') + "(" + (sendBtn.getAttribute('data-e2e') || sendBtn.getAttribute('class') || '').slice(0, 24) + ")";
                    try {
                        sendBtn.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
                    } catch (e) {
                        if (sendBtn.click) sendBtn.click();
                    }
                    return JSON.stringify({ ok: true, detail: "btn:" + btnTag });
                }
            }

            // Fallback ONLY when no visible Send button was found: dispatch single Enter keydown
            box.focus();
            var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, charCode: 13, bubbles: true, cancelable: true };
            box.dispatchEvent(new KeyboardEvent('keydown', opts));
            return JSON.stringify({ ok: true, detail: "enter-only" });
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
