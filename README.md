# Gimodi Android

Android client for [Gimodi](https://github.com/gimodi-app), a self-hosted voice and text chat.

Kotlin, Jetpack Compose, mediasoup (libmediasoup-android) for voice, PGPainless/BouncyCastle for the identity.

## Features

- Multiple saved servers, trust-on-first-use certificate pinning for self-signed servers
- OpenPGP identity compatible with the desktop client (create, import/export `.gimodi-identity`),
  key ownership proven with a signed challenge (server protocol v2)
- Channel tree with users, password, moderated and temporary channels
- Channel chat and server chat: Markdown, mentions, replies, reactions, pins, edit/delete, link previews,
  file upload/download, typing indicator
- Voice: mediasoup send/receive, mute/deafen, speaking indicator, speaker/earpiece/headset/Bluetooth routing,
  foreground service with notification controls, ICE restart, voice requests in moderated channels
- Server management (permission-based): channels (create, edit, reorder, access roles, delete), kick, ban,
  move, poke, voice grant/revoke, roles and permissions, users, bans, tokens, server settings and icon,
  audit log

## Build

```bash
scripts/setup-toolchain.sh      # JDK 21 + Android SDK into $HOME (no root)
export JAVA_HOME=$HOME/.local/jdk-21 ANDROID_HOME=$HOME/Android/Sdk
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest
```

Gradle is capped at 2 GB heap (`gradle.properties`), Kotlin compiles in-process.

Release builds are signed with the keystore described by `GIMODI_SIGNING_PROPERTIES` or
`~/.config/gimodi-android/signing.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).
Without it the release APK is unsigned.

## Releases

GitHub Actions (`.github/workflows/release.yml`) builds a signed APK and publishes a GitHub release with it
when a version tag is pushed. The tag must match `versionName` in `app/build.gradle.kts`:

```bash
# bump versionCode and versionName in app/build.gradle.kts first
git commit -am "chore: bump version to 0.2.0"
git tag v0.2.0
git push origin main v0.2.0
```

A tag with a suffix such as `v0.2.0-beta.1` becomes a prerelease. Pushing a `ci/**` branch builds without
releasing. The workflow needs these repository secrets: `ANDROID_KEYSTORE_BASE64` (the keystore, base64),
`ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`.

## Docs

- [docs/protocol.md](docs/protocol.md) – WebSocket protocol reference
- [docs/brainstorming.md](docs/brainstorming.md) – initial analysis and decisions
