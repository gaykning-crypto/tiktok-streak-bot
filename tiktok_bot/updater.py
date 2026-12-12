"""Zero-dependency GitHub Releases update checker and self-updater for Windows."""
from dataclasses import dataclass
import json
import os
import posixpath
import shutil
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request
import webbrowser
import zipfile
from pathlib import Path
from typing import Callable, Optional, Tuple

from tiktok_bot.version import APP_VERSION, GITHUB_REPO, GITHUB_RELEASES_API, WINDOWS_ASSET_NAME

USER_AGENT = f"TikTokStreakBot/{APP_VERSION}"
TRUSTED_ASSET_HOSTS = frozenset({
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
})


@dataclass(frozen=True)
class UpdateInfo:
    version: str
    tag_name: str
    download_url: str
    html_url: str
    notes: str = ""


def parse_version(raw: str) -> Optional[Tuple[int, ...]]:
    """Parse a semver-like string ('v1.2.0', '1.2') into a tuple of ints, or None if invalid."""
    if not isinstance(raw, str):
        return None
    cleaned = raw.strip()
    if cleaned.lower().startswith("v"):
        cleaned = cleaned[1:]
    if not cleaned:
        return None
    parts = cleaned.split(".")
    nums = []
    for part in parts:
        if not (part.isascii() and part.isdigit()):
            return None
        nums.append(int(part))
    return tuple(nums)


def is_newer_version(current: str, latest: str) -> bool:
    """Return True strictly when `latest` parses as a higher version than `current`."""
    cur_t = parse_version(current)
    lat_t = parse_version(latest)
    if cur_t is None or lat_t is None:
        return False
    max_len = max(len(cur_t), len(lat_t))
    cur_pad = cur_t + (0,) * (max_len - len(cur_t))
    lat_pad = lat_t + (0,) * (max_len - len(lat_t))
    return lat_pad > cur_pad


def is_trusted_download_url(url: str) -> bool:
    """Allow only HTTPS URLs from this repo's releases on github.com or GitHub's release asset CDNs."""
    if not isinstance(url, str) or not url.strip():
        return False
    parsed = urllib.parse.urlparse(url.strip())
    if parsed.scheme != "https":
        return False
    host = (parsed.hostname or "").lower()
    if host in TRUSTED_ASSET_HOSTS:
        return True
    if host == "github.com":
        raw_path = urllib.parse.unquote(parsed.path)
        if ".." in raw_path.split("/"):
            return False
        norm_path = posixpath.normpath(raw_path).lower()
        repo_releases_prefix = f"/{GITHUB_REPO.lower()}/releases/"
        return norm_path.startswith(repo_releases_prefix)
    return False


def parse_release_payload(payload: dict, current_version: str = APP_VERSION) -> Optional[UpdateInfo]:
    """Parse GitHub `/releases/latest` JSON and return UpdateInfo if a newer Windows release exists."""
    if not isinstance(payload, dict):
        return None
    if payload.get("draft") or payload.get("prerelease"):
        return None

    tag_name = str(payload.get("tag_name") or "").strip()
    if not is_newer_version(current_version, tag_name):
        return None

    html_url = str(payload.get("html_url") or "").strip()
    if not is_trusted_download_url(html_url):
        html_url = f"https://github.com/{GITHUB_REPO}/releases/latest"

    download_url = ""
    for asset in payload.get("assets") or []:
        if not isinstance(asset, dict):
            continue
        name = str(asset.get("name") or "")
        url = str(asset.get("browser_download_url") or "")
        if name.lower() == WINDOWS_ASSET_NAME.lower() and is_trusted_download_url(url):
            download_url = url
            break

    if not download_url:
        return None

    clean_ver = tag_name[1:] if tag_name.lower().startswith("v") else tag_name
    return UpdateInfo(
        version=clean_ver,
        tag_name=tag_name,
        download_url=download_url,
        html_url=html_url,
        notes=str(payload.get("body") or "").strip(),
    )


