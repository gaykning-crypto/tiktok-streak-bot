"""Helper script to export your logged-in TikTok session for GitHub Actions."""
import os
import sys
from pathlib import Path
from playwright.sync_api import sync_playwright
from tiktok_bot.paths import get_browser_profile_dir

def export():
    profile_dir = str(get_browser_profile_dir())
    output_file = Path("session_secret.txt")
    print(f"[Export] Reading active browser session from: {profile_dir}")
    
    with sync_playwright() as p:
        try:
            context = p.chromium.launch_persistent_context(
                user_data_dir=profile_dir,
                headless=True
            )
            state = context.storage_state()
            context.close()
        except Exception as e:
            print(f"[Error] Could not read browser session: {e}")
            return

    cookies = state.get("cookies", [])
    if not cookies:
        print("[Warning] No cookies found. Please ensure you are logged into TikTok in the desktop app first.")
        return

    import json
    state_str = json.dumps(state)
    output_file.write_text(state_str, encoding="utf-8")
    print("\n" + "=" * 60)
    print(f"[OK] Session successfully exported to: {output_file.resolve()}")
    print(f"Total cookies captured: {len(cookies)}")
    print("=" * 60)
    print("\nHOW TO USE FOR GITHUB ACTIONS:")
    print("1. Open your GitHub repository in your browser.")
    print("2. Go to: Settings -> Secrets and variables -> Actions.")
    print("3. Click 'New repository secret'.")
    print("4. Name: TIKTOK_STORAGE_STATE")
    print(f"5. Secret: Copy and paste the entire text from '{output_file.name}'.")
    print("6. Click 'Add secret'. Done!\n")

if __name__ == "__main__":
    export()
