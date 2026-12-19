# Nuvora backups

## Dashboard

Only the server administrator can open **Backups**. Configure HTTPS and persistent storage before using it. The server stores archives under NUVORA_HOME/backups. Compose mounts the backups volume there. Replicate verified copies off the server and keep the passphrase separately.

Choose one existing account name or leave the name blank. Select settings, lists, activity, providers and library as needed. Use a unique passphrase of 12–256 characters. Private media links, source artwork URLs and provider vaults require explicit opt-in. The vault retains its own passphrase. Media files, programme caches, recordings, sign-in credentials and device registrations stay out. A backup without private links can update matching activity but cannot rebuild playable sources on a clean server.

Use **Create and download** for a manual file. **Schedule selected sections** makes an initial backup, then checks at startup and hourly. The defaults are daily and seven successful copies. The service stores the derived schedule key wrapped under the server media key. Failed writes leave earlier files in place. Only automatic files count toward retention. Preserve the media key separately and continue taking database backups for complete deployment recovery.

## Restore

Use a disposable installation to rehearse restore. Create matching accounts first. Match by username and confirm the intended identity, especially when migrating between servers. Choose the file, enter its passphrase, preview account matches and counts, then select sections. Merge applies saved preferences and adds missing entries. Replace clears selected sync records and rebuilds the playlist library when private addresses are included. Back up activity together with the library. Restore ends affected playback grants, invalidates previous sync epochs and saves a recovery archive with the supplied passphrase. File import does not assign administrator privileges, create logins or restore session cookies.

The server enforces a 128 MiB encoded file limit. Split large installations by account and section. Use a database backup for larger configurations. Configure the reverse proxy body limit and timeout for archive uploads. Treat exported files as private even after encryption.

## Format version 1

A .nuvora file is unwrapped Base64 of the eight ASCII bytes Nuvora01, 16 random salt bytes, a fresh 12-byte nonce, AES-256-GCM ciphertext and a 16-byte authentication tag. The header is authenticated as additional data. PBKDF2-HMAC-SHA256 derives 32 bytes from the passphrase with 600,000 iterations. The payload is UTF-8 JSON with version 1 and a kind identifying the source. Server archives hold a creation time, sections, secret inclusion flag and named accounts with typed records, enforced values and library tables. Version and origin checks precede import. Unknown versions fail closed.
