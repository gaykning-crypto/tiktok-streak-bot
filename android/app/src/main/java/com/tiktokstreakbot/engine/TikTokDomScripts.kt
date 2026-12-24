package com.tiktokstreakbot.engine

import org.json.JSONObject

object TikTokDomScripts {
    const val TIKTOK_MESSAGES_URL = "https://www.tiktok.com/messages"
    const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private const val JS_VISIBILITY_FN = """
        function isElementVisiblyRendered(el, stopAt) {
            if (!el) return false;
            var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
            if (!r || r.width <= 0 || r.height <= 0) return false;
            if (window.getComputedStyle) {
                var cur = el;
                var hops = 0;
                while (cur && cur !== document.body && cur !== document.documentElement && hops < 6) {
                    var st = window.getComputedStyle(cur);
                    if (st) {
                        if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse') return false;
                        var op = parseFloat(st.opacity);
                        if (!isNaN(op) && op <= 0.05) return false;
                    }
                    if (stopAt && cur === stopAt) break;
                    cur = cur.parentElement;
                    hops++;
                }
            }
            return true;
        }
    """

    private const val JS_FIND_EDITOR_FN = """
        $JS_VISIBILITY_FN
        function findEditorBox() {
            return document.querySelector("div[data-e2e='dm-new-input-editor'] div[contenteditable='true']") ||
                   document.querySelector("div[data-e2e='chat-input'] div[contenteditable='true']") ||
                   document.querySelector("div[contenteditable='true'][role='textbox']") ||
                   document.querySelector("div[contenteditable='true']") ||
                   document.querySelector("div[data-e2e='chat-input']");
        }
        function normalizeText(s) {
            return (s || '')
                .replace(/[\u200B\uFEFF]/g, '')
                .replace(/\u00A0/g, ' ')
                .replace(/\s+/g, ' ')
                .trim();
        }
        function extractNodeTextWithImg(root, skipPlaceholders) {
            if (!root) return '';
            var out = '';
            var walk = function(n) {
                if (!n) return;
                if (n.nodeType === 3) {
                    out += (n.nodeValue || '');
                } else if (n.nodeType === 1) {
                    if (skipPlaceholders && n !== root && n.getAttribute) {
                        var cls = n.getAttribute('class') || '';
                        if (cls.indexOf('DraftEditorPlaceholder') !== -1 || cls.indexOf('Placeholder') !== -1) {
                            return;
                        }
                    }
                    var tag = (n.tagName || '').toUpperCase();
                    if (tag === 'IMG') {
                        var alt = n.getAttribute ? (n.getAttribute('alt') || '') : '';
                        if (alt) out += alt;
                    } else if (tag === 'BR') {
                        out += ' ';
                    } else {
                        var children = n.childNodes || [];
                        for (var i = 0; i < children.length; i++) {
                            walk(children[i]);
                        }
                        if (tag === 'DIV' || tag === 'P' || tag === 'LI') {
                            out += ' ';
                        }
                    }
                }
            };
            walk(root);
            return out;
        }
        function readEditorText(box) {
            if (!box) return '';
            var full = normalizeText(extractNodeTextWithImg(box, true));
            if (full.length > 0) return full;
            var dataNodes = box.querySelectorAll("[data-text='true']");
            if (dataNodes && dataNodes.length > 0) {
                var acc = '';
                for (var i = 0; i < dataNodes.length; i++) {
                    var dn = dataNodes[i];
                    if (dn.tagName && dn.tagName.toUpperCase() === 'BR') continue;
                    acc += extractNodeTextWithImg(dn, true);
                }
                var normData = normalizeText(acc);
                if (normData.length > 0) return normData;
            }
            return normalizeText(box.innerText || box.textContent || '');
        }
        function isPlaceholderVisiblyRendered(box) {
            if (!box) return false;
            var composerRoot = box.closest
                ? (box.closest("[data-e2e='dm-new-input-editor'], [data-e2e='chat-input']") || box.parentElement)
                : box.parentElement;
            if (!composerRoot) return false;
            var phs = composerRoot.querySelectorAll("[class*='DraftEditorPlaceholder'], [class*='Placeholder']");
            for (var i = 0; i < phs.length; i++) {
                var ph = phs[i];
                if (isElementVisiblyRendered(ph, composerRoot) && normalizeText(ph.textContent || '').length > 0) {
                    return true;
                }
            }
            return false;
        }
        function selectAllInEditor(box) {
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
    """

    val SCRIPT_CHECK_LOGIN_STATE = """
        (function() {
            $JS_VISIBILITY_FN
            var href = (window.location && window.location.href ? window.location.href : '').toLowerCase();
            var onLoginUrl = href.indexOf('login') !== -1;

            var modalSels = "[data-e2e='login-modal'], form[action*='login'], [id*='login-modal'], [id*='loginContainer'], [data-e2e='modal-login']";
            var modals = document.querySelectorAll(modalSels);
            var hasLoginModal = false;
            for (var m = 0; m < modals.length; m++) {
                if (isElementVisiblyRendered(modals[m], null)) {
                    hasLoginModal = true;
                    break;
                }
            }

            var onLogin = onLoginUrl || hasLoginModal;
            var sel = "header a[href*='@'], [data-e2e='profile-icon'], div[data-e2e='chat-item'], [data-e2e='dm-new-conversation-item'], [data-e2e='inbox-icon']";
            var nodes = document.querySelectorAll(sel);
            var visible = false;
            for (var i = 0; i < nodes.length; i++) {
                if (isElementVisiblyRendered(nodes[i], null)) {
                    visible = true;
                    break;
                }
            }
            return JSON.stringify({ onLoginPage: onLogin, hasPositiveSignal: !onLogin && visible });
        })();
    """.trimIndent()

