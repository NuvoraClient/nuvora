# Nuvora backups

## Dashboard

Only the server administrator can open **Backups**. Configure HTTPS and persistent storage before using it. The server stores archives under NUVORA_HOME/backups. Compose mounts the backups volume there. Replicate verified copies off the server and keep the passphrase separately.

Choose **Create backup**, then select one profile or **All profiles**. Select settings, lists, activity, providers and library as needed. Use a unique passphrase of 12–256 characters. Private media links, source artwork URLs and provider vaults require explicit opt-in. The vault retains its own passphrase. Media files, programme caches, recordings, sign-in credentials and device registrations stay out. A backup without private links can update matching activity but cannot rebuild playable sources on a clean server.

Use **Create and download** for a manual file. Choose **Set schedule** under **Automatic backups** to select sections and a passphrase for all profiles. Choose **Regular interval** for a gap of 1–30 days, **At a set time** for specific days and a local time, or **Hourly** for a minute within each hour. Choose the active days and time zone, then check the next run. **Save schedule** makes an initial backup immediately. The server checks at startup and once a minute, catches up once after downtime and waits an hour to retry failures. The defaults are daily and seven successful copies. The service stores the derived schedule key wrapped under the server media key. Failed writes leave earlier files in place. Only automatic files count toward retention. Preserve the media key separately and continue taking database backups for complete deployment recovery.

Under **Saved backups**, choose **Delete** and confirm the type and timestamp to remove a single server copy. Downloaded copies remain. Turning off automatic backups leaves existing files in place.

## Restore

Use a disposable installation to rehearse restore. Review profile matches by stable identity or name. Confirm creation for missing profiles. Enter a new PIN for each protected profile without a PIN at the destination. With Settings selected, map any saved rights to an existing login or leave each mapping skipped. A mapping replaces that login’s rights on the target profile. Choose **Restore** beside a saved copy or **Restore from file** for a local .nuvora file. Enter the passphrase and select **Preview import**. Check the profile matches and counts, then select sections. Merge applies saved preferences and adds missing entries. Replace clears selected sync records and rebuilds the playlist library when private addresses are included. Back up activity together with the library. Restore ends affected playback grants, invalidates previous sync epochs and saves a recovery archive with the supplied passphrase. File import does not assign administrator privileges, create logins or restore session cookies.

Nuvora Server reads library and activity rows in batches of 128, encrypts the export as it goes and publishes the file only after the transaction succeeds. The server stops an export that would exceed 128 MiB encoded. The Dashboard uploads a local archive once. Saved copies stay on the server for preview and restore. An upload belongs to the current administrator session and expires after 15 minutes. Closing the editor discards it. If the session or upload expires, select the file and preview it again.

The [Rust candidate](rust-migration.md) keeps the same file format. It stages the decoded ciphertext and encrypted batches under the private backups directory. Reserve scratch space on that volume. It serializes archive processing and keeps the numeric ID maps in memory. Keep the beta 4 installation and its matching media key for rollback.


Allow space for the encrypted upload and recovery copy in the backup directory and for encrypted staging in the system temporary directory. The server verifies the archive before reading its records and processes large library and activity arrays in batches. Profile summaries, settings, connections and individual large values still need memory. Older integrations can submit the full JSON file field, which buffers the request. Split large installations by profile and section. Use a database backup for larger configurations. Configure the reverse proxy body limit and timeout for archive uploads. Treat exported files as private even after encryption.

## Archive formats

A .nuvora file is unwrapped Base64 of the eight ASCII bytes Nuvora01, 16 random salt bytes, a fresh 12-byte nonce, AES-256-GCM ciphertext and a 16-byte authentication tag. The header is authenticated as additional data. PBKDF2-HMAC-SHA256 derives 32 bytes from the passphrase with 600,000 iterations. The payload is UTF-8 JSON with version 2 (version 1 remains readable) and a kind identifying the source. Server archives hold a creation time, sections, secret inclusion flag and named profiles with typed records, enforced values and library tables. Version and origin checks precede import. Unknown versions fail closed.

