# Google Play policy compliance

**Last updated: 2026-12-31** — applies to NetFlow 2.0 (versionCode 2, targetSdk 36).

## 1. Declarations to complete in Play Console

| Declaration | What to state |
|---|---|
| **VpnService** | Core functionality is an on-device network monitor and firewall. The VPN is local: traffic is relayed to the device's own network, never to a remote server, and is not used for ads, data collection or traffic manipulation beyond the user's own block rules. |
| **Foreground service: `specialUse`** | Subtype in the manifest (`PROPERTY_SPECIAL_USE_FGS_SUBTYPE`) explains the use. `dataSync` is not suitable: it is limited to 6 h per day on Android 15+, and `systemExempted` is reserved for system apps. The service runs only while the user has monitoring on, with an ongoing notification and a Stop action. |
| **`QUERY_ALL_PACKAGES`** | Required to attribute every connection to the app that made it (UID → package and label). Package visibility filtering would otherwise hide most apps. |
| **Data safety form** | No data collected or shared. All processing on device; data encrypted at rest; user can request deletion in-app. |

## 2. Prominent disclosure and consent

The onboarding screen explains, before the system VPN dialog is shown, that NetFlow uses a local
VPN, inspects the metadata of every app's connections on the device, never uploads anything and
stores the log encrypted. Monitoring starts only after the user taps **Start monitoring** and
accepts the system dialog. The notification permission is requested afterwards and is optional.

## 3. Permissions

`INTERNET`, `ACCESS_NETWORK_STATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`,
`POST_NOTIFICATIONS`, `QUERY_ALL_PACKAGES`, `RECEIVE_BOOT_COMPLETED` (opt-in auto start),
`USE_BIOMETRIC` (opt-in app lock). Usage access and `CHANGE_NETWORK_STATE` were removed in 2.0.

## 4. User data

* Logs are stored only on the device, encrypted with SQLCipher; the key is wrapped by the Android
  Keystore. Backups and device transfers are disabled for app data.
* Personal data found in cleartext traffic is stored only as redacted samples.
* No third-party SDKs; the app makes no network requests of its own.
* Privacy policy: `docs/privacy-policy.html` (hosted) and the in-app Privacy Policy screen.

## 5. Release checklist

- [ ] VPN starts, the key icon appears, and every app's traffic still works (browser, YouTube,
      messaging, Play Store downloads, push notifications after 30 min idle).
- [ ] Connections are attributed to the right apps, including Google Play services and Android
      System; DNS queries appear with answers; TLS/QUIC connections show server names.
- [ ] Throughput with monitoring on is close to off; idle CPU near zero; no ANRs.
- [ ] Monitoring survives screen-off for several hours; always-on VPN and start-on-boot work.
- [ ] Revoking VPN permission (or starting another VPN) stops the service and updates the UI.
- [ ] Alerts fire for a large upload, a cleartext request with an email address, and an upload to
      an AI API; notifications are rate-limited.
- [ ] Block app / block domain take effect immediately; unblock restores access.
- [ ] Export (CSV/JSON) and Clear all data work; app lock protects them.
- [ ] Database file is unreadable without the app (`sqlite3` reports "file is not a database").
