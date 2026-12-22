<p align="center">
  <img src="docs/logo.svg" width="120" alt="WA Archive logo"/>
</p>

# WA Archive

Archive your WhatsApp chats and media — an open-source backup companion for Android.

WA Archive copies your WhatsApp media (photos, videos, voice notes, documents) to a backup
target of your choice and keeps it in sync. Restore to a new device at any time.
Works on all Android versions; built and tested with GrapheneOS, but no Google services required.

## Features

- **Media archive** — scans the WhatsApp media folder via the MediaStore API (no root needed)
- **Chat backup** — encrypted msgstore databases (chat history) are archived alongside the media
- **Multiple backup targets** *(planned)* — Nextcloud/WebDAV first, then SMB, SFTP, USB and S3
- **Duplicate detection** — known files are matched by URI and name+size, unchanged media is skipped
- **Automatic sync** — per-target schedule (hourly, daily or weekly at a chosen hour) in the background; per-target option to sync only over Wi-Fi
- **Progress UI** — sync progress shown in the app and as a notification; tap the notification to open the app

> Note: scheduled syncs run through WorkManager, so Android's Doze mode can defer them
> by minutes or hours on an idle phone. The exact hour is a best-effort hint, not a guarantee.

## Planned backup targets

| Target | Status |
|--------|--------|
| Nextcloud / WebDAV | 🚧 in progress (first prototype) |
| SMB/Samba share (NAS) | planned |
| SFTP/SSH server | planned |
| USB-C / local storage | planned |
| S3 / MinIO | planned |

## Architecture

The backup engine only knows a generic `BackupTarget` interface:

```kotlin
interface BackupTarget {
    suspend fun exists(remotePath: String): Boolean
    suspend fun upload(localPath: Path, remotePath: String)
    suspend fun download(remotePath: String, localPath: Path)
    suspend fun listRemote(remotePath: String): List<RemoteFile>
    suspend fun freeSpaceBytes(): Long?
}
```

Every destination (WebDAV, SMB, ...) is just an implementation of it, so several targets can be
used at the same time — each with its own job queue and error handling.

## Status

Early prototype phase. First milestone: scan WhatsApp media and upload to a WebDAV/Nextcloud server.

## Requirements

- Android 10+ (Scoped Storage — that's why it works without root)
- A Nextcloud or generic WebDAV server (for the first target)

## Tech stack

- Kotlin, Android SDK
- WebDAV client (Savvas/daav or jcifs-style custom client)
- Room for the local file/job database

## License

GPL-3.0 — see [LICENSE](LICENSE).

## F-Droid

Planned for first stable release: F-Droid needs a reproducible build (no proprietary
dependencies) — the current plan uses only open-source libraries, so it should be fine.