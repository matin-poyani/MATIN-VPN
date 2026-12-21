# Android releases and mandatory updates

The Android app checks the latest published release at:

`https://api.github.com/repos/matin-poyani/MATIN-VPN/releases/latest`

For each update:

1. Increase `versionCode` and set `versionName` in `app/build.gradle.kts`. Use a strictly increasing version such as `1.1.1`.
2. Configure `MATIN_VPN_RELEASE_STORE_FILE`, `MATIN_VPN_RELEASE_STORE_PASSWORD`, `MATIN_VPN_RELEASE_KEY_ALIAS`, and `MATIN_VPN_RELEASE_KEY_PASSWORD` as local environment variables (or uncommitted `local.properties` values). Build a signed release APK with the same package ID (`com.example.matinvpn`) and the same signing key used for every previous release. Never commit the keystore or its passwords.
3. Publish a non-draft, non-prerelease GitHub Release in `matin-poyani/MATIN-VPN`, tag it `v<versionName>` (for example `v1.1.1`), and attach the signed `.apk`.

The app compares the release tag with its installed `versionName`. A newer release with an APK blocks the app and VPN until the user downloads and installs it. Android still requires the user to confirm installation and, when needed, enable installation from this app in system settings; Android does not permit silent APK installation for an ordinary app.

The app checks GitHub at most once every six hours, including after a VPN connection is established if the earlier check could not reach GitHub. A background Android job also checks periodically and shows a notification when a newer release is found. If an update is found through the active VPN, the app downloads the APK before disconnecting. A temporary GitHub/network error does not lock users out; a previously detected required update remains enforced.

The repository currently has no published GitHub Releases. The first updater-enabled APK must therefore be distributed and installed once through the usual channel; older installed builds cannot enforce an updater they do not contain. Subsequent releases are detected by the in-app updater.

Without those signing values, Gradle produces an unsigned release APK that Android cannot use to update an installed copy.

## Anonymous telemetry setup

The app discloses anonymous installation/error reporting in Settings and lets users disable it.
Reports contain installation events, app version, Android API level, and exception class names
only; they exclude device identifiers, VPN configs, exception messages, stack traces, and IP
addresses. The backend uses the request IP for rate limiting, while GitHub receives aggregate
counts only. Reinstalling or clearing app data may count as another installation.

To enable delivery, deploy the .NET report API over HTTPS and configure its host secrets:
`MATIN_GITHUB_TOKEN` with Issues read/write permission and, optionally,
`MATIN_GITHUB_REPOSITORY` (default `matin-poyani/MATIN-VPN`). The API creates or updates the
`MATIN VPN anonymous telemetry` issue; never put the GitHub token in this Android project.
Build Android releases with `VPN_REPORT_API_URL` (or Gradle property `vpnReportApiUrl`) set to
the API's public HTTPS origin. If the endpoint or GitHub credentials are unavailable, events
remain queued on-device for retry.

## Telegram channel membership

The app's first-run bootstrap connection is limited to one bootstrap configuration. After it
connects, users must complete the backend Telegram Login verification for `@vpn_free_iranin`
before the normal server list and VPN connections are unlocked. Configure
`VPN_REPORT_API_URL` (or `vpnReportApiUrl`) to the backend's public HTTPS origin at build time,
and set `PUBLIC_API_BASE_URL` plus `TELEGRAM_BOT_TOKEN` on the backend host. The bot must be an
administrator of the channel. The app fails closed when the membership API is not configured.

The app cannot prove that a modified APK has not been made. Client-side checks are bypassable by
a repackaged client; server-side subscription access control and Android Play Integrity are
needed for stronger enforcement. Do not treat obfuscation or APK signing as anti-modification
protection.
