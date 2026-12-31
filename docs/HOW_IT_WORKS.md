# How NetFlow monitors your phone's traffic

This document records the research behind NetFlow v2: how an Android app can observe the
network traffic of every other app without root, what it can and cannot see, how NetFlow turns
that into privacy alerts, and how the data is protected.

## 1. Capturing traffic without root

Android gives third-party apps one supported way to see other apps' packets: the
[`VpnService`](https://developer.android.com/reference/android/net/VpnService) API. When the
user grants VPN consent, NetFlow creates a TUN interface and the system routes the traffic of
every app (and most system components, including Google Play services) into it as raw IP
packets.

NetFlow does **not** send those packets to a remote VPN server. It runs a small user-space
network stack on the phone:

```
 app socket ──► TUN (10.215.173.1 / fd66:6e66:6c77::1)
                 │  raw IPv4/IPv6 packets
                 ▼
        NetEngine event loop  ── inspects headers, DNS, TLS/QUIC ClientHello, cleartext HTTP
                 │  terminates TCP, relays UDP, forwards DNS
                 ▼
        protected socket (VpnService.protect) ──► the real Wi-Fi / mobile network
```

* **TCP** is terminated: NetEngine answers the app's TCP handshake itself and opens a normal
  socket to the real server only after the server accepted (so refused connections still look
  refused to the app). Data is copied between the two with full sequence, window and
  retransmission handling.
* **UDP** (including QUIC/HTTP-3) is relayed datagram by datagram through one connected socket
  per flow.
* **DNS**: the VPN announces a virtual resolver (`10.215.173.2`). Queries sent there are logged,
  checked against block rules, and forwarded to the real network's resolvers (or Cloudflare,
  Google or Quad9 if the user chooses).
* **IPv6**: IPv6 is always routed into the tunnel so it never bypasses monitoring. When the real
  network has no IPv6, the virtual resolver answers AAAA lookups with no addresses so apps use
  IPv4 straight away instead of first trying IPv6 and failing.
* **App attribution**: on Android 10+ `ConnectivityManager.getConnectionOwnerUid()` returns the
  UID that owns each connection (only the active VPN app may call it); on Android 8–9 the owner
  is read from `/proc/net`. The UID is mapped to an app with `PackageManager`, and system UIDs
  (Android System, Phone, Media, DNS resolver, Network Stack, ADB shell) get readable names.

Only one VPN can be active at a time, so NetFlow cannot run alongside another VPN app. The
alternatives (iptables/NFLOG, eBPF, tcpdump) all require root.

## 2. What NetFlow records

For every **connection** (TCP session or UDP flow):

| Field | Source |
|---|---|
| App (package, label, system/user) | owner UID lookup |
| Start, end, duration, last activity | engine clock |
| Protocol: TCP/UDP, IPv4/IPv6, detected app protocol (TLS, QUIC, HTTP, DNS, DoT) | packet headers, first bytes |
| Destination IP and port, source port | packet headers |
| Domain name | DNS answers (IP → name cache) |
| Server name (SNI), ALPN (h2, h3, http/1.1), TLS version, Encrypted Client Hello flag, JA4 client fingerprint | TLS ClientHello, or the QUIC Initial packet decrypted with its public Initial keys (RFC 9001) |
| Bytes and packets sent / received | engine counters |
| Screen on/off at start, Wi-Fi or mobile data | device state |
| Category and owner of the destination (advertising, analytics, AI, platform, CDN, cloud, DNS, social) | built-in domain intelligence |
| Blocked or allowed, close reason | policy and engine |

For every **DNS query**: app, domain, record type (A, AAAA, HTTPS, …), response code, answers,
CNAME chain, TTL, latency, upstream server, and whether the app bypassed the system resolver.

For every **unencrypted HTTP request**: method, host, path and query, User-Agent, content type
and length, header names, and any personal data found in it (stored **redacted**, never in full).

## 3. What NetFlow cannot see

* **The content of encrypted traffic.** HTTPS and QUIC are end-to-end encrypted. NetFlow sees
  *who* an app talks to, *when* and *how much*, but not URLs paths, request bodies, cookies or
  responses. Reading them would require TLS interception with a user-installed CA certificate;
  since Android 7 apps ignore user CAs unless they opt in, and apps such as YouTube and Google
  services pin their certificates, so interception would break them. It would also weaken the
  user's security, so NetFlow deliberately does not do it.
