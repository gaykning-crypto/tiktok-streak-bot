# TikTok Web DOM Maintenance & Live Debugging Playbook

This playbook documents how to diagnose and fix TikTok Web `/messages` layout changes **once, cleanly, and safely** without guessing from error logs or pushing multiple broken public GitHub Releases.

---

## 1. Golden Rules Before Making Any Fix

1. **Never guess from logs alone:** If `header-unavailable`, `chat not found`, or `msgs=-1` appears after a TikTok web update, inspect the **live `/messages` DOM** first before changing selectors.
2. **Never spam public GitHub Releases:** Do **not** create `v*` release tags to test unproven DOM guesses. Verify against the live DOM locally first (and/or test an untagged CI build on `main`) so only a single, verified release tag is published.
3. **Read-only live inspection only:** When inspecting the real logged-in browser profile, **never** type into the composer, **never** click Send, and **never** press Enter.
4. **Respect PC / Startup boundaries:** During Android-only hotfixes, do **not** modify `tiktok_bot/`, rebuild `dist/`, launch `TikTokStreakBot.exe`, or change Windows Startup settings unless explicitly asked.

---

## 2. Live Read-Only Verification Workflow

When a TikTok web update breaks inbox scraping, header detection, or message verification:

1. **Reuse the local Playwright browser profile (read-only):**
   - Point Playwright to `tiktok_bot.paths.get_browser_profile_dir()` and `get_browsers_dir()` (headless Chromium).
   - If the PC session is expired (`"login"` in URL), ask the user to refresh login before inspecting — never attempt to bypass auth.
2. **Test BOTH desktop and narrow/high-DPI viewports:**
   - `1080×800` (density-scaled Android offscreen WebView target)
   - `426×300` (worst-case narrow high-DPI fallback)
3. **Dump live DOM structure (read-only):**
   - Click 4–5 visible conversation rows one by one (without touching the composer).
   - Inspect `data-e2e` attributes, `role`, bounding rectangles (`left, top, right, bottom, width, height`), ancestor chain from `findEditorBox()`, and scrollable containers.
4. **Execute the exact updated Kotlin JS scripts against the live page:**
   - Extract `SCRIPT_GET_ACTIVE_CHAT_HEADER`, `scriptCountChatMessageMatches`, `SCRIPT_SCRAPE_CONVERSATIONS`, and `scriptSelectConversation` directly from `android/app/src/main/java/com/tiktokstreakbot/engine/TikTokDomScripts.kt`.
   - Require **100% pass across all sampled chats** (exact nickname match, `@handle` extracted, `msgs.count >= 0`) at **both** viewports before committing.
5. **Run automated test suites before tagging:**
   - Local Node.js DOM runtime check + `py -m pytest tests/ -q`
   - GitHub Actions `testSingleDebugUnitTest testMultiDebugUnitTest` + signed dual-APK build.

---

## 3. Verified Live TikTok `/messages` DOM Map (Dec 25, 2026)

TikTok migrated `/messages` to minified Emotion CSS classes (`css-*`) with `dm-new-*` `data-e2e` attributes:

| Area | Live Selector / Attribute | Notes |
| --- | --- | --- |
| Left conversation list | `[data-e2e='dm-new-conversation-list']` | Scrollable wrapper sits at `x ≈ 73..391`, `top ≈ 56` |
| Conversation row | `[data-e2e='dm-new-conversation-item']` | Row nickname is `<p data-e2e='dm-new-conversation-nickname'>` |
| Right chat pane | `[data-e2e='dm-new-chatbox']` | Starts at **`top: 0px`** (no 60px top site navbar on `/messages`) |
| Active chat nickname | `[data-e2e='dm-new-chat-nickname']` | Sits at **`top: 16px`** inside `dm-new-chatbox` |
| Active chat `@handle` | `[data-e2e='chat-uniqueid']` | Sits at `top: 42px` (also wrapped in `<a href='/@handle'>`) |
| Message scroll list | `[data-e2e='dm-new-message-list']` (`role='log'`) | Starts at `top: 80px`; contains `[data-e2e='dm-new-chat-item']` and `[data-e2e='dm-new-shared-video']` |
| Composer area | `[data-e2e='dm-new-chat-bottom']` → `[data-e2e='message-input-area']` → `[data-e2e='dm-new-input-editor']` | Editable box is `div[role='textbox']` (`DraftEditor`) |

---

## 4. Non-Negotiable Safety & Compatibility Invariants

- **Never read inside the message list for header checks:** Always hard-exclude `[data-e2e='dm-new-message-list']`, `[role='log']`, `[data-e2e='dm-new-chat-item']`, and `[data-e2e='dm-new-shared-video']` when detecting the active chat header. Scrolled-up shared video cards can have bounding rects near `top: 50–80px` and would otherwise return a video creator's name instead of the friend's name.
- **Double-locked wrong-chat guard:** Always verify the active chat header matches the exact target name or `@handle` **before typing** and **again right before firing Send**. Always fail closed (`Refused to send`) if the header is missing or mismatched.
- **High-DPI Android WebView scaling:** Because TikTok sets `<meta name="viewport" content="width=device-width, initial-scale=1.0">`, `TikTokWebViewEngine.kt` must always measure/layout the offscreen `WebView` using `displayMetrics.density` (`1080 * density` × `800 * density`) so 2.5×–3.5× phones across all brands (Xiaomi, Samsung, Pixel, OPPO, OnePlus, etc.) render a real desktop layout instead of a squished mobile sliver.
