# Changelog

## Unreleased

- Established the Nuvora architecture, contributor workflow and ten-phase roadmap.
- Added the M3U parser, standalone mpv player and SQLite recent-file history.
- Added the Nuvora Server API, PostgreSQL migrations, roles, encrypted playlist addresses and versioned playback state.
- Added the browser player, Nuvora Dashboard, account setup, accessible library filters and cross-client resume.
- Added a PostgreSQL Compose deployment, Android Media3 player and SwiftUI AVPlayer targets.
- Added Nuvora Connect single-use codes and device session management.
- Added offline addon inspection, upgrade tests and a 100,000-channel database benchmark. Refreshing query statistics improved first searches after bulk imports.
- Added dark, light and OLED preferences with audited per-user theme locks, server-side enforcement and automatic restoration on unlock.
- Added the Kotlin HTTPS client, encrypted session storage and an Android contract test against Nuvora Server.
- Connected Android phone and TV screens to pairing, library search, favorites, managed themes and revision-aware playback progress.
- Added streamed Android M3U uploads with permission checks, destination confirmation and cancellation.
- Added audited Dashboard password resets for regular users with administrator verification and device sign-out.
- Added local owner password recovery with hidden terminal prompts, owner session revocation and an audit event.
- Added rotating device sessions, replay revocation, cross-tab coordination and encrypted Android renewal. Existing sessions retain their original expiry.
- Added local ownership transfer with password verification, atomic role changes, session revocation and an audit record.
- Added a server default theme, browser and Android inheritance controls and a confirmed administrator reset for a member’s theme.
- Added Dashboard appearance groups and independent browser and Android device themes. Administrator locks and resets cover all devices.
- Added active member sessions and audited single-device revocation to the Dashboard.
- Added locally generated browser QR pairing with account preview, explicit confirmation and protection against replacing an active session.
- Added a paginated administrator audit log with readable actions, actors, targets and redaction of unknown event data.
- Added audited per-member device limits for login and pairing. Browser and Android show managed limits. Request bodies now require the documented JSON types.
- Added versioned appearance templates with searchable member selection, review and atomic updates in the Dashboard.
- Added administrator copying of account theme preferences with a stale-source check and per-recipient audit events.
- Added server-side account search, status filters, sorting and pagination to the Dashboard.
- Added an administrator overview with process and disk usage, database size, signed-in accounts, devices and library totals.
- Added concurrent playback limits, expiring player reservations and Dashboard activity counts. Connected clients must now use `POST /media/{id}/playback` to obtain stream URLs.
- Added per-device player counts and confirmed remote playback stops for members and administrators without exposing viewing details.
- Added Android phone and TV device lists with active player counts, confirmed remote stops and sign-out of other sessions.
- Fixed Android replay after a completed stream so seeking back requires a fresh playback reservation.
- Added pairing code status and cancellation. The browser hides inactive codes and shows the remaining time.
- Added one-time pairing codes and locally rendered QR links on Android phones and TVs with countdown, replacement and cancellation.
- Added account and server confirmation before manual pairing on Android and the web. Back leaves the code unused.
- Added session names on Android and the web with read-only Dashboard labels. Restored player counts and timestamps in narrow browser device lists.
- Fixed Android HTTP 415 errors when starting and releasing playback. TV startup keeps the keyboard closed and pairing confirmation now receives focus.
- Added an opt-in Android TV hardware test with disposable accounts, generated HTTPS video and session restoration after process restart.
- Added a private Home API with recently saved resume points, favorites and recent imports.
