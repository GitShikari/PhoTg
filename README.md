# PhoTg

An Android gallery app that backs up your photos and videos to a private Telegram group.

- Each device gets its own Telegram supergroup, which you name after logging in. The device model is the default name.
- Each folder (e.g. `DCIM/Camera`) becomes a **forum topic** in that group.
- Files are uploaded as **documents**, so Telegram keeps the originals uncompressed. Each one carries a built-in 320px preview.
- Every caption holds the file's metadata (`#photg`, SHA-256, path, date taken, size, MIME type). After a reinstall or on a new phone, PhoTg reads the captions back to rebuild the library. It matches local files by hash, so nothing is uploaded twice.
- Files that are only on Telegram appear as thumbnails and are downloaded when you tap them.
- PhoTg never deletes anything from Telegram. "Free up space" removes only local copies that are already backed up.

## Build

Requirements: JDK 17+ and the Android SDK (platform 35).

```bash
cp .env.example .env          # then fill in API_ID / API_HASH from https://my.telegram.org
./scripts/fetch-tdlib.sh      # downloads prebuilt TDLib native libraries
./gradlew assembleDebug       # APK: app/build/outputs/apk/debug/app-debug.apk
```

> The API ID and hash are compiled into the APK. Don't publish APKs built with your own credentials.

## Stack

Kotlin · Jetpack Compose · [TDLib](https://github.com/tdlib/td) (prebuilt by [up9cloud/android-libtdjson](https://github.com/up9cloud/android-libtdjson)) · Room · WorkManager · Coil

## Sync behaviour

| Setting | Default |
|---|---|
| Only sync while charging | On (manual "Sync now" ignores it) |
| Auto-sync new media | On (fires shortly after new media appears; a full check also runs every 6 hours) |
| Deleting on phone deletes on Telegram | Never |
