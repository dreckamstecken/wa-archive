# WA Archive — Android app for archiving WhatsApp chats & media

Open-source backup companion for Android. Scans WhatsApp media via MediaStore and syncs it to
one or more backup targets (Nextcloud/WebDAV first, then SMB, SFTP, USB, S3).

## Status

🚧 Prototype — first milestone is the WebDAV/Nextcloud target.

## Roadmap

- [ ] Media scan via MediaStore (photos, videos, voice notes, documents)
- [ ] WebDAV target implementation (Nextcloud + generic WebDAV)
- [ ] Upload queue with duplicate detection (hash-based)
- [ ] Restore flow (copy archive back to a new device)
- [ ] Chat export zip parser (archive texts as well)
- [ ] Additional targets: SMB, SFTP, USB-C storage, S3/MinIO
- [ ] F-Droid release

## Notes for contributors

- Kotlin + Android SDK. No Google services required.
- `BackupTarget` interface is the extension point — new destinations implement it, nothing else changes.

## License

GPL-3.0