def check_for_update(
    current_version: str = APP_VERSION,
    timeout: float = 8.0,
) -> Optional[UpdateInfo]:
    """Query GitHub Releases API for a newer Windows release. Returns None silently on errors."""
    req = urllib.request.Request(
        GITHUB_RELEASES_API,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": USER_AGENT,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
        payload = json.loads(raw)
        return parse_release_payload(payload, current_version=current_version)
    except Exception:
        return None


class _TrustedRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Validates every redirect target against the GitHub download host allowlist."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not is_trusted_download_url(newurl):
            raise ValueError(f"Blocked redirect to untrusted host: {newurl}")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def download_file(
    url: str,
    dest_path: Path,
    progress_cb: Optional[Callable[[int], None]] = None,
    timeout: float = 60.0,
) -> Path:
    """Atomically download a file from a trusted GitHub URL via `.part` and verify completeness."""
    if not is_trusted_download_url(url):
        raise ValueError(f"Untrusted download URL: {url}")

    opener = urllib.request.build_opener(_TrustedRedirectHandler())
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    dest_path = Path(dest_path)
    dest_path.parent.mkdir(parents=True, exist_ok=True)
    part_path = dest_path.with_name(dest_path.name + ".part")

    try:
        with opener.open(req, timeout=timeout) as resp:
            total_header = resp.headers.get("Content-Length") if hasattr(resp, "headers") else None
            total_str = total_header.strip() if isinstance(total_header, str) else ""
            total = int(total_str) if total_str.isdigit() else 0
            downloaded = 0
            last_pct = -1

            with open(part_path, "wb") as out:
                while True:
                    chunk = resp.read(65536)
                    if not chunk:
                        break
                    out.write(chunk)
                    downloaded += len(chunk)
                    if progress_cb and total > 0:
                        pct = min(99, int((downloaded * 100) / total))
                        if pct != last_pct:
                            last_pct = pct
                            progress_cb(pct)
                out.flush()
                os.fsync(out.fileno())

            if downloaded <= 0:
                raise IOError("Downloaded file is empty (0 bytes).")
            if total > 0 and downloaded != total:
                raise IOError(
                    f"Incomplete download: expected {total} bytes, received {downloaded} bytes."
                )

        os.replace(part_path, dest_path)
        if progress_cb and last_pct < 100:
            progress_cb(100)
        return dest_path
    except Exception:
        try:
            if part_path.exists():
                part_path.unlink()
        except OSError:
            pass
        raise


def safe_extract_zip(zip_path: Path, dest_dir: Path) -> Path:
    """Extract zip into `dest_dir` while blocking Zip Slip path traversal entries."""
    dest_root = Path(dest_dir).resolve()
    dest_root.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(zip_path, "r") as zf:
        for member in zf.infolist():
            target_path = (dest_root / member.filename).resolve()
            if not target_path.is_relative_to(dest_root):
                raise ValueError(f"Unsafe zip entry detected: {member.filename}")
        zf.extractall(dest_root)
    return dest_root


def find_extracted_bundle_dir(extract_dir: Path) -> Optional[Path]:
    """Locate the directory containing `TikTokStreakBot.exe` inside an extracted release zip."""
    root = Path(extract_dir)
    if (root / "TikTokStreakBot.exe").exists():
        return root
    nested = root / "TikTokStreakBot"
    if (nested / "TikTokStreakBot.exe").exists():
        return nested
    for candidate in root.rglob("TikTokStreakBot.exe"):
        return candidate.parent
    return None


def _build_apply_update_ps1() -> str:
    """Generate a PowerShell update helper that avoids cmd.exe metacharacter & robocopy slash bugs."""
    return "\r\n".join([
        "$ErrorActionPreference = 'SilentlyContinue'",
        "$targetPid = 0",
        "[int]::TryParse($env:TARGET_PID, [ref]$targetPid) | Out-Null",
        "$srcDir = $env:SRC_DIR",
        "$dstDir = $env:DST_DIR",
        "$exeName = $env:EXE_NAME",
        "$stageRoot = $env:STAGE_ROOT",
        "",
        "function Normalize-RobocopyDir([string]$pathVal) {",
        "    if ([string]::IsNullOrWhiteSpace($pathVal)) { return $pathVal }",
        "    $trimmed = $pathVal.TrimEnd('\\', '/')",
        "    if ($trimmed -match '^[A-Za-z]:$') {",
        "        return \"$trimmed\\.\"",
        "    }",
        "    return $trimmed",
        "}",
        "",
        "$rc = 1",
        "try {",
        "    $deadline = (Get-Date).AddSeconds(60)",
        "    while ($targetPid -gt 0 -and (Get-Date) -lt $deadline) {",
        "        $proc = Get-Process -Id $targetPid -ErrorAction SilentlyContinue",
        "        if (-not $proc) { break }",
        "        Start-Sleep -Milliseconds 500",
        "    }",
        "",
        "    $rcSrc = Normalize-RobocopyDir $srcDir",
        "    $rcDst = Normalize-RobocopyDir $dstDir",
        "    & robocopy.exe $rcSrc $rcDst /E /IS /IT /NFL /NDL /NJH /NJS /R:3 /W:2 | Out-Null",
        "    $rc = $LASTEXITCODE",
        "",
        "    $exePath = Join-Path -Path $dstDir -ChildPath $exeName",
        "    if (Test-Path -LiteralPath $exePath) {",
        "        Start-Process -FilePath $exePath -WorkingDirectory $dstDir",
        "    }",
        "} finally {",
        "    if ($stageRoot -and (Test-Path -LiteralPath $stageRoot)) {",
        "        Start-Sleep -Milliseconds 500",
        "        Remove-Item -LiteralPath $stageRoot -Recurse -Force -ErrorAction SilentlyContinue",
        "    }",
        "}",
        "if ($rc -ge 8) { exit 1 }",
        "exit 0",
        "",
    ])


def download_and_apply_windows_update(
    update: UpdateInfo,
    progress_cb: Optional[Callable[[int], None]] = None,
) -> str:
    """Apply an available update.

    - In frozen `.exe` mode: downloads and extracts `TikTokStreakBot-windows.zip`, spawns a detached
      PowerShell helper that waits up to 60s for this PID to exit, swaps the install directory via
      robocopy, relaunches `TikTokStreakBot.exe`, cleans up staging temp, and returns `"restarting"`.
    - In Python source/dev mode: opens the GitHub Release page in the browser and returns `"opened_browser"`.
    """
    if not getattr(sys, "frozen", False):
        if is_trusted_download_url(update.html_url):
            webbrowser.open(update.html_url)
        return "opened_browser"

    if not is_trusted_download_url(update.download_url):
        raise ValueError(f"Untrusted update URL: {update.download_url}")

    install_dir = Path(sys.executable).resolve().parent
    exe_name = "TikTokStreakBot.exe"
    stage_root = Path(tempfile.mkdtemp(prefix="tiktok_streak_update_"))
    zip_path = stage_root / WINDOWS_ASSET_NAME
    extract_dir = stage_root / "extracted"

    try:
        download_file(update.download_url, zip_path, progress_cb=progress_cb)
        safe_extract_zip(zip_path, extract_dir)

        bundle_dir = find_extracted_bundle_dir(extract_dir)
        if bundle_dir is None:
            raise RuntimeError("Downloaded archive does not contain TikTokStreakBot.exe")

        pid = os.getpid()
        ps1_path = stage_root / "apply_update.ps1"
        ps1_path.write_text(_build_apply_update_ps1(), encoding="utf-8")

        env = os.environ.copy()
        env["TARGET_PID"] = str(pid)
        env["SRC_DIR"] = str(bundle_dir)
        env["DST_DIR"] = str(install_dir)
        env["EXE_NAME"] = exe_name
        env["STAGE_ROOT"] = str(stage_root)

        creationflags = (
            getattr(subprocess, "CREATE_NO_WINDOW", 0)
            | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
        )
        subprocess.Popen(
            [
                "powershell.exe",
                "-NoProfile",
                "-ExecutionPolicy",
                "Bypass",
                "-File",
                str(ps1_path),
            ],
            cwd=tempfile.gettempdir(),
            env=env,
            close_fds=True,
            creationflags=creationflags,
        )
        return "restarting"
    except Exception:
        shutil.rmtree(stage_root, ignore_errors=True)
        raise
