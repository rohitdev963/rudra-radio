# Security Policy

## Reporting a Vulnerability
Please report security issues privately through GitHub Security Advisories on this repository rather than opening a public issue.

## Security Design Notes
- No analytics, telemetry, ads, or third-party tracking SDKs are included.
- Local music access uses standard scoped Android permissions (`READ_MEDIA_AUDIO` on API 33+, `READ_EXTERNAL_STORAGE` on API 23–32) and SAF folder picking.
- Radio streams connect directly from the device with reconnect backoff and watchdog recovery (`MusicRadioWatchdog`).