    val SCRIPT_DETECT_SELF_HANDLE = """
        (function() {
            var sels = [
                "header a[href*='/@']",
                "a[data-e2e='nav-profile'][href*='/@']",
                "[data-e2e='profile-icon'] a[href*='/@']",
                "nav a[href*='/@']"
            ];
            for (var s = 0; s < sels.length; s++) {
                var links = document.querySelectorAll(sels[s]);
                for (var i = 0; i < links.length; i++) {
                    var href = links[i].getAttribute('href') || '';
                    var m = href.match(/\/@([A-Za-z0-9._-]{2,32})/);
                    if (m && m[1]) {
                        return JSON.stringify({ handle: m[1].toLowerCase() });
                    }
                }
            }
            return JSON.stringify({ handle: '' });
        })();
    """.trimIndent()

    val SCRIPT_HAS_CONVERSATION_LIST = """
        (function() {
            $JS_VISIBILITY_FN
            var modals = document.querySelectorAll("[data-e2e='login-modal'], form[action*='login'], [id*='login-modal']");
            for (var m = 0; m < modals.length; m++) {
                if (isElementVisiblyRendered(modals[m], null)) {
                    return JSON.stringify({ ready: false });
                }
            }
            var nodes = document.querySelectorAll("[data-e2e='dm-new-conversation-item'], [data-e2e='chat-item'], [data-e2e='chat-list-item'], [data-e2e*='conversation-item'], div[class*='DivItemWrapper'], div[class*='DivItemContainer'], div[class*='DivChatItem'], div[class*='DivConversationItem'], li[class*='ChatItem']");
            for (var i = 0; i < nodes.length; i++) {
                var n = nodes[i];
                if (n.closest && n.closest('header, nav')) continue;
                var r = n.getBoundingClientRect ? n.getBoundingClientRect() : null;
                if (r && r.width >= 80 && r.height >= 24 && r.height <= 240 && isElementVisiblyRendered(n, null)) {
                    return JSON.stringify({ ready: true });
                }
            }
            return JSON.stringify({ ready: false });
        })();
    """.trimIndent()

    val SCRIPT_HAS_INPUT_EDITOR = """
        (function() {
            $JS_FIND_EDITOR_FN
            var box = findEditorBox();
            if (!box) return JSON.stringify({ ready: false });
            return JSON.stringify({ ready: isElementVisiblyRendered(box, null) });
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
        function extractHandleFromEl(root) {
            if (!root) return '';
            if (root.querySelectorAll) {
                var links = root.querySelectorAll("a[href*='/@']");
                for (var i = 0; i < links.length; i++) {
                    var href = links[i].getAttribute('href') || '';
                    var m = href.match(/\/@([A-Za-z0-9._-]{2,32})/);
                    if (m && m[1]) return m[1].toLowerCase();
                }
            }
            if (root.getAttribute) {
                var selfHref = root.getAttribute('href') || '';
                var sm = selfHref.match(/\/@([A-Za-z0-9._-]{2,32})/);
                if (sm && sm[1]) return sm[1].toLowerCase();
            }
            return '';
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
            var handle = extractHandleFromEl(item);
            return { id: convId, name: name, preview: preview, rawText: rawText, handle: handle };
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
                var targetTop = before + $stepPx;
                try {
                    if (list.scrollTo) {
                        list.scrollTo({ top: targetTop, behavior: 'instant' });
                    } else {
                        list.scrollTop = targetTop;
                    }
                } catch (e) {
                    list.scrollTop = targetTop;
                }
                try { list.dispatchEvent(new Event('scroll', { bubbles: true })); } catch (e) {}
                var after = list.scrollTop;
                var maxScroll = Math.max(0, list.scrollHeight - list.clientHeight);
                var atEnd = (after <= before + 2) || (after >= maxScroll - 4);
                return JSON.stringify({ scrolled: after > before, scrollTop: after, maxScroll: maxScroll, atEnd: atEnd });
            } else {
                var beforeY = window.scrollY || 0;
                try {
                    window.scrollTo({ top: beforeY + $stepPx, behavior: 'instant' });
                } catch (e) {
                    window.scrollBy(0, $stepPx);
                }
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
                try {
                    if (list.scrollTo) {
                        list.scrollTo({ top: 0, behavior: 'instant' });
                    } else {
                        list.scrollTop = 0;
                    }
                } catch (e) {
                    list.scrollTop = 0;
                }
                try { list.dispatchEvent(new Event('scroll', { bubbles: true })); } catch (e) {}
            }
            return JSON.stringify({ reset: true });
        })();
    """.trimIndent()

