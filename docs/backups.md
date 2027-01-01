# Nuvora backups

## Dashboard

Only the server administrator can open **Backups**. Configure HTTPS and persistent storage before using it. The server stores archives under NUVORA_HOME/backups. Compose mounts the backups volume there. Replicate verified copies off the server and keep the passphrase separately.

Choose **Create backup**, then select a profile or **All profiles**. Save settings, personal lists, activity and connections with a unique 12–256 character passphrase. The same rules apply to manual, scheduled and pre-restore recovery copies.

- **Settings** saves profile preferences, policies, channel edits and custom groups. All-profile settings also save regular logins, their import rights, disabled state, device and playback limits, profile grants, inherited defaults and templates.
- **Lists** saves the watchlist and personal collections. **Activity** saves favorites, playback positions, watched episodes, Live TV history, Direct checkpoints and retained progress.
- **Connections** saves provider definitions, schedules and assignments. Turn on **Include private connection addresses and credentials** to reconnect on another server. The provider vault keeps its separate passphrase. By default, a restore can reassign matching connections and you must relink missing ones.
- Archives exclude playlists, media URLs, catalogs, programme listings, downloaded artwork and search indexes. User choices can include a title or episode label and an opaque identifier. Keep original files for any manual imports. Passwords for Nuvora logins, PIN verifiers, sessions, device registrations, recordings and the server media key stay out.

