# Telegram Media Backup

Android app plus a small Node.js relay that keeps the Telegram bot token and channel ID on Render instead of storing them in the APK or typing them into the phone.

The app only uploads after the device user explicitly enables consent and grants Android media access. It only sees files Android makes accessible to it.

## Deploy the private Telegram relay on Render

1. In Render, choose **New > Blueprint** and connect this repository. Render detects `render.yaml` and creates the `telegram-media-backup-relay` web service. The blueprint uses `server/` as its root directory.
2. Before deploying, create a unique device key on a trusted computer: `openssl rand -hex 32`. This produces 64 hex characters. Keep it private.
3. In the Render service's **Environment** settings, set these three values, then save and redeploy:
   - `TELEGRAM_BOT_TOKEN`: the token from BotFather.
   - `TELEGRAM_CHANNEL_ID`: the private channel ID, normally beginning `-100`.
   - `DEVICE_API_KEY`: the random 64-character key you generated.
4. Add the bot to the channel and allow it to post messages.
5. After deployment, open `https://YOUR-SERVICE.onrender.com/health`. It should report `"ok": true`. Do not send secrets to GitHub, commit them to this repo, or paste them into chat.

Only the Render server reads the Bot Token and Channel ID. The Android app sends media to your Render service over HTTPS with the device key; the relay forwards it to Telegram. Anyone with the device key can use the relay, so keep it private and rotate it in Render if exposed. The relay limits uploads to Telegram's 50 MiB Bot API limit.

Render's free web services may sleep while idle. The first upload after a sleep can take longer or time out; retry after the service wakes. Render plan availability and sleep behavior may change.

## Configure the Android app

1. Download/install the APK built from this repository.
2. Enter the Render service base URL (for example `https://your-service.onrender.com`) and the exact `DEVICE_API_KEY` from Render.
3. Tap **Save Render settings**, or enable the consent checkbox to save the settings and request Android media permissions.
4. Grant Android photo/video access. Android 14+ may offer access to selected media only. Use **Back up now** to start a scan.

The access key is encrypted on-device with Android Keystore. The app does not need the bot token or channel ID. The app shows server/Telegram error messages in its status; a wrong device key, missing Render settings, invalid bot token, or bot without channel posting permission will fail visibly.

## What the app does

- Uses scoped media permissions (Android 13+: images/videos; Android 14+: selected-media access; Android 12L and earlier: read-storage). No all-files permission.
- Uses WorkManager for network-constrained background runs (Android controls the exact timing; periodic work is not guaranteed to run every 15 minutes) and a media observer while the app is open.
- Deduplicates accessible media, tracks upload state, displays progress, and supports retries.
- Uses HTTPS for phone-to-Render and Render-to-Telegram traffic.
- Does not recover permanently deleted media. It can only upload copies currently accessible through Android.

Telegram Bot API uploads are limited to 50 MiB per file. Android battery/network rules and a sleeping Render free service can delay background backups. If an upload is interrupted after Telegram receives it but before the app records success, the app may require manual retry; check the channel first to avoid a duplicate.

## Build and install

Open the repository in Android Studio and build **Build > Build Bundle(s) / APK(s) > Build APK(s)**, or run `./gradlew assembleDebug` with Android SDK Platform 35 installed. The GitHub Actions workflow builds and signature-verifies a debug APK named `backup.apk`; download it from the `backup-apk` artifact of the latest successful **Build Android backup APK** workflow run (artifacts expire after 14 days).

Install the APK (not the source ZIP) from Android's Downloads/Files app. If prompted, enable **Install unknown apps** for that app. If Android reports a signing conflict with an older APK, uninstall the old app and install this one. For a release APK, use Android Studio's **Build > Generate Signed Bundle / APK** and keep your signing key private.