    fun scriptSelectConversation(
        userId: String,
        name: String,
        allowTruncatedPrefix: Boolean = false,
        handle: String = ""
    ): String {
        val quotedId = JSONObject.quote(userId)
        val quotedName = JSONObject.quote(name)
        val quotedHandle = JSONObject.quote(handle.trim().removePrefix("@").lowercase())
        val allowTruncJs = if (allowTruncatedPrefix) "true" else "false"
        return """
            (function() {
                $JS_CONVERSATION_HELPERS_FN
                function normName(s) {
                    return (s || '').replace(/[\u200B\uFEFF]/g, '').replace(/\u00A0/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase();
                }

                var uid = $quotedId;
                var targetName = ($quotedName || '').trim();
                var targetLower = normName(targetName);
                var targetHandle = ($quotedHandle || '').trim();
                var allowTruncated = $allowTruncJs;

                function extractTruncPrefix(s) {
                    if (!s) return '';
                    var stripped = '';
                    if (s.slice(-3) === '...') {
                        stripped = s.slice(0, -3);
                    } else if (s.slice(-1) === '\u2026') {
                        stripped = s.slice(0, -1);
                    } else {
                        return '';
                    }
                    stripped = stripped.replace(/[\.\u2026\s]+$/, '').trim();
                    return stripped.length >= 4 ? stripped : '';
                }

                function matchesTruncatedPrefix(rowLower, tgtLower) {
                    var rowPrefix = extractTruncPrefix(rowLower);
                    if (rowPrefix && tgtLower.indexOf(rowPrefix) === 0) return true;
                    var tgtPrefix = extractTruncPrefix(tgtLower);
                    if (tgtPrefix && rowLower.indexOf(tgtPrefix) === 0) return true;
                    return false;
                }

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
                        if (!isInsideNav(allByAttr[k]) && allByAttr[k].getAttribute('data-conv-id') === uid && clickIfVisible(allByAttr[k])) {
                            return JSON.stringify({ found: true });
                        }
                    }
                }

                if (targetLower || targetHandle) {
                    var items = collectConversationItems();
                    var extracted = [];
                    for (var e = 0; e < items.length; e++) {
                        extracted.push({ el: items[e], fields: extractRowFields(items[e]) });
                    }
                    if (targetName) {
                        for (var i = 0; i < extracted.length; i++) {
                            var txt = (extracted[i].fields.name || '').trim();
                            if (txt && txt === targetName && clickIfVisible(extracted[i].el)) {
                                return JSON.stringify({ found: true });
                            }
                        }
                    }
                    if (targetLower) {
                        for (var ci = 0; ci < extracted.length; ci++) {
                            var txtCi = normName(extracted[ci].fields.name);
                            if (txtCi && txtCi === targetLower && clickIfVisible(extracted[ci].el)) {
                                return JSON.stringify({ found: true });
                            }
                        }
                    }
                    if (targetHandle) {
                        for (var hi = 0; hi < extracted.length; hi++) {
                            var rowHandle = (extracted[hi].fields.handle || '').trim().toLowerCase();
                            if (rowHandle && rowHandle === targetHandle && clickIfVisible(extracted[hi].el)) {
                                return JSON.stringify({ found: true });
                            }
                        }
                    }
                    if (allowTruncated && targetLower) {
                        for (var tr = 0; tr < extracted.length; tr++) {
                            var txtTr = normName(extracted[tr].fields.name);
                            if (txtTr && matchesTruncatedPrefix(txtTr, targetLower) && clickIfVisible(extracted[tr].el)) {
                                return JSON.stringify({ found: true });
                            }
                        }
                    }
                }
                return JSON.stringify({ found: false });
            })();
        """.trimIndent()
    }

    /**
     * Read-only inspection of a target conversation's inbox row (order index & latest preview)
     * without clicking or mutating selection. Used for pre-send snapshots and Pass 2 verification.
     */
    fun scriptInspectConversationRow(
        userId: String,
        name: String,
        handle: String = ""
    ): String {
        val quotedId = JSONObject.quote(userId)
        val quotedName = JSONObject.quote(name)
        val quotedHandle = JSONObject.quote(handle.trim().removePrefix("@").lowercase())
        return """
            (function() {
                $JS_CONVERSATION_HELPERS_FN
                function normName(s) {
                    return (s || '').replace(/[\u200B\uFEFF]/g, '').replace(/\u00A0/g, ' ').replace(/\s+/g, ' ').trim().toLowerCase();
                }
                var uid = $quotedId;
                var targetName = ($quotedName || '').trim();
                var targetLower = normName(targetName);
                var targetHandle = ($quotedHandle || '').trim();
                var items = collectConversationItems();
                for (var i = 0; i < items.length; i++) {
                    var f = extractRowFields(items[i]);
                    var idMatch = uid && f.id && f.id === uid;
                    var nameMatch = targetLower && normName(f.name) === targetLower;
                    var handleMatch = targetHandle && f.handle && f.handle.toLowerCase() === targetHandle;
                    if (idMatch || nameMatch || handleMatch) {
                        return JSON.stringify({
                            found: true,
                            index: i,
                            name: f.name || '',
                            preview: f.preview || '',
                            handle: f.handle || ''
                        });
                    }
                }
                return JSON.stringify({ found: false, index: -1, name: '', preview: '', handle: '' });
            })();
        """.trimIndent()
    }