* **Hidden server names.** With TLS Encrypted Client Hello the SNI is a public front name; NetFlow
  flags these connections (`ECH`). When Android's Private DNS is set to a hostname, system DNS is
  encrypted to that resolver; NetFlow then names servers from SNI and shows a visibility notice.
  In automatic Private DNS mode NetFlow rejects the DNS-over-TLS probe so the system uses plain
  DNS that it can log.
* **Traffic that never enters a VPN.** Cellular voice calls and SMS, VoLTE/Wi-Fi-calling (IMS),
  tethering/hotspot clients, apps excluded from the VPN (only NetFlow itself) and a few
  privileged system components that bind directly to the physical network.
* **ICMP** (ping) is not relayed.

## 4. Privacy risk detection

All analysis runs on the device. Signals per connection are combined into alerts per app:

| Alert | Rule (defaults) | Severity |
|---|---|---|
| Large upload | ≥ 5 MB sent by one app within 5 minutes (threshold configurable) | Medium; High to unknown, tracker or AI hosts, or with the screen off |
| Background upload | ≥ 1 MB within 5 minutes while the screen is off | High |
| Upload to an AI service | ≥ 256 KB within 5 minutes to an AI/LLM API (OpenAI, Anthropic, Gemini, Copilot, …) | Medium |
| Personal data in cleartext | email, phone, card number, IMEI, advertising/device ID, location, credentials, auth token or session cookie in an unencrypted request | High |
| Cleartext traffic | first unencrypted HTTP request per app and host per day | Low |
| DNS bypass | app uses its own DoH/DoT resolver or a hardcoded DNS server | Low |
| Tracker activity | daily digest when an app contacts ≥ 5 tracker domains | Info |
| New-domain burst, data spike | periodic analysis against the app's own 7-day baseline | Medium |

A periodic job scores each app from 0 to 100 using its 7-day tracker share, AI uploads, PII
leaks, cleartext use, background uploads and new-domain bursts, and summarises the device risk.
These are transparent heuristics, not a trained model.

Users can block an app, block a domain (DNS answers 0.0.0.0/:: and connections are reset), block
trackers per app, block an app while the screen is off, and mark domains as trusted.

## 5. Protecting the logs

* The log database is encrypted with SQLCipher (AES-256). Its random 256-bit key is wrapped by a
  non-exportable AES-GCM key in the Android Keystore and never leaves the device.
* Logs are excluded from cloud backup and device-to-device transfer.
* Personal data found in cleartext traffic is stored only as redacted samples.
* NetFlow excludes itself from its own VPN and makes no network connections of its own.
* Optional app lock (biometric or device credential) protects the app and blocks screenshots.
* Retention is configurable; clearing data deletes logs, alerts and statistics.

## 6. Performance and battery

* One event-loop thread with a NIO selector owns all sessions; it sleeps until a socket, the TUN
  reader or a timer needs it, so an idle phone costs almost no CPU.
* Headers are parsed in place and buffers are pooled, so there is no per-packet garbage.
* A 10 000-byte TUN MTU lets apps send large TCP segments, cutting per-packet work.
* Database writes are batched every ~2 seconds in one transaction; dashboards read hourly
  aggregates instead of scanning raw logs.
* Measured on an Android emulator: downloads through NetFlow run at 90–94% of the speed without
  it, uploads at full speed, and an idle phone costs the engine about 0.06% of one CPU core.
* The VPN service runs as a `specialUse` foreground service (Android's `dataSync` type is limited
  to 6 hours a day on Android 15+), shows live totals in its notification, supports always-on VPN
  and restarts after reboot or app update when enabled.

## 7. Current limitations

* DNS sent over TCP is relayed but not logged as DNS events; DNS sent by an app to a hardcoded
  server is logged but not blocked (connection rules still apply).
* Compressed (gzip) and binary request bodies are not scanned for personal data.
* The domain catalogue (about 590 suffixes and 118 resolver addresses) is compiled into the app and
  updates with app releases.
* NetFlow cannot run at the same time as another VPN app.

