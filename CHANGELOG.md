# Changelog

All notable changes to NetFlow are documented here. Versions follow `versionName (versionCode)`.

## 2.0.0 (3) — 2026-12-31

NetFlow 2.0 is a rewrite of the capture engine, data layer and interface.

### Added
- User-space network engine: NIO event loop, terminating TCP proxy with flow control and
  retransmission, UDP and QUIC relay, virtual DNS resolver, IPv4 and IPv6.
- App attribution with `getConnectionOwnerUid` (Android 10+) and `/proc/net` (Android 8–9),
  readable names for Android system UIDs.
- Server names from TLS ClientHello and decrypted QUIC Initial packets; ALPN, TLS version, ECH, JA4.
- Cleartext HTTP request parsing and a personal-data scanner (email, phone, card, IMEI,
  advertising/device IDs, location, credentials, tokens, session cookies) storing redacted samples.
- Domain intelligence for ~590 advertising, analytics, AI, platform, social, CDN, cloud and DNS
  domains plus public resolver addresses.
- Privacy alerts: large and background uploads, uploads to AI services, personal data in
  cleartext, cleartext traffic, DNS bypass, tracker digests, new-domain bursts, data spikes.
- Per-app risk score with reasons and a 7-day privacy report.
- Block rules for apps, domains, trackers per app and screen-off traffic; trusted domains.
- Encrypted storage (SQLCipher with a Keystore-wrapped key), CSV/JSON export, retention settings.
- Redesigned interface: Home, Activity (connections and DNS), connection detail, Apps, app detail,
  Insights, Settings; single-step onboarding with prominent disclosure; biometric app lock.
- Quick Settings tile, always-on VPN support, start on boot and after updates.

### Changed
- Target and compile SDK 36; foreground service type `specialUse` (no 6-hour `dataSync` limit).
- Backups of network logs are disabled.

### Removed
- Hard-coded settings PIN, non-functional language picker, usage-access and change-network-state
  permissions.

## 1.0.1 (2) — 2026-03-01
- Closed-testing release of the first version.

## 1.0.0 (1) — 2026-03-01
- Initial internal-testing release.
