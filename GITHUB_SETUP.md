# RedmiNavHeadUnit — GitHub Actions Build Setup

Since your Lubuntu laptop cannot run Gradle/Android SDK, use **GitHub Actions** to build the APK automatically in the cloud.

## Step 1: Push Code to GitHub

On a machine with git (your Windows PC or the Lubuntu):

```bash
cd /tmp/RedmiNavHeadUnit
git remote add origin https://github.com/YOUR_USERNAME/RedmiNavHeadUnit.git
git branch -M main
git push -u origin main
```

This triggers the GitHub Actions workflow automatically.

## Step 2: Add GitHub Secrets

Go to your GitHub repo → **Settings** → **Secrets and variables** → **Actions** → **New repository secret**. Add:

| Secret Name | Value |
|-------------|-------|
| `TELEGRAM_TOKEN` | `9043994184:AAHGY91VjycrvdJY1PvbAsnRHjUN1XcI8Wo` |
| `TELEGRAM_CHAT_ID` | `5341310561` |

## Step 3: Trigger a Build

Either:
- **Push a new commit** to `main` (auto-triggers build), or
- Go to **Actions** tab → **"Build RedmiNavHeadUnit APK"** → **Run workflow** → enter version → **Run workflow**

## Step 4: Get the APK

After the workflow completes:
1. Go to the **Actions** tab → click on the completed run
2. Download the **RedmiNavHeadUnit-APK** artifact (`app-debug.apk`)
3. Or it will be sent directly to your Telegram bot

## Step 5: Install on Redmi

```bash
# On your Lubuntu laptop:
adb -s 657LOR89EMJNZHAA install -r app-debug.apk
adb -s 657LOR89EMJNZHAA shell pm grant com.redminav.headunit android.permission.ACCESS_FINE_LOCATION
```

## Step 6: Use the App

Open **RedmiNavHeadUnit** on the Redmi:

- **"Launch Waze on Redmi"** — Waze runs natively on Redmi with Redmi's GPS
- **"Launch Google Maps on Redmi"** — Google Maps runs natively on Redmi
- **"Start Projection to Poco"** — Projects Redmi screen to Poco via Wi-Fi Direct

## Step 7: Deploy via Telegram Bot

Send these commands to your Telegram bot (`t.me/randome_update_bot`):

| Command | What it does |
|---------|-------------|
| `/redmi_status` | Check app status |
| `/redmi_build` | Build APK (if Gradle available) |
| `/redmi_deploy` | Full pipeline: build + test + deploy |
| `/redmi_bugreport` | Show last bug report |
| `/redmi_help` | Show all commands |

The bot will send you the APK with a full bug report after every deployment.

---

## Files in the Project

```
/tmp/RedmiNavHeadUnit/
├── .github/workflows/build.yml    # GitHub Actions CI/CD
├── build.gradle                   # Project build config
├── settings.gradle                # Gradle settings
├── gradlew                        # Gradle wrapper
├── app/
│   ├── build.gradle               # App build config
│   └── src/main/
│       ├── AndroidManifest.xml    # App permissions & config
│       ├── res/
│       │   ├── layout/activity_main.xml
│       │   └── values/strings.xml, themes.xml
│       └── java/com/redminav/headunit/
│           ├── RedmiNavApplication.kt
│           ├── MainActivity.kt
│           ├── location/
│           │   ├── HeadunitGpsProvider.kt    # Redmi GPS only
│           │   ├── LocationHolder.kt         # GPS-only storage
│           │   └── GpsLocationService.kt
│           ├── video/
│           │   └── H264Encoder.kt            # 1280x720@30fps encoding
│           ├── connection/
│           │   ├── wifi/FastWifiDirectConnector.kt   # Fast connection
│           │   └── androidauto/AndroidAutoBridge.kt
│           └── nativeapps/
│               └── NativeAppLauncher.kt      # Launch Waze/Maps on Redmi
└── redminav_automation.py         # Local automation script
```

---

## What Each Fix Does

| Issue | Before | After |
|-------|--------|-------|
| Maps uses Poco location | `LocationHolder` accepted network/passive fixes | GPS_PROVIDER only — Redmi GPS exclusively |
| Waze stuttering | 2400×1080, variable 3–42 fps | 1280×720@30fps stable, 2s keyframes |
| Slow connection | Wi-Fi Direct re-formed every time (~30s) | 5GHz first + 2.4GHz fallback, persistent groups |
| Waze on Poco instead of Redmi | Projection from phone | Native launch on Redmi |

---

## Security Note

The Telegram bot token is stored as a **GitHub secret**, not in the source code. Never commit tokens to the repository.