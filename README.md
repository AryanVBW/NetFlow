<p align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" width="96" alt="NetFlow icon" />
</p>

<h1 align="center">NetFlow</h1>

<p align="center">
  <b>See what your apps send — and where it goes.</b><br/>
  A privacy-first Android network monitor that runs entirely on your phone.
</p>

<p align="center">
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" />
  <img alt="Target SDK 36" src="https://img.shields.io/badge/targetSdk-36-informational" />
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white" />
  <img alt="Jetpack Compose" src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4" />
  <img alt="No trackers" src="https://img.shields.io/badge/trackers-none-success" />
  <img alt="MIT licence" src="https://img.shields.io/badge/licence-MIT-blue" />
</p>

<p align="center">
  <img src="docs/images/readme-hero.png" alt="NetFlow home, activity and connection detail screens" width="900" />
</p>

NetFlow uses Android's VPN API to see the traffic of every app on the device, including Android
system services and Google Play services. It relays that traffic itself, on the phone, and shows
you which servers each app talks to, how much it sends, and when something looks wrong: trackers,
uploads to AI services, unusually large or background uploads, and personal data sent without
encryption. There is no account and no server: nothing ever leaves your device.

## Features

**See everything your apps do on the network**
- Every connection with the app that made it (real app icons, readable names for Android system UIDs)
- Server names from DNS and from the TLS / QUIC handshake, so encrypted HTTPS and HTTP/3 traffic is still named
- Bytes and packets in each direction, protocol (TLS 1.3, QUIC, HTTP, DNS, DoT), port, IPv4/IPv6, Wi-Fi or mobile data, screen on/off
- DNS log with record types, answers, CNAME chains and latency
- Full details of unencrypted HTTP requests, with personal data detected and stored **redacted**
- About 590 tracker, ad, analytics, AI, platform, CDN, cloud and DNS domains labelled with their owner

**Alerts and insights**
- Large uploads (default 5 MB in 5 minutes, adjustable), background uploads while the screen is off
- Data sent to AI services (OpenAI, Anthropic, Gemini, Firebase AI Logic, Copilot and ~110 more)
- Personal data in cleartext: email, phone, card number, IMEI, advertising/device ID, location, credentials, auth tokens, session cookies
- Apps that bypass system DNS, use cleartext HTTP or contact many trackers
- A 0–100 privacy risk score per app with the reasons behind it, and a 7-day privacy report

**Control**
- Block an app, block a domain for all apps, block trackers per app, block an app while the screen is off
- Trusted domains, Quick Settings tile, always-on VPN and start on boot
- Export history as CSV or JSON

**Private and secure by design**
- Local VPN only — traffic goes straight to your own network, never to a remote server
- Logs in a SQLCipher (AES-256) database; the key is wrapped by a non-exportable Android Keystore key
- Excluded from cloud backup and device transfer; configurable retention
- Optional app lock (biometric or device credential) with screenshot protection
- No ads, no analytics, no third-party SDKs; NetFlow makes no network requests of its own

## Screenshots

| Home | Activity | Connection | Insights |
|---|---|---|---|
| <img src="docs/images/screens/home.png" width="200"/> | <img src="docs/images/screens/activity.png" width="200"/> | <img src="docs/images/screens/connection.png" width="200"/> | <img src="docs/images/screens/insights.png" width="200"/> |

## How it works

```
 app socket ──► TUN interface (local VPN)
                  │ raw IPv4 / IPv6 packets
                  ▼
         NetEngine event loop ── names servers (DNS, TLS SNI, QUIC Initial), parses cleartext HTTP
                  │ terminates TCP, relays UDP, forwards DNS
                  ▼
         protected socket ──► your real Wi-Fi / mobile network
```

- **Capture**: a single-threaded NIO event loop terminates TCP (full sequence, window and
  retransmission handling), relays UDP and QUIC, and runs a virtual DNS resolver. Owner apps come
  from `ConnectivityManager.getConnectionOwnerUid()` (Android 10+) or `/proc/net` (Android 8–9).
- **Inspection**: TLS ClientHello (SNI, ALPN, version, ECH, JA4), QUIC Initial decryption with the
  public RFC 9001 keys, HTTP/1.x parsing and a personal-data scanner that never stores raw values.
- **Recording**: batched writes every ~2 s to an encrypted Room/SQLCipher database with hourly and
  daily aggregates, so dashboards never scan raw logs.
- **Analysis**: on-device rules for alerts and a periodic risk scorer. These are transparent
  heuristics, not a trained model.

Measured on an Android emulator: downloads run at 90–94% of the speed without NetFlow, uploads at
full speed, and an idle phone costs the engine about 0.06% of one CPU core.

The full design, what is recorded and what cannot be seen are described in
[docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md).

### What NetFlow cannot see

HTTPS and QUIC are end-to-end encrypted: NetFlow sees *who* an app talks to, *when* and *how
much*, but not URL paths, bodies or cookies. It deliberately does not intercept TLS. Phone calls,
SMS, IMS/Wi-Fi calling, hotspot clients and apps in a work profile or Private Space are outside
what a VPN can see. Only one VPN app can run at a time.

## Build

Requirements: JDK 21, Android SDK with platform 36.

```bash
./gradlew :app:assembleDebug          # debug APK
./gradlew :app:testDebugUnitTest      # 300+ JVM unit tests (engine, DPI, detector, data layer)
./gradlew :app:bundleRelease          # release bundle (needs keystore.properties)
```

Release signing reads `keystore.properties` in the project root (never committed):

```properties
storeFile=/absolute/path/to/upload-keystore.jks
storePassword=…
keyAlias=…
keyPassword=…
```

## Project structure

```
app/src/main/java/com/netflow/predict/
├── engine/      capture engine: event loop, TCP/UDP/DNS, owner lookup, DPI, domain intelligence
├── data/        encrypted database, traffic recorder, privacy detector, policy, repositories, export
├── service/     VPN service, monitoring state, alert notifications, boot receiver, QS tile
├── worker/      risk analysis and data retention jobs
└── ui/          design system, components, navigation, screens, ViewModels, UI state
```

Coding conventions for contributors (and coding agents) are in [AGENTS.md](AGENTS.md).

## Documentation

- [How NetFlow works](docs/HOW_IT_WORKS.md) — capture model, recorded data, limits, detection rules
- [Privacy policy](https://aryanvbw.github.io/NetFlow/privacy-policy.html) · [Terms](https://aryanvbw.github.io/NetFlow/terms.html)
- [Google Play compliance](POLICY_COMPLIANCE.md)
- [Changelog](CHANGELOG.md) · [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md)

## Licence

NetFlow is released under the [MIT licence](LICENSE).

## Contact

Vivek W · [aryanvbw@gmail.com](mailto:aryanvbw@gmail.com) · [github.com/AryanVBW](https://github.com/AryanVBW)
