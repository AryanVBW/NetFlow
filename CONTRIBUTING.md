# Contributing to NetFlow

Thanks for helping make NetFlow better. Bug reports, privacy findings and pull requests are welcome.

## Before you start
- Read [AGENTS.md](AGENTS.md) for the architecture, code style and conventions, and
  [docs/HOW_IT_WORKS.md](docs/HOW_IT_WORKS.md) for how capture works.
- For larger changes, open an issue first so we can agree on the approach.

## Development setup
1. Install JDK 21 and the Android SDK (platform 36).
2. Build and test:
   ```bash
   ./gradlew :app:assembleDebug :app:testDebugUnitTest
   ```
3. Test on an emulator or device. To start monitoring without the consent dialog on an emulator:
   `adb shell appops set com.netflow.predict ACTIVATE_VPN allow`.

## Pull requests
- Keep changes focused; one topic per pull request.
- Add or update JVM unit tests for engine, parser, detector and data-layer changes.
- `./gradlew :app:assembleDebug :app:testDebugUnitTest` must pass.
- Follow the privacy rules: never log payloads, hostnames, URLs or personal data at INFO level or
  above, store personal data only redacted, and never add network calls, analytics or third-party
  SDKs to the app.
- Domain-intelligence entries (`engine/intel/DomainIntelData.kt`) must be ones you are confident
  about; include a source in the pull request description.

## Reporting bugs
Include the Android version, device, NetFlow version, steps to reproduce and what you expected.
Do not attach exported logs that contain your own traffic history unless you have reviewed them.
