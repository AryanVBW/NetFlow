# Security policy

NetFlow handles sensitive data — the network history of every app on a phone — so security
reports are taken seriously.

## Reporting a vulnerability
Email **aryanvbw@gmail.com** with the subject "NetFlow security". Please include steps to
reproduce and the affected version. Do not open a public issue for vulnerabilities. You will get
an acknowledgement within 7 days.

## Scope
- The capture engine (packet parsing, TCP/UDP/DNS handling) processing untrusted network input
- Storage of logs: SQLCipher database, Keystore-wrapped key, backup exclusion, export
- Redaction of personal data, app lock, and anything that could make NetFlow leak data off the device

## Design notes
- NetFlow excludes itself from its own VPN and makes no network requests.
- The database key is 32 random bytes wrapped with a non-exportable AES-256-GCM Android Keystore key.
- Personal data found in cleartext traffic is stored only as redacted samples; stored HTTP paths
  have every query value masked.
