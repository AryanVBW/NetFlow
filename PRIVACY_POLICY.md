# Privacy Policy for NetFlow

**Last updated: 2026-12-31**

NetFlow ("the App") is a privacy-first network monitor. It analyses your device's traffic on the
device itself. We (the developer) operate no servers and never receive any of your data.

## 1. How the App works

The App uses Android's `VpnService` API to create a **local** VPN interface. Your apps' traffic is
relayed on the phone to your real Wi-Fi or mobile network; it is never sent to a remote VPN or
proxy server. The App does **not** decrypt HTTPS or QUIC traffic.

## 2. Data stored on your device

The App keeps the following in an encrypted database inside its private storage, for the
retention period you choose (30 days by default):

* **Connection log** — which app connected, when and for how long, protocol, destination IP and
  port, destination domain and server name (from DNS and the unencrypted part of the TLS/QUIC
  handshake), TLS version, bytes and packets sent and received, whether the screen was on, and
  the network type.
* **DNS log** — domain names apps looked up, the record type and the answers.
* **Unencrypted HTTP requests** — method, host, path, user agent and content type. If such a
  request contains personal data (for example an email address or a location), only a redacted
  sample (e.g. `j•••@g•••.com`) is stored so the App can warn you; the full value is never stored.
* **Alerts, risk scores and hourly statistics** derived from the above.
* **Names of apps** that used the network (via `QUERY_ALL_PACKAGES`), to label the log.

None of this leaves your device. It is excluded from Android cloud backups and device transfers.

## 3. Data we never receive

We never collect, receive, sell or share your traffic, browsing history, DNS queries, IP
address, location, device identifiers, installed-app list, or any personal information. The App
contains no analytics, advertising, crash-reporting or other third-party SDKs and makes no
network requests of its own (it excludes itself from its own VPN).

## 4. Permissions

* **VPN service** (`BIND_VPN_SERVICE`) — capture and relay traffic locally (core function).
* **Query all packages** (`QUERY_ALL_PACKAGES`) — attribute each connection to the app that made it.
* **Foreground service** (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`) — keep monitoring
  running with a visible notification.
* **Notifications** (`POST_NOTIFICATIONS`) — the monitoring notification and privacy alerts.
* **Run at startup** (`RECEIVE_BOOT_COMPLETED`) — optional; resume monitoring after a reboot or
  update if you enable it.
* **Biometric** (`USE_BIOMETRIC`) — optional app lock.
* **Internet / network state** — relay traffic and detect the active network.

## 5. Security

The log database is encrypted with SQLCipher (AES-256). Its key is generated on the device and
wrapped by a non-exportable key in the Android Keystore. An optional app lock requires your
biometric or device credential and blocks screenshots of the App.

## 6. Your control

You can stop monitoring at any time, change the retention period, export your log to a file you
choose, and delete all logs in Settings → Data. Uninstalling the App deletes everything.

## 7. Children

The App is not directed at children under 13 and collects no data from anyone.

## 8. Changes

We will update this page and the "Last updated" date when the App's data handling changes.

## 9. Contact

aryanvbw@gmail.com · https://github.com/AryanVBW/NetFlow
