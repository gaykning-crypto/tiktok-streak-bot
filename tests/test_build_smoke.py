import os
from pathlib import Path
from build_exe import get_pyinstaller_args


def test_pyinstaller_arguments():
    args = get_pyinstaller_args()
    assert "--name=TikTokStreakBot" in args
    assert any("--collect-all=customtkinter" in a for a in args)
    assert any("--collect-all=playwright" in a for a in args)
    assert "--collect-data=tzdata" in args
    assert any("--icon=" in a and a.endswith("icon.ico") for a in args)
    assert any(f"{os.pathsep}tiktok_bot/assets" in a for a in args)
    assert any("main.py" in a for a in args)


def test_release_workflow_ci_hardening():
    workflow = Path(__file__).resolve().parent.parent / ".github" / "workflows" / "release.yml"
    text = workflow.read_text(encoding="utf-8")

    # Top-level least-privilege read permission; write only scoped to publish-release
    assert "permissions:\n  contents: read" in text
    assert "publish-release:" in text
    publish_section = text.split("publish-release:", 1)[1]
    assert "contents: write" in publish_section

    # Python PR/push paths trigger CI
    assert '"tiktok_bot/**"' in text
    assert '"tests/**"' in text
    assert '"build_exe.py"' in text
    assert '"requirements.txt"' in text

    # Native command error preference, EXE existence check, safe env ref reading, strict Android tag signing
    assert "$PSNativeCommandUseErrorActionPreference = $true" in text
    assert "dist\\TikTokStreakBot\\TikTokStreakBot.exe" in text
    assert "$env:GITHUB_REF_NAME" in text
    assert "${{ github.ref_name }}" not in text
    assert "ANDROID_KEYSTORE_BASE64 is required on release tags" in text
    assert "TikTokStreakBot-android.apk" in text
    assert "TikTokStreakBot-multi-android.apk" in text
    assert "testSingleDebugUnitTest testMultiDebugUnitTest" in text
    assert "assembleSingleRelease assembleMultiRelease" in text
