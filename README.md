# GameDesk

PlayStation shop management app for Android.

- Source, CI and signing live here. Published releases go to [GameDesk-Updates](https://github.com/Deeper1deep/GameDesk-Updates).
- `Build and check` runs tests, lint and debug/release builds on every push and PR.
- `Signed release` is manual: it builds and verifies a signed APK, and only publishes to GameDesk-Updates when "publish" is ticked.
- Signing secrets live only in this repo's GitHub Secrets: KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD, UPDATES_TOKEN.
