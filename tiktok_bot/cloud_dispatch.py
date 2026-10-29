"""Headless Cloud Dispatch runner for GitHub Actions / CI."""
import json
import os
import sys
from tiktok_bot.config import ConfigManager
from tiktok_bot.engine import TikTokEngine

def main():
    print("=" * 60)
    print("TIKTOK STREAK AUTOMATOR // CLOUD WORKER")
    print("=" * 60)

    storage_state_path = "storage_state.json"
    
    # 1. Restore storage state from env var if provided
    raw_state = os.environ.get("TIKTOK_STORAGE_STATE")
    if raw_state:
        with open(storage_state_path, "w", encoding="utf-8") as f:
            f.write(raw_state.strip())
        print("[Cloud] Loaded session from TIKTOK_STORAGE_STATE secret.")
    elif os.path.exists(storage_state_path):
        print("[Cloud] Using local storage_state.json.")
    else:
        print("[Error] No session found! Please add TIKTOK_STORAGE_STATE to GitHub Repository Secrets.")
        sys.exit(1)

    # 2. Load configuration
    cfg = ConfigManager()

    # Optional override of targets from environment secret
    # Format: {"conv_id_1": {"name": "Alice", "enabled": true}, ...}
    raw_targets = os.environ.get("TIKTOK_TARGETS")
    if raw_targets:
        try:
            custom_targets = json.loads(raw_targets)
            if isinstance(custom_targets, dict):
                cfg.set_all_friend_targets(custom_targets)
                print(f"[Cloud] Configured {len(custom_targets)} targets from TIKTOK_TARGETS secret.")
        except Exception as e:
            print(f"[Warning] Failed to parse TIKTOK_TARGETS: {e}")

    # Optional custom streak message
    custom_msg = os.environ.get("TIKTOK_MESSAGE")
    if custom_msg:
        cfg._data.setdefault("messages", {})["default_text"] = custom_msg
        print(f"[Cloud] Using custom streak message: '{custom_msg}'")

    engine = TikTokEngine(cfg, storage_state_path=storage_state_path)
    
    print("[Cloud] Dispatching streak messages...")
    results = engine.dispatch_streaks_to_targets(force=False, log_callback=print)
    print("\n" + "=" * 60)
    print(f"[Cloud] Streak run complete. Results: {results}")
    print("=" * 60)

if __name__ == "__main__":
    main()