## Android Offline mode

Open **Settings → Backups and restore** while using Offline mode. Connected users need the server administrator for configuration exports. Offline and Dashboard files use separate payloads and must be opened in their original mode.

- **Choose backup folder** grants Android access to a folder. Choose persistent storage that you can reach from a replacement device. Manual copies otherwise use app storage and disappear on uninstall. Some TVs have no system folder picker.
- **Create backup** lets you select Settings, Lists, Activity, Providers and Library. A 12–256 character passphrase is required. Leave private links off to exclude reusable credentials. For a playable replacement library, include Library, Providers and Activity and explicitly include private links. [Provider transfer restrictions](providers.md#android-provider-transfer) also apply to Offline backups.
- **Automatic backups** requires a selected folder. The first copy runs immediately. The defaults are daily with seven successful automatic copies. Choose a 1–30 day interval or an hourly or daily time on selected days. Set retention to 1–90 copies. Android checks overdue work when the app starts and requests periodic background checks, as often as every 15 minutes for clock schedules. Power management, unavailable storage or revoked access can delay work. Check the last successful time. Manual and recovery copies are retained separately.
- **Delete a backup** removes the selected file after confirmation. **Use app storage** stops automatic backups and detaches the selected folder. Files in the folder are kept.
- **Restore from folder** lists .nuvora files. Enter the passphrase, review sections and choose **Merge** or **Replace**. Merge keeps playlists, updates matching activity and adds saved titles. Replace can rebuild playlists from private links and replace selected lists and resume data. Include Activity to replace a library with existing playback history or favorites. The app writes a recovery copy first. Use it if a provider or storage failure leaves settings partially applied.
- Offline archives contain version 1 JSON with kind offline, creation time, parts, private-link flag and the selected local data. Files are limited to 32 MiB encoded. Use smaller selections for large libraries. Media, recordings, programme caches, hardware settings and Android storage grants stay on the device. Refresh the guide after restoring.

Activity backups include the saved title, episode identifiers and playback position. Artwork links, logos, synopses, ratings, runtime and genre labels stored with a resume point stay on the device. Restored progress can be used before the receiving device reloads those details.

## Server migration details

Managed Stalker Portal registrations are included only with encrypted private credentials and the providers or library section. Confirm that the provider permits the destination server to use the registration. Test the connection and refresh its channels after restoring. Registrations saved by the separate Android playlist importer stay on that device.

All-profile settings include the server theme, legacy appearance groups and templates, and profile settings. Groups and templates match by name. Create the corresponding group first for an individual profile restore. Login permissions and account limits stay unchanged. Full encrypted provider exports preserve automatic assignment to future profiles for newly restored connections. An individual profile export restores only that profile’s assignment. Older archives restore without addon host rules. Include activity to replace playlists containing favorites or progress. A new sync epoch makes connected devices discard unsent edits and reload the restored state. Sync all devices before starting. Keep a separate database copy for full installation recovery.

## Customization

Settings include saved custom themes, Home rows, navigation and guide preferences. A server backup covering all profiles also includes the settings templates and inherited defaults. Rebuilding the server library remaps member shortcuts and startup channels to restored playlist and media IDs. Verify source availability after restoring. A saved row cannot grant provider access.

Earlier backups without custom layouts still use the saved row and tab order. Background image files and last tuned stations stay on the original device. Remote mappings follow the profile. Include private links explicitly to back up assigned connection credentials. Include Activity to save Direct playback checkpoints and retained progress from detached sources. Rebuilding the same Direct service from its encrypted backup preserves its identity and group preferences. Each Android device downloads the catalog again as needed. Existing connection identities keep the current server credential. New connections are sealed with the receiving server’s key. Restore never creates logins. Review grants and set fresh PINs during preview. Channel formats and backup channels are remapped when the index is rebuilt.
