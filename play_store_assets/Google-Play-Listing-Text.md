# NetFlow — Google Play store listing

## App identity
**App name:** NetFlow: Privacy Network Monitor
**Short description (≤ 80 chars):**
See which apps talk to whom. Spot trackers and data leaks — all on your phone.

## Long description (≤ 4 000 chars)
**NetFlow** shows you, in real time, every network connection your apps make — and warns you
when one of them sends something it shouldn't. Everything happens on your phone: no account, no
cloud, no data ever leaves your device.

### What you can see
* **Every connection, every app** — including Android system services and Google Play services:
  the app, the server it contacted, the protocol (TLS 1.3, QUIC/HTTP-3, HTTP, DNS), and how much
  data went out and came in.
* **DNS log** — every domain your apps look up, with the answers.
* **Who is behind each server** — trackers, ad networks, analytics SDKs, AI services, cloud
  hosts and CDNs are labelled with the company that runs them.
* **Per-app history** — data sent and received, domains contacted, trackers, and a risk score.

### What NetFlow warns you about
* An app **uploading a large amount of data**, especially in the background or to an unknown server
* Data sent to **AI services** such as ChatGPT, Claude or Gemini APIs
* **Personal data in unencrypted traffic** — email addresses, phone numbers, locations, device
  IDs, passwords or tokens (shown redacted)
* Apps that **bypass your DNS**, use **cleartext HTTP**, or contact **many trackers**

### Take control
Block an app, block a domain, block trackers for one app, or cut an app off while the screen is
off.

### Private by design
* Local VPN only — your traffic goes straight to your own network, never through our servers
  (we have none).
* The log is stored **encrypted** (SQLCipher, key protected by the Android Keystore), excluded
  from backups, and deleted automatically after the period you choose.
* NetFlow cannot read the contents of encrypted (HTTPS) traffic and does not try to.
* Optional app lock with fingerprint, face or device PIN.
* No ads, no analytics, no third-party SDKs. Open source:
  https://github.com/AryanVBW/NetFlow

### Permissions
* **VPN service** — to see and relay your traffic locally.
* **Query all packages** — to show which app made each connection.
* **Notifications** — monitoring status and privacy alerts.

Support: aryanvbw@gmail.com
