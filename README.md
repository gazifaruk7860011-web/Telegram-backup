# Telegram Media Backup

An Android app that uploads photos and videos visible through Android's MediaStore to a Telegram channel, only after the device user saves the bot/channel settings and explicitly enables backup.

The launcher has a simple built-in media-backup icon. The user-provided photo was not available as a project image file, so it is not embedded.

## What it does

- Uses Android's scoped media permissions (images and videos on Android 13+, selected-media access on Android 14+, and read-storage permission only on Android 12L and earlier). It does not request all-files access.
- Stores the bot token encrypted with an AES-GCM key held in Android Keystore. The channel ID is stored in app-private preferences. Neither is included in source or logs.
- Scans accessible MediaStore items, deduplicates by media ID, size, and modification time, and tracks upload state locally.
- Runs network-constrained background work every 15 minutes or more (Android controls the actual schedule), plus an on-device media-change observer while the app is open. WorkManager retries transient network/Telegram failures; the app has a manual retry button for failed items.
- Uploads as Telegram documents, with foreground upload notification/progress.

## Telegram setup

1. Create a bot with Telegram's official BotFather and keep its token private.
2. Add the bot as an administrator/member allowed to post in your private channel.
3. Find the channel's numeric ID (typically starts with `-100`) using a trusted method. A public channel username such as `@name` can also be used.
4. Install and open the app, enter the token and channel ID, then tap **Save credentials** or turn on the consent checkbox to save both automatically.
5. Read the consent text, turn on automatic backup, and grant the requested photo/video access. Android 14+ may offer selected photos/videos; only those items will be visible to the app. Notification permission is requested separately where supported.

Credentials are entered at runtime in the installed app and are never compiled into the APK; this keeps the token out of source, Git, and build artifacts. The app does not upload until the device user explicitly enables consent. Turning backup off stops future work; **Turn off backup and remove saved token** also deletes the locally encrypted token.

## Build in Android Studio

1. Open this project directory in current Android Studio.
2. Install Android SDK Platform 35 and a compatible Android Gradle Plugin/Gradle version if prompted; sync the project.
3. Select **Build > Build Bundle(s) / APK(s) > Build APK(s)**. The debug APK is under `app/build/outputs/apk/debug/`.

The project targets API 35, has minimum API 23, and uses Java 17. From a terminal with Android SDK Platform 35 installed, run `./gradlew assembleDebug` (Windows: `gradlew.bat assembleDebug`).

## Build a signed APK

In Android Studio, choose **Build > Generate Signed Bundle / APK > APK**, create or select a keystore, select the release build variant, then complete the signing wizard. Keep the keystore and passwords private and backed up separately; never commit signing keys.

## Downloading the CI APK

The GitHub Actions workflow builds and verifies an installable, debug-signed APK on pushes to `main`. Download the `backup-apk` artifact from the latest successful **Build Android backup APK** run; it contains `backup.apk` and is retained for 14 days. This debug APK is for personal testing, not Play Store distribution; use Android Studio's signed-release flow for a release key you control. If Android reports a signature conflict from an older differently-signed copy, uninstall that copy first, then install the new APK.

To install manually, download the APK (not the project ZIP), open it in Android's Downloads/Files app, and allow that app to **Install unknown apps** if Android asks. The setting is per installer app and can be disabled again afterward.

The build workflow does not read GitHub secrets. Do not put the bot token in a GitHub Actions secret expecting it to configure the app: the APK deliberately contains no credentials. Enter the token and channel ID in the installed app, then explicitly enable backup.

## Important limits and recovery

- Telegram's hosted Bot API currently limits bot file uploads to 50 MiB. Larger media is recorded as failed with an explanation and cannot be uploaded through this endpoint.
- Uploads require network access, valid bot/channel settings, and permission for the bot to post. Android battery/network policies can delay background runs.
- The app backs up media currently accessible in MediaStore. It cannot restore files deleted before upload or recover permanently deleted media. It can only upload copies that remain accessible or are otherwise restored and indexed by Android.
- Deduplication prevents repeat uploads during normal operation. If Android terminates an upload after Telegram accepts the file but before the app records success, the app flags the interrupted item for manual review rather than silently retrying; manually retrying such an item could create a second Telegram copy.
- Uploaded files remain in Telegram if backup is later disabled. Manage Telegram-side retention separately.

## Privacy

Media is sent directly from the device to Telegram over HTTPS; the app does not copy media to another server. The local database stores MediaStore URIs, names, sizes, timestamps, status, and errors. Android permission revocation limits future access. Review your bot/channel access and Telegram's data handling before enabling uploads.