Use **Create and download** for a manual file. Choose **Set schedule** under **Automatic backups** to select sections and a passphrase for all profiles. Use the [visual schedule builder](../README.md#schedule-playlist-and-guide-updates). For example, choose **Hours → One value** and set 04. Under **Day of month → Pick several**, select 1 and 15. Leave minutes at 00 and the other fields at **Any**. The backup will run at 04:00 on the first and fifteenth of each month. Check the time zone and upcoming runs. **Save schedule** makes an initial backup immediately. The server checks at startup and once a minute, catches up once after downtime and waits an hour to retry failures. The defaults are daily and seven successful copies. The service stores the derived schedule key wrapped under the server media key. Failed writes leave earlier files in place. Only automatic files count toward retention. Preserve the media key separately and continue taking database backups for complete deployment recovery.

Under **Saved backups**, choose **Delete** and confirm the type and timestamp to remove a single server copy. Downloaded copies remain. Turning off automatic backups leaves existing files in place.

## Restore

1. Choose **Restore** for a saved file or **Restore from file** for a download. Enter the passphrase and select **Preview import**. Older backups show which library data will be skipped. The original file stays unchanged.
2. Review each identity or name match. Confirm new profiles and set a new PIN for each protected profile without a destination PIN. A full Settings restore requires a new password for each missing regular login. Those users receive their saved profile rights. Existing logins keep their passwords and limits. Map existing logins explicitly to apply rights. Profile-only transfers always require explicit mapping. Restore never grants administrator privileges.
3. Select sections and choose **Merge** or **Replace**. Replace clears the selected sync records and pending changes. Both preserve current playlists and catalogs. Restore creates an encrypted all-profile recovery copy first, ends affected playback grants and resets affected sync epochs. Sync your devices first to avoid losing unsent edits.
4. Each enabled, assigned connection that supports server imports gets one background job, including shared connections. Check pending work on **Backups**. Retry failed jobs in **Connections**. Direct catalogs download on the device. Unmatched personal changes wait for a matching import or episode expansion. Reimport local files separately. Confirm your sources and progress before retiring the recovery copy.

Nuvora Server streams rows from PostgreSQL, encrypts them as they arrive and publishes only a finished file. Manual, scheduled and recovery exports, saved previews, restore and file uploads share an **8 GiB encoded archive limit**. Set `NUVORA_BACKUP_LIMIT_MIB` to an integer from 1 to 65536 before starting the server to change it. The Dashboard reports the configured limit when a file is too large. Its downloads use browser attachments and its uploads stream the selected file once. Legacy JSON file fields and JSON downloads are limited to 128 MiB.

An uploaded file belongs to the administrator session for 15 minutes. Closing the editor discards it. If the session or upload expires, select the file and preview again. A failed restore leaves the existing database intact. Keep the recovery file and its passphrase until the restored library has been checked.

### Sizing and recovery

- Allow room on the backup volume for the upload, twice the encoded file size in scratch space and an all-profile recovery copy. The server checks free space before staging and keeps a 64 MiB reserve when checking writes. Other filesystem users can still exhaust space. Free space and retry on HTTP 507. A failed or interrupted transfer cannot publish a partial archive.
- Archive size depends on changes and connection count. PostgreSQL stores unresolved personal references until a matching source returns. Allow room for fresh imports, indexing and transaction logs.
- Configure reverse proxy request sizes and timeouts for the largest upload and the full restore duration. Disable response buffering for attachment downloads where practical. Keep a separate database and media-key backup. The server verifies the authentication tag before parsing payloads, stages encrypted batches and processes one archive job at a time. Profile metadata and individual records must still fit in memory.

## Archive formats

A .nuvora file is unwrapped Base64 of the eight ASCII bytes Nuvora01, 16 random salt bytes, a fresh 12-byte nonce, AES-256-GCM ciphertext and a 16-byte authentication tag. The header is authenticated as additional data. PBKDF2-HMAC-SHA256 derives 32 bytes from the passphrase with 600,000 iterations. Nuvora Server writes UTF-8 JSON version 3 with kind server. It also reads server versions 1 and 2. Android Offline writes version 2 with kind offline and also reads offline version 1. Each mode rejects files from the other mode and unknown versions.

## Android Offline mode

Open **Settings → Backups and restore** while using Offline mode. Connected users need the server administrator for configuration exports. Offline and Dashboard files use separate payloads and must be opened in their original mode.

- **Choose backup folder** grants Android access to a folder. Choose persistent storage that you can reach from a replacement device. Manual copies otherwise use app storage and disappear on uninstall. Some TVs have no system folder picker.
- **Create backup** saves the open profile. Select Settings, Lists, Activity and Providers. A 12–256 character passphrase is required. Include private connection addresses and credentials to refresh linked sources on another device. [Provider transfer restrictions](providers.md#android-provider-transfer) apply. Back up each offline profile separately.
- **Automatic backups** requires a selected folder. The first copy runs immediately. The defaults are daily with seven successful automatic copies. Use the same visual controls as the Dashboard. Select **Add rule** for a different time at weekends. Existing intervals are preserved until you save a replacement. Set retention to 1–90 copies. Android checks overdue work when the app starts and requests periodic background checks, as often as every 15 minutes for clock schedules. Power management, unavailable storage or revoked access can delay work. Check the last successful time. Manual and recovery copies are retained separately.
- **Delete a backup** removes the selected file after confirmation. **Use app storage** stops automatic backups and detaches the selected folder. Files in the folder are kept.
- **Restore from folder** lists .nuvora files. Enter the passphrase, review sections and choose **Merge** or **Replace**. Replace clears selected lists and resume data. Both keep your library and the current profile’s PIN. Personal changes are matched by fingerprint after reimport. Eligible linked M3U and Xtream sources refresh in the background when Android allows network work. Failed work remains encrypted for retry. The app writes a recovery copy before applying changes.
- Offline files are limited to 32 MiB encoded. Recordings, hardware settings, device-specific overrides and Android storage grants stay on the original device. Reconnect local folders and manually imported files on a new device.

Activity backups include the saved title, episode identifiers and playback position. Artwork links, logos, synopses, ratings, runtime and genre labels stored with a resume point stay on the device. Restored progress can be used before the receiving device reloads those details.

## Server migration details

Managed Stalker Portal registrations require Connections and encrypted private credentials. Confirm that the provider permits the destination server to use the registration. Registrations saved by the separate Android playlist importer stay on that device.

Groups and templates match by name. Create the corresponding appearance group first for an individual profile restore. Full encrypted connection exports preserve automatic assignment to future profiles for newly restored connections. An individual profile export restores only that profile’s assignment. Existing connection identities keep the current server credential. New credentials are sealed with the receiving server’s key.

## Customization

Settings include custom themes, Home rows, navigation, guide preferences and remote mappings. Startup channels and shortcuts require matching source identifiers. Check them after importing sources. Background image files and last tuned stations stay on the original device.