    val SCRIPT_GET_ACTIVE_CHAT_HEADER = """
        (function() {
            $JS_FIND_EDITOR_FN
            $JS_FIND_SCROLL_CONTAINER_FN
            var leftList = findConversationScrollList();
            var leftRect = (leftList && leftList.getBoundingClientRect) ? leftList.getBoundingClientRect() : null;
            var hasLeftSidebar = !!(leftRect && leftRect.width > 80 && leftRect.right < 700);
            var minRightX = hasLeftSidebar ? (leftRect.right - 8) : 260;

            var msgList = document.querySelector("[data-e2e='dm-new-message-list'], [data-e2e='chat-message-list'], [data-e2e='dm-message-list'], [role='log']");
            if (msgList && leftList && (msgList.contains(leftList) || leftList.contains(msgList))) {
                msgList = null;
            }
            var msgListRect = (msgList && msgList.getBoundingClientRect) ? msgList.getBoundingClientRect() : null;

            var IGNORE_HEADER_TEXTS = {
                'messages': true,
                'send': true,
                'active now': true,
                'online': true,
                'offline': true,
                'typing...': true,
                'more': true,
                'call': true,
                'video': true,
                'info': true,
                'details': true,
                'settings': true,
                'back': true
            };

            function isSiteTopNav(el) {
                if (!el || !el.closest) return false;
                if (el.closest('nav')) return true;
                var hdr = el.closest('header');
                if (!hdr) return false;
                var hr = hdr.getBoundingClientRect ? hdr.getBoundingClientRect() : null;
                if (!hr) return true;
                // Only reject full-width top site navbar; allow right-pane chat <header>
                return (hr.top <= 16 && hr.width >= 800 && hr.left < 100);
            }

            function isInsideMessageList(el) {
                if (!el) return false;
                if (msgList && (msgList === el || msgList.contains(el))) return true;
                if (el.closest && el.closest("[data-e2e='dm-new-message-list'], [data-e2e='chat-message-list'], [data-e2e='dm-message-list'], [role='log'], [data-e2e='dm-new-chat-item'], [data-e2e='dm-new-shared-video']")) {
                    return true;
                }
                return false;
            }

            function getSiteTopBarBottom() {
                var topBars = document.querySelectorAll('header, nav');
                var maxB = 0;
                for (var t = 0; t < topBars.length; t++) {
                    var tr = topBars[t].getBoundingClientRect ? topBars[t].getBoundingClientRect() : null;
                    if (tr && tr.top <= 16 && tr.width >= 800 && tr.left < 100 && tr.height <= 90 && tr.bottom > maxB) {
                        maxB = tr.bottom;
                    }
                }
                return maxB;
            }

            function extractHeaderHandle(boxEl, fallbackLines) {
                var uidEl = (boxEl && boxEl.querySelector)
                    ? boxEl.querySelector("[data-e2e='chat-uniqueid']")
                    : document.querySelector("[data-e2e='dm-new-chatbox'] [data-e2e='chat-uniqueid'], [data-e2e='chat-uniqueid']");
                if (uidEl && !isInsideMessageList(uidEl) && (!leftList || !leftList.contains(uidEl))) {
                    var uidTxt = (uidEl.innerText || uidEl.textContent || '').replace(/\s+/g, '').trim();
                    var um = uidTxt.match(/^@?([A-Za-z0-9._-]{2,32})$/);
                    if (um && um[1]) return um[1].toLowerCase();
                }
                if (boxEl) {
                    if (boxEl.querySelectorAll) {
                        var links = boxEl.querySelectorAll("a[href*='/@']");
                        for (var li = 0; li < links.length; li++) {
                            if (isInsideMessageList(links[li])) continue;
                            var href = links[li].getAttribute('href') || '';
                            var hm = href.match(/\/@([A-Za-z0-9._-]{2,32})/);
                            if (hm && hm[1]) return hm[1].toLowerCase();
                        }
                    }
                    if (boxEl.getAttribute) {
                        var sh = boxEl.getAttribute('href') || '';
                        var sm = sh.match(/\/@([A-Za-z0-9._-]{2,32})/);
                        if (sm && sm[1]) return sm[1].toLowerCase();
                    }
                    var boxTxt = (boxEl.innerText || boxEl.textContent || '').trim();
                    if (boxTxt) {
                        var bLines = boxTxt.split(/\r?\n/).map(function(v) { return v.trim(); });
                        for (var bi = 0; bi < bLines.length; bi++) {
                            var bm = bLines[bi].match(/^@\s*([A-Za-z0-9._-]{2,32})$/);
                            if (bm && bm[1]) return bm[1].toLowerCase();
                        }
                    }
                }
                if (fallbackLines) {
                    for (var fi = 1; fi < fallbackLines.length; fi++) {
                        var fm = fallbackLines[fi].match(/^@\s*([A-Za-z0-9._-]{2,32})$/);
                        if (fm && fm[1]) return fm[1].toLowerCase();
                    }
                }
                return '';
            }

            function extractHeaderCandidate(el) {
                if (!el) return null;
                if (isSiteTopNav(el)) return null;
                if (isInsideMessageList(el)) return null;
                if (leftList && (leftList.contains(el) || el.contains(leftList))) return null;
                if (!isElementVisiblyRendered(el, null)) return null;
                var r = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                if (!r || r.width <= 0 || r.height <= 0) return null;
                if (hasLeftSidebar && r.right <= leftRect.right + 10) return null;
                var raw = (el.innerText || el.textContent || '').trim();
                var headerBox = (el.closest && el.closest("[data-e2e='chat-room-header'], [data-e2e='dm-chat-header'], [data-e2e='dm-new-chat-header'], [data-e2e*='chat-header'], [class*='DivChatHeader'], [class*='ChatHeader'], header, [data-e2e='dm-new-chatbox']")) || el;
                if (leftList && headerBox && headerBox.contains(leftList)) headerBox = el;
                if (headerBox && isSiteTopNav(headerBox)) headerBox = el;
                if (!raw && el.tagName && el.tagName.toUpperCase() === 'A' && el.parentElement) {
                    var p = el.parentElement;
                    var pr = p.getBoundingClientRect ? p.getBoundingClientRect() : null;
                    if (pr && pr.height <= 140 && pr.left >= minRightX && (!leftList || !p.contains(leftList)) && !isInsideMessageList(p)) {
                        raw = (p.innerText || p.textContent || '').trim();
                        if (raw) headerBox = p;
                    }
                }
                if (!raw) return null;
                var lines = raw.split(/\r?\n/).map(function(v) { return v.trim(); }).filter(function(v) { return v.length > 0; });
                var name = lines.length > 0 ? lines[0] : raw;
                var nameLower = name.toLowerCase();
                if (!name || IGNORE_HEADER_TEXTS[nameLower]) return null;
                var handle = extractHeaderHandle(headerBox, lines);
                return { found: true, name: name, rawText: raw.slice(0, 120), handle: handle, diag: '' };
            }

            // Tier 1: Exact TikTok dm-new-* and legacy chat header selectors
            var headerSels = [
                "[data-e2e='dm-new-chatbox'] [data-e2e='dm-new-chat-nickname']",
                "[data-e2e='dm-new-chat-nickname']",
                "[data-e2e='dm-new-chat-header'] [data-e2e*='nickname']",
                "[data-e2e='dm-new-chat-header'] [class*='Nickname']",
                "[data-e2e='dm-new-chat-header'] a[href*='@']",
                "[data-e2e='chat-room-header'] [data-e2e*='nickname']",
                "[data-e2e='chat-room-header'] [class*='Nickname']",
                "[data-e2e='chat-room-header'] a[href*='@']",
                "[data-e2e='dm-chat-header'] [class*='Nickname']",
                "[data-e2e*='chat-header'] [data-e2e*='nickname']",
                "[data-e2e*='chat-header'] [class*='Nickname']",
                "[data-e2e*='chat-header'] a[href*='@']",
                "[data-e2e*='header-nickname']",
                "[data-e2e='chat-room-nickname']",
                "[data-e2e='chat-nickname']",
                "[class*='DivChatHeader'] [class*='PHeaderNickname']",
                "[class*='DivChatHeader'] [class*='SpanHeaderNickname']",
                "[class*='DivChatHeader'] [class*='Nickname']",
                "[class*='ChatHeader'] [class*='Nickname']",
                "[class*='ChatHeader'] a[href*='@']",
                "[class*='PHeaderNickname']",
                "[class*='SpanHeaderNickname']",
                "[data-e2e='dm-new-chat-header']",
                "[data-e2e='chat-room-header']",
                "[data-e2e='dm-chat-header']",
                "[data-e2e*='chat-header']",
                "[data-e2e*='dm-header']",
                "[class*='DivChatHeader']"
            ];
            for (var i = 0; i < headerSels.length; i++) {
                var nodes = document.querySelectorAll(headerSels[i]);
                for (var j = 0; j < nodes.length; j++) {
                    var res = extractHeaderCandidate(nodes[j]);
                    if (res) return JSON.stringify(res);
                }
            }

            // Tier 2: Inside the isolated right-hand chat pane strictly ABOVE the message list
            var box = findEditorBox();
            var composerRoot = box ? (box.closest ? (box.closest("[data-e2e='dm-new-input-editor'], [data-e2e='chat-input']") || box) : box) : null;
            var pane = document.querySelector("[data-e2e='dm-new-chatbox']");
            if (pane && leftList && (pane.contains(leftList) || leftList.contains(pane))) {
                pane = null;
            }
            if (!pane) {
                var cur = composerRoot ? composerRoot.parentElement : null;
                while (cur && cur !== document.body && cur !== document.documentElement) {
                    if (leftList && cur.contains(leftList)) break;
                    var pr = cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
                    if (pr && pr.width >= 300 && pr.height >= 250) pane = cur;
                    cur = cur.parentElement;
                }
            }
            var siteTopBottom = getSiteTopBarBottom();
            if (pane) {
                var paneRect = pane.getBoundingClientRect();
                var paneTopY = Math.max(paneRect.top, siteTopBottom);
                var headerCeilingY = (msgListRect && msgListRect.top > paneTopY + 12)
                    ? (msgListRect.top + 8)
                    : (paneTopY + 100);
                var fallbackNodes = pane.querySelectorAll("[data-e2e*='nickname'], [data-e2e*='header'], [class*='Header'], [class*='Nickname'], header, a[href*='@'], h1, h2, h3, h4, p, span");
                for (var f = 0; f < fallbackNodes.length; f++) {
                    var fn = fallbackNodes[f];
                    if (composerRoot && composerRoot.contains(fn)) continue;
                    if (isInsideMessageList(fn)) continue;
                    var fr = fn.getBoundingClientRect ? fn.getBoundingClientRect() : null;
                    if (!fr || fr.height > 72 || fr.top < paneTopY - 4 || fr.bottom > headerCeilingY) continue;
                    var fRes = extractHeaderCandidate(fn);
                    if (fRes) return JSON.stringify(fRes);
                }
            }

            // Tier 3: Geometric right-column top strip strictly above message list (never inside message history)
            if (hasLeftSidebar) {
                var geoMinY = siteTopBottom;
                var geoMaxY = (msgListRect && msgListRect.top > geoMinY + 12)
                    ? (msgListRect.top + 8)
                    : (geoMinY + 96);
                var geoNodes = document.querySelectorAll("header, [data-e2e*='nickname'], [data-e2e*='header'], a[href*='@'], h1, h2, h3, h4, p, span");
                for (var g = 0; g < geoNodes.length; g++) {
                    var gn = geoNodes[g];
                    if (composerRoot && composerRoot.contains(gn)) continue;
                    if (isInsideMessageList(gn)) continue;
                    var gr = gn.getBoundingClientRect ? gn.getBoundingClientRect() : null;
                    if (!gr || gr.left < leftRect.right + 4 || gr.top < geoMinY - 2 || gr.bottom > geoMaxY || gr.height > 72) continue;
                    var gRes = extractHeaderCandidate(gn);
                    if (gRes) return JSON.stringify(gRes);
                }
            }

            var diag = !box ? 'no-editor' : (!pane ? 'no-pane' : 'pane-top-empty');
            return JSON.stringify({ found: false, name: '', rawText: '', handle: '', diag: diag });
        })();
    """.trimIndent()

