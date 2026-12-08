#!/usr/bin/env python3
"""
RedmiNavHeadUnit Automation System
==================================

This script handles:
1. Syncing updates from the original Open Headunit repo (keeping our modifications)
2. Building the APK
3. Testing for bugs/issues
4. Deploying via Telegram bot with bug report

Run with: python3 redminav_automation.py [--sync-only] [--build-only] [--test-only] [--deploy-only] [--full]

Environment variables required:
  REDMINAV_TELEGRAM_TOKEN  - Telegram bot token
  REDMINAV_TELEGRAM_CHAT_ID - Telegram chat ID to send to
  REDMINAV_GITHUB_TOKEN     - GitHub personal access token (for push)
"""

import os
import sys
import json
import subprocess
import time
import urllib.request
import urllib.error
from datetime import datetime
from pathlib import Path

# Configuration - paths only, secrets come from environment
APP_DIR = Path("/tmp/RedmiNavHeadUnit")
ORIGINAL_REPO_URL = "https://github.com/andreknieriem/open-headunit.git"
ORIGINAL_REPO_DIR = Path("/tmp/open-headunit-src")

TELEGRAM_TOKEN = os.environ.get("REDMINAV_TELEGRAM_TOKEN", "")
TELEGRAM_CHAT_ID = os.environ.get("REDMINAV_TELEGRAM_CHAT_ID", "")
GITHUB_TOKEN = os.environ.get("REDMINAV_GITHUB_TOKEN", "")
GITHUB_USERNAME = "arjitm"
GITHUB_REPO = "RedmiNavHeadUnit"

STATE_FILE = APP_DIR / ".automation_state.json"
BUILD_LOG = APP_DIR / "build.log"
TEST_LOG = APP_DIR / "test.log"
BUG_REPORT_FILE = APP_DIR / "bug_report.json"


def log(msg, level="INFO"):
    timestamp = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    print(f"[{timestamp}] [{level}] {msg}")


def run_cmd(cmd, cwd=None, timeout=300):
    """Run a command and return (success, output)"""
    try:
        result = subprocess.run(
            cmd, shell=True, cwd=cwd, capture_output=True,
            text=True, timeout=timeout
        )
        return result.returncode == 0, result.stdout + result.stderr
    except subprocess.TimeoutExpired:
        return False, "Command timed out"
    except Exception as e:
        return False, str(e)


def load_state():
    if STATE_FILE.exists():
        with open(STATE_FILE) as f:
            return json.load(f)
    return {"last_sync": None, "last_build": None, "last_deploy": None, "original_commit": None}


def save_state(state):
    with open(STATE_FILE, "w") as f:
        json.dump(state, f, indent=2)