    /**
     * Dedicated fail-closed check verifying that `expectedMessage` is genuinely present in the
     * composer AND the empty placeholder is NOT visibly rendered (via computed styles).
     */
    fun scriptCheckComposerHasText(expectedMessage: String): String {
        val quotedExpected = JSONObject.quote(expectedMessage.trim())
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                var expected = normalizeText($quotedExpected);
                var box = findEditorBox();
                if (!box) {
                    return JSON.stringify({ present: false, placeholderVisible: false, text: "", detail: "no-box" });
                }
                var txt = readEditorText(box);
                var placeholderVisible = isPlaceholderVisiblyRendered(box);
                var hasNormalizedText = expected.length > 0 ? (txt.indexOf(expected) !== -1) : (txt.length > 0);
                var present = hasNormalizedText && !placeholderVisible;
                var reason = present ? "ok" : (placeholderVisible ? "placeholder-visible" : "text-missing");
                return JSON.stringify({
                    present: present,
                    placeholderVisible: placeholderVisible,
                    text: txt.slice(0, 40),
                    detail: reason + ":len=" + txt.length
                });
            })();
        """.trimIndent()
    }

    /**
     * Focuses the composer and deletes any partial/stale draft before native InputConnection fallback.
     */
    val SCRIPT_CLEAR_AND_FOCUS_COMPOSER = """
        (function() {
            $JS_FIND_EDITOR_FN
            var box = findEditorBox();
            if (!box) return JSON.stringify({ ok: false, detail: "input-not-found" });
            selectAllInEditor(box);
            try { document.execCommand('delete', false, null); } catch (e) {}
            box.focus();
            return JSON.stringify({ ok: true, detail: "cleared" });
        })();
    """.trimIndent()

    /**
     * Re-focuses the composer without clearing its text (used right before native KEYCODE_ENTER fallback).
     */
    val SCRIPT_FOCUS_COMPOSER = """
        (function() {
            $JS_FIND_EDITOR_FN
            var box = findEditorBox();
            if (!box) return JSON.stringify({ ok: false, detail: "input-not-found" });
            try {
                box.focus();
                var range = document.createRange();
                range.selectNodeContents(box);
                range.collapse(false);
                var sel = window.getSelection();
                sel.removeAllRanges();
                sel.addRange(range);
            } catch (e) {
                try { box.focus(); } catch (e2) {}
            }
            return JSON.stringify({ ok: true, detail: "focused" });
        })();
    """.trimIndent()

    /**
     * Step 1a of sending: focus composer, clear existing draft, and dispatch ONLY a synthetic
     * ClipboardEvent('paste') so React 18 / Draft.js / Lexical can commit asynchronously without
     * execCommand creating unmanaged orphan text nodes on top of the pasted draft.
     */
    fun scriptInsertViaPaste(message: String): String {
        val quotedMsg = JSONObject.quote(message)
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                var msg = $quotedMsg;
                var box = findEditorBox();
                if (!box) {
                    return JSON.stringify({ ok: false, detail: "input-not-found" });
                }

                if (readEditorText(box).length > 0) {
                    selectAllInEditor(box);
                    try { document.execCommand('delete', false, null); } catch (e) {}
                } else {
                    try {
                        box.click();
                        box.focus();
                    } catch (e) {}
                }

                var dispatched = false;
                try {
                    var dt = new DataTransfer();
                    dt.setData('text/plain', msg);
                    var pasteEvt = new ClipboardEvent('paste', {
                        clipboardData: dt,
                        bubbles: true,
                        cancelable: true
                    });
                    box.dispatchEvent(pasteEvt);
                    dispatched = true;
                } catch (e) {}

                var cur = readEditorText(box);
                return JSON.stringify({
                    ok: dispatched,
                    detail: "paste:len=" + cur.length
                });
            })();
        """.trimIndent()
    }

    /**
     * Step 1b-1 fallback (invoked ONLY if paste did not populate composer after settling):
     * Dispatches ONLY execCommand('insertText') — never falls through synchronously to beforeinput.
     */
    fun scriptInsertViaExecCommand(message: String): String {
        val quotedMsg = JSONObject.quote(message)
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                var msg = $quotedMsg;
                var box = findEditorBox();
                if (!box) {
                    return JSON.stringify({ ok: false, detail: "input-not-found" });
                }

                var okExec = false;
                try {
                    selectAllInEditor(box);
                    document.execCommand('delete', false, null);
                    okExec = !!document.execCommand('insertText', false, msg);
                } catch (e) {}

                var finalTxt = readEditorText(box);
                return JSON.stringify({
                    ok: okExec,
                    detail: "execCommand:len=" + finalTxt.length
                });
            })();
        """.trimIndent()
    }

    /**
     * Step 1b-2 fallback (invoked ONLY if execCommand did not populate composer after settling):
     * Clears composer and dispatches ONLY InputEvent('beforeinput').
     */
    fun scriptInsertViaBeforeInput(message: String): String {
        val quotedMsg = JSONObject.quote(message)
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                var msg = $quotedMsg;
                var box = findEditorBox();
                if (!box) {
                    return JSON.stringify({ ok: false, detail: "input-not-found" });
                }

                var dispatched = false;
                try {
                    selectAllInEditor(box);
                    document.execCommand('delete', false, null);
                    var dt = new DataTransfer();
                    dt.setData('text/plain', msg);
                    var bi = new InputEvent('beforeinput', {
                        inputType: 'insertFromPaste',
                        data: msg,
                        dataTransfer: dt,
                        bubbles: true,
                        cancelable: true
                    });
                    box.dispatchEvent(bi);
                    dispatched = true;
                } catch (e) {}

                var finalTxt = readEditorText(box);
                return JSON.stringify({
                    ok: dispatched,
                    detail: "beforeinput:len=" + finalTxt.length
                });
            })();
        """.trimIndent()
    }

    // Primary compatibility entry used by unit tests
    fun scriptInsertMessage(message: String): String = scriptInsertViaPaste(message)

    /**
     * Step 2 of sending (invoked after React 18 commits EditorState):
     * Checks explicit send-button selectors in strict priority order (never matching generic DIV
     * wrappers), clicks ONCE and returns immediately, or falls back to a single Enter keydown ONLY
     * when no explicit Send button is visible.
     */
    val SCRIPT_TRIGGER_SEND = """
        (function() {
            $JS_FIND_EDITOR_FN
            var box = findEditorBox();
            if (!box) {
                return JSON.stringify({ ok: false, detail: "input-not-found" });
            }
            if (readEditorText(box).length === 0) {
                return JSON.stringify({ ok: false, detail: "already-cleared" });
            }

            var prioritySels = [
                "svg[data-e2e='message-send']",
                "[data-e2e='message-send']",
                "[data-e2e='dm-new-send-button']",
                "[data-e2e='message-send-button']",
                "[data-e2e='dm-send-btn']",
                "button[aria-label*='Send']"
            ];

            var sendBtn = null;
            for (var i = 0; i < prioritySels.length; i++) {
                var cand = document.querySelector(prioritySels[i]);
                if (cand && isElementVisiblyRendered(cand, null)) {
                    sendBtn = cand;
                    break;
                }
            }
            if (!sendBtn) {
                var editorRoot = document.querySelector("div[data-e2e='dm-new-input-editor']") || box.parentElement;
                var container = editorRoot ? (editorRoot.parentElement || editorRoot) : null;
                if (container) {
                    var scoped = container.querySelector("svg[data-e2e*='send'], button[type='submit']");
                    if (scoped && isElementVisiblyRendered(scoped, container)) {
                        sendBtn = scoped;
                    }
                }
            }

            if (sendBtn) {
                var btnTag = (sendBtn.tagName || 'EL') + "(" + (sendBtn.getAttribute('data-e2e') || sendBtn.getAttribute('aria-label') || '').slice(0, 24) + ")";
                try {
                    sendBtn.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
                } catch (e) {
                    if (sendBtn.click) sendBtn.click();
                }
                return JSON.stringify({ ok: true, detail: "btn:" + btnTag });
            }

            // Fallback ONLY when no explicit visible Send button was found: single Enter keydown
            box.focus();
            var opts = { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, charCode: 13, bubbles: true, cancelable: true };
            box.dispatchEvent(new KeyboardEvent('keydown', opts));
            return JSON.stringify({ ok: true, detail: "enter-only" });
        })();
    """.trimIndent()

    /**
     * Installs a lightweight, read-only observer around window.fetch and XMLHttpRequest so the
     * engine can wait for in-flight POST requests to finish before destroying the offscreen WebView.
     */
    val SCRIPT_INSTALL_NETWORK_OBSERVER = """
        (function() {
            if (window.__tsbNetInstalled) return JSON.stringify({ installed: true });
            window.__tsbNetInstalled = true;
            window.__tsbNet = { inFlight: 0, completedPosts: 0, lastOkAt: 0, lastStatus: 0 };
            function isTrackablePost(method, url) {
                var m = String(method || 'GET').toUpperCase();
                if (m !== 'POST') return false;
                var u = String(url || '').toLowerCase();
                if ((u.indexOf('mon.') !== -1 || u.indexOf('mcs.') !== -1 || u.indexOf('analytics') !== -1 || u.indexOf('/log/') !== -1) &&
                    u.indexOf('message') === -1 && u.indexOf('/im/') === -1) {
                    return false;
                }
                return true;
            }
            if (window.fetch) {
                var origFetch = window.fetch;
                window.fetch = function(input, init) {
                    var url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    var method = (init && init.method) ? init.method : (input && input.method ? input.method : 'GET');
                    var track = isTrackablePost(method, url);
                    if (track) window.__tsbNet.inFlight++;
                    var p = origFetch.apply(this, arguments);
                    if (track && p && p.then) {
                        p.then(function(resp) {
                            window.__tsbNet.inFlight = Math.max(0, window.__tsbNet.inFlight - 1);
                            var st = resp ? (resp.status || 0) : 0;
                            window.__tsbNet.lastStatus = st;
                            if (resp && resp.ok) {
                                window.__tsbNet.completedPosts++;
                                window.__tsbNet.lastOkAt = Date.now();
                            }
                        }, function() {
                            window.__tsbNet.inFlight = Math.max(0, window.__tsbNet.inFlight - 1);
                        });
                    }
                    return p;
                };
            }
            if (window.XMLHttpRequest && window.XMLHttpRequest.prototype) {
                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__tsbTrack = isTrackablePost(method, url);
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    if (this.__tsbTrack) {
                        window.__tsbNet.inFlight++;
                        var self = this;
                        var done = false;
                        var finish = function() {
                            if (done) return;
                            done = true;
                            window.__tsbNet.inFlight = Math.max(0, window.__tsbNet.inFlight - 1);
                            var st = 0;
                            try { st = self.status || 0; } catch (e) {}
                            window.__tsbNet.lastStatus = st;
                            if (st >= 200 && st < 300) {
                                window.__tsbNet.completedPosts++;
                                window.__tsbNet.lastOkAt = Date.now();
                            }
                        };
                        this.addEventListener('loadend', finish);
                        this.addEventListener('error', finish);
                        this.addEventListener('abort', finish);
                        this.addEventListener('timeout', finish);
                    }
                    return origSend.apply(this, arguments);
                };
            }
            return JSON.stringify({ installed: true });
        })();
    """.trimIndent()

    val SCRIPT_GET_NETWORK_FLIGHT_STATE = """
        (function() {
            var n = window.__tsbNet;
            if (!n) return JSON.stringify({ installed: false, inFlight: 0, completedPosts: 0, lastStatus: 0 });
            return JSON.stringify({
                installed: true,
                inFlight: n.inFlight || 0,
                completedPosts: n.completedPosts || 0,
                lastStatus: n.lastStatus || 0
            });
        })();
    """.trimIndent()

    /**
     * Counts rendered message bubbles matching `expectedMessage` inside the isolated right-hand
     * chat pane (strictly excluding composer, left conversation list, header, nav, and buttons).
     * When `markExisting` is true, tags pre-existing matching bubbles with `data-tsb-pre="1"` so
     * newly mounted bubbles can be detected deterministically (`untaggedCount > 0`) even in
     * virtualized 700+ streak chats where top bubbles unmount as bottom bubbles mount.
     */
    fun scriptCountChatMessageMatches(
        expectedMessage: String,
        markExisting: Boolean = false
    ): String {
        val quotedExpected = JSONObject.quote(expectedMessage.trim())
        val markPreJs = if (markExisting) "true" else "false"
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                $JS_FIND_SCROLL_CONTAINER_FN
                var expected = normalizeText($quotedExpected);
                var markPre = $markPreJs;
                if (!expected) return JSON.stringify({ count: 0, totalNodes: 0, untaggedCount: 0 });
                var box = findEditorBox();
                var composerRoot = box ? (box.closest ? (box.closest("[data-e2e='dm-new-input-editor'], [data-e2e='chat-input']") || box) : box) : null;
                var composerRect = (composerRoot && composerRoot.getBoundingClientRect) ? composerRoot.getBoundingClientRect() : null;
                var leftList = findConversationScrollList();
                var leftRect = (leftList && leftList.getBoundingClientRect) ? leftList.getBoundingClientRect() : null;
                var hasLeftSidebar = !!(leftRect && leftRect.width > 80 && leftRect.right < 700);

                // Tier 1: Explicit right-hand message list / chat pane selectors
                var scope = null;
                var geometryFilter = false;
                var paneSels = [
                    "[data-e2e='dm-new-message-list']",
                    "[data-e2e='chat-message-list']",
                    "[data-e2e='dm-message-list']",
                    "[data-e2e='chat-room-content']",
                    "[role='log']",
                    "[data-e2e='dm-new-chatbox']",
                    "[class*='DivChatMain']",
                    "[class*='DivMessageList']",
                    "[class*='DivChatContent']",
                    "[class*='DivChatBox']",
                    "[class*='ChatMain']",
                    "[class*='MessageList']"
                ];
                for (var p = 0; p < paneSels.length && !scope; p++) {
                    var cands = document.querySelectorAll(paneSels[p]);
                    for (var c = 0; c < cands.length; c++) {
                        var cand = cands[c];
                        if (!cand) continue;
                        if (leftList && (cand.contains(leftList) || leftList.contains(cand))) continue;
                        if (composerRoot && composerRoot.contains(cand)) continue;
                        if (!isElementVisiblyRendered(cand, null)) continue;
                        var cr = cand.getBoundingClientRect ? cand.getBoundingClientRect() : null;
                        var isExplicitDm = (p <= 5);
                        if (!cr || cr.height < 100 || (!isExplicitDm && cr.width < 200) || (isExplicitDm && cr.width < 20)) continue;
                        if (hasLeftSidebar && cr.left < leftRect.right - 24) continue;
                        scope = cand;
                        break;
                    }
                }

                // Tier 2: Ancestor walk up from composerRoot, stopping strictly before leftList
                var sharedRoot = null;
                if (!scope) {
                    var cur = composerRoot ? composerRoot.parentElement : null;
                    while (cur && cur !== document.body && cur !== document.documentElement) {
                        if (leftList && cur.contains(leftList)) {
                            sharedRoot = cur;
                            break;
                        }
                        var r = cur.getBoundingClientRect ? cur.getBoundingClientRect() : null;
                        if (r && r.width >= 250 && r.height >= 180) {
                            scope = cur;
                        }
                        cur = cur.parentElement;
                    }
                }

                // Tier 3: Geometry-isolated right-column fallback when left sidebar bounds are known
                if (!scope && hasLeftSidebar) {
                    var fallbackRoot = sharedRoot || document.querySelector('main');
                    if (!fallbackRoot && leftList) {
                        var up = leftList.parentElement;
                        while (up && up !== document.documentElement) {
                            var ur = up.getBoundingClientRect ? up.getBoundingClientRect() : null;
                            if (ur && ur.right > leftRect.right + 120) {
                                fallbackRoot = up;
                                break;
                            }
                            up = up.parentElement;
                        }
                    }
                    if (fallbackRoot) {
                        scope = fallbackRoot;
                        geometryFilter = true;
                    }
                }

                if (!scope || (!geometryFilter && leftList && scope.contains(leftList))) {
                    return JSON.stringify({ count: -1, totalNodes: -1, untaggedCount: 0 });
                }

                var nodes = scope.querySelectorAll("p, span, div");
                var totalNodes = 0;
                var matches = [];
                for (var i = 0; i < nodes.length; i++) {
                    var n = nodes[i];
                    if (composerRoot && (composerRoot.contains(n) || n.contains(composerRoot))) continue;
                    if (leftList && (leftList.contains(n) || n.contains(leftList))) continue;
                    if (n.closest && n.closest("header, nav, button, [data-e2e='chat-room-header'], [data-e2e='dm-chat-header'], [data-e2e='dm-new-chat-nickname'], [data-e2e='chat-uniqueid'], [data-e2e='top-chat-avatar'], [class*='DivChatHeader']")) continue;
                    if (!isElementVisiblyRendered(n, scope)) continue;
                    if (geometryFilter) {
                        var nr = n.getBoundingClientRect ? n.getBoundingClientRect() : null;
                        if (!nr || nr.left < leftRect.right - 4) continue;
                        if (composerRect && composerRect.top > 0 && nr.bottom > composerRect.top + 8) continue;
                    }
                    totalNodes++;
                    var t = normalizeText(extractNodeTextWithImg(n, false));
                    if (t === expected) {
                        matches.push(n);
                    }
                }

                var count = 0;
                var untaggedCount = 0;
                for (var a = 0; a < matches.length; a++) {
                    var hasMatchingDescendant = false;
                    for (var b = 0; b < matches.length; b++) {
                        if (a !== b && matches[a].contains(matches[b])) {
                            hasMatchingDescendant = true;
                            break;
                        }
                    }
                    if (!hasMatchingDescendant) {
                        var leaf = matches[a];
                        if (leaf.closest && leaf.closest("[data-e2e*='fail'], [class*='FailIcon'], [class*='SendFail'], [aria-label*='Resend'], [aria-label*='Failed']")) {
                            continue;
                        }
                        count++;
                        var wasPre = leaf.getAttribute && leaf.getAttribute('data-tsb-pre') === '1';
                        if (!wasPre) {
                            untaggedCount++;
                        }
                        if (markPre && leaf.setAttribute) {
                            leaf.setAttribute('data-tsb-pre', '1');
                        }
                    }
                }
                return JSON.stringify({ count: count, totalNodes: totalNodes, untaggedCount: untaggedCount });
            })();
        """.trimIndent()
    }

    /**
     * Step 3: Verify our message actually left the composer. Requires computed visibility on the
     * placeholder AND normalized text verification so `placeholderVisible` alone NEVER reports
     * cleared while the expected message text is still present in `box`.
     */
    fun scriptVerifyInputCleared(expectedMessage: String = ""): String {
        val quotedExpected = JSONObject.quote(expectedMessage.trim())
        return """
            (function() {
                $JS_FIND_EDITOR_FN
                var expected = normalizeText($quotedExpected);
                var box = findEditorBox();
                if (!box) return JSON.stringify({ cleared: false, placeholderVisible: false, remaining: "no-box" });
                var placeholderVisible = isPlaceholderVisiblyRendered(box);
                var txt = readEditorText(box);
                var hasExpectedText = expected.length > 0 ? (txt.indexOf(expected) !== -1) : (txt.length > 0);
                var cleared = !hasExpectedText && (txt.length === 0 || placeholderVisible);
                return JSON.stringify({
                    cleared: cleared,
                    placeholderVisible: placeholderVisible,
                    remaining: txt.slice(0, 40)
                });
            })();
        """.trimIndent()
    }

    // Legacy compatibility alias for unit tests referencing static verify script
    val SCRIPT_VERIFY_INPUT_CLEARED: String = scriptVerifyInputCleared("")

    // Legacy compatibility helper for unit tests referencing combined script
    fun scriptTypeAndSend(message: String): String = scriptInsertMessage(message)
}