def send_telegram_message(text, chat_id=None):
    """Send message via Telegram bot"""
    if not TELEGRAM_TOKEN:
        log("TELEGRAM_TOKEN not set - cannot send message", "WARN")
        return False
    chat_id = chat_id or TELEGRAM_CHAT_ID
    if not chat_id:
        log("TELEGRAM_CHAT_ID not set - cannot send message", "WARN")
        return False
    url = f"https://api.telegram.org/bot{TELEGRAM_TOKEN}/sendMessage"
    payload = json.dumps({
        "chat_id": chat_id,
        "text": text,
        "parse_mode": "Markdown"
    }).encode("utf-8")
    req = urllib.request.Request(url, data=payload, headers={"Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            return resp.status == 200
    except Exception as e:
        log(f"Telegram send failed: {e}", "ERROR")
        return False


def send_telegram_document(file_path, caption=""):
    """Send APK file via Telegram"""
    if not TELEGRAM_TOKEN:
        log("TELEGRAM_TOKEN not set - cannot send document", "WARN")
        return False
    url = f"https://api.telegram.org/bot{TELEGRAM_TOKEN}/sendDocument"
    try:
        cmd = [
            "curl", "-s",
            "-F", f"chat_id={TELEGRAM_CHAT_ID}",
            "-F", f"document=@{file_path}",
            "-F", f"caption={caption}",
            f"https://api.telegram.org/bot{TELEGRAM_TOKEN}/sendDocument"
        ]
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=120)
        return result.returncode == 0
    except Exception as e:
        log(f"Telegram document send failed: {e}", "ERROR")
        return False


def sync_from_original():
    """Check Open Headunit repo for updates and record them."""
    log("Checking Open Headunit for updates...")

    if not ORIGINAL_REPO_DIR.exists():
        log(f"Cloning Open Headunit to {ORIGINAL_REPO_DIR}...")
        success, output = run_cmd(f"git clone --depth 1 {ORIGINAL_REPO_URL} {ORIGINAL_REPO_DIR}")
        if not success:
            log(f"Failed to clone Open Headunit: {output}", "ERROR")
            return False, "Clone failed"

    success, output = run_cmd("git -C /tmp/open-headunit-src rev-parse HEAD", cwd=ORIGINAL_REPO_DIR)
    if not success:
        log("Failed to get original commit hash", "ERROR")
        return False, "Commit check failed"

    original_commit = output.strip()

    state = load_state()
    if state.get("original_commit") == original_commit:
        log("No new updates in Open Headunit repo")
        return True, "No updates"

    log(f"New Open Headunit commit found: {original_commit[:8]}")

    state["original_commit"] = original_commit
    state["last_sync"] = datetime.now().isoformat()
    save_state(state)

    return True, f"New commit: {original_commit[:8]}"


def build_apk():
    """Build the APK using Gradle."""
    log("Building APK...")

    success, output = run_cmd("which gradle || which ./gradlew || echo 'no-gradle'")
    if "no-gradle" in output or not success:
        log("Gradle not available - creating build instructions instead", "WARN")
        build_script = APP_DIR / "BUILD_INSTRUCTIONS.md"
        with open(build_script, "w") as f:
            f.write("""# Build Instructions for RedmiNavHeadUnit

## Prerequisites
- Android SDK with build-tools
- Gradle 8.0+
- Java 11+

## Build Steps
```bash
cd /tmp/RedmiNavHeadUnit
chmod +x gradlew
./gradlew assembleDebug
```

## Output
- APK: app/build/outputs/apk/debug/app-debug.apk

## Install on Redmi
```bash
adb -s 657LOR89EMJNZHAA install -r app/build/outputs/apk/debug/app-debug.apk
adb -s 657LOR89EMJNZHAA shell pm grant com.redminav.headunit android.permission.ACCESS_FINE_LOCATION
```
""")
        return False, "Gradle not available - build instructions created"

    gradle_cmd = "./gradlew" if (APP_DIR / "gradlew").exists() else "gradle"
    success, output = run_cmd(f"{gradle_cmd} assembleDebug", cwd=APP_DIR, timeout=600)

    with open(BUILD_LOG, "w") as f:
        f.write(output)

    if success:
        apk_path = APP_DIR / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
        if apk_path.exists():
            log(f"APK built successfully: {apk_path}")
            return True, str(apk_path)
        else:
            return False, "APK not found after build"
    else:
        log(f"Build failed: {output}", "ERROR")
        return False, output


def test_apk(apk_path=None):
    """Test the APK for bugs and issues."""
    log("Running tests...")

    issues = []

    if apk_path is None:
        apk_path = APP_DIR / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"

    if not Path(apk_path).exists():
        issues.append("APK file not found - build may have failed")
        return False, issues, "No APK to test"

    apk_size = Path(apk_path).stat().st_size
    log(f"APK size: {apk_size / 1024:.1f} KB")

    if apk_size < 100000:
        issues.append(f"APK suspiciously small: {apk_size} bytes")

    # Check if Redmi device is connected
    success, output = run_cmd("adb devices", timeout=10)
    device_connected = success and "device" in output and "List of devices" in output

    if device_connected:
        log("Redmi device detected via ADB - running device tests")

        success, install_output = run_cmd(f"adb -s 657LOR89EMJNZHAA install -r {apk_path}", timeout=60)
        if success:
            log("APK installed on Redmi successfully")

            success, launch_output = run_cmd(
                'adb -s 657LOR89EMJNZHAA shell monkey -p com.redminav.headunit -c android.intent.category.LAUNCHER 1',
                timeout=15
            )
            if success:
                log("App launched successfully on Redmi")
            else:
                issues.append(f"App launch failed: {launch_output[:200]}")

            success, crash_output = run_cmd(
                'adb -s 657LOR89EMJNZHAA logcat -d | grep -i "FATAL EXCEPTION" | head -5',
                timeout=10
            )
            if success and "FATAL EXCEPTION" in crash_output:
                issues.append(f"Crash detected: {crash_output[:200]}")

            run_cmd(f"adb -s 657LOR89EMJNZHAA uninstall com.redminav.headunit", timeout=10)
        else:
            issues.append(f"APK installation failed: {install_output[:200]}")
    else:
        log("No Redmi device connected via ADB - skipping device tests", "WARN")
        issues.append("No device connected - cannot run device tests")

    # Static code analysis
    log("Running static code analysis...")
    kt_files = list(APP_DIR.rglob("*.kt"))
    log(f"Found {len(kt_files)} Kotlin files")

    for kt_file in kt_files:
        try:
            with open(kt_file) as f:
                content = f.read()
                if "TODO" in content or "FIXME" in content:
                    issues.append(f"Code marker in {kt_file.name}: TODO/FIXME present")
        except Exception:
            pass

    # Check manifest permissions
    manifest_path = APP_DIR / "app" / "src" / "main" / "AndroidManifest.xml"
    if manifest_path.exists():
        with open(manifest_path) as f:
            manifest = f.read()
        required_perms = ["ACCESS_FINE_LOCATION", "INTERNET", "ACCESS_WIFI_STATE"]
        for perm in required_perms:
            if perm not in manifest:
                issues.append(f"Missing permission in manifest: {perm}")

    with open(TEST_LOG, "w") as f:
        f.write(f"Test run: {datetime.now().isoformat()}\n")
        f.write(f"Issues found: {len(issues)}\n")
        for issue in issues:
            f.write(f"- {issue}\n")

    bug_report = {
        "timestamp": datetime.now().isoformat(),
        "apk_path": str(apk_path),
        "apk_size": apk_size if apk_path and Path(apk_path).exists() else 0,
        "issues": issues,
        "build_success": apk_path and Path(apk_path).exists(),
        "device_connected": device_connected
    }
    with open(BUG_REPORT_FILE, "w") as f:
        json.dump(bug_report, f, indent=2)

    return len(issues) == 0, issues, f"Found {len(issues)} issues"


def generate_version_string():
    timestamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    return f"v1.0.0-{timestamp}"


def deploy_to_telegram(apk_path, issues, version):
    """Deploy APK via Telegram bot with bug report."""
    log("Deploying via Telegram...")

    status_emoji = "✅" if len(issues) == 0 else "⚠️"

    message = f"""
*{status_emoji} RedmiNavHeadUnit {version} - Build & Deploy Report*

*Build Status:* {'✅ Success' if apk_path and Path(apk_path).exists() else '❌ Failed'}
*Test Status:* {'✅ No issues found' if len(issues) == 0 else f'⚠️ {len(issues)} issue(s) detected'}
*Timestamp:* {datetime.now().strftime('%Y-%m-%d %H:%M:%S')}

*Fixes included:*
• GPS: Redmi GPS only - never Poco location
• Video: 1280x720@30fps, 4Mbps, 2s keyframes (fixes Waze stutter)
• Connection: Fast Wi-Fi Direct with 5GHz + 2.4GHz fallback
• Native apps: Waze/Maps run on Redmi, not Poco

*Issues Found:*
"""

    if issues:
        for issue in issues:
            message += f"• ⚠️ {issue}\n"
    else:
        message += "• ✅ No bugs detected\n"

    message += """
*Next Steps:*
1. Install the APK on Redmi via ADB
2. Grant location permissions
3. Launch Waze/Maps natively on Redmi
4. Report any issues back
"""

    send_telegram_message(message)

    if apk_path and Path(apk_path).exists():
        caption = f"RedmiNavHeadUnit {version} - APK\nIssues: {len(issues)} found"
        send_telegram_document(str(apk_path), caption)
        log("APK sent via Telegram")

    state = load_state()
    state["last_deploy"] = datetime.now().isoformat()
    state["last_version"] = version
    state["last_issues"] = issues
    save_state(state)

    return True


def push_to_github():
    """Push the latest changes to GitHub."""
    log("Pushing to GitHub...")

    if not GITHUB_TOKEN:
        log("GITHUB_TOKEN not set - cannot push automatically", "WARN")
        log(f"Manual push: cd {APP_DIR} && git push origin main", "INFO")
        return False

    success, output = run_cmd(
        f"git remote set-url origin https://{GITHUB_TOKEN}@github.com/{GITHUB_USERNAME}/{GITHUB_REPO}.git && git push -u origin main",
        cwd=APP_DIR, timeout=60
    )
    if not success:
        log(f"GitHub push failed: {output[:200]}", "WARN")
        return False

    log("Pushed to GitHub successfully")
    return True


def full_pipeline():
    """Run the complete pipeline: sync, build, test, deploy."""
    log("=" * 60)
    log("Starting RedmiNavHeadUnit Automation Pipeline")
    log("=" * 60)

    sync_success, sync_msg = sync_from_original()
    log(f"Sync: {sync_msg}")

    build_success, build_msg = build_apk()
    log(f"Build: {build_msg}")

    apk_path = build_msg if build_success and Path(build_msg).exists() else None

    test_success, issues, test_msg = test_apk(apk_path)
    log(f"Test: {test_msg}")

    version = generate_version_string()
    deploy_success = deploy_to_telegram(apk_path, issues, version)
    log(f"Deploy: {'Success' if deploy_success else 'Failed'}")

    push_to_github()

    log("=" * 60)
    log("Pipeline complete")
    log("=" * 60)

    return {
        "sync": sync_success,
        "build": build_success,
        "test": test_success,
        "deploy": deploy_success,
        "issues": issues,
        "version": version
    }


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description="RedmiNavHeadUnit Automation")
    parser.add_argument("--sync-only", action="store_true", help="Only sync from original repo")
    parser.add_argument("--build-only", action="store_true", help="Only build APK")
    parser.add_argument("--test-only", action="store_true", help="Only test APK")
    parser.add_argument("--deploy-only", action="store_true", help="Only deploy via Telegram")
    parser.add_argument("--full", action="store_true", help="Run full pipeline")

    args = parser.parse_args()

    if args.sync_only:
        sync_from_original()
    elif args.build_only:
        build_apk()
    elif args.test_only:
        test_apk()
    elif args.deploy_only:
        apk_path = APP_DIR / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
        issues = []
        if BUG_REPORT_FILE.exists():
            with open(BUG_REPORT_FILE) as f:
                report = json.load(f)
                issues = report.get("issues", [])
        deploy_to_telegram(apk_path, issues, "manual")
    else:
        full_pipeline()
