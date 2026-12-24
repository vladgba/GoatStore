# GoatStore

GoatStore installs and updates Android apps directly from their release pages. It is a fork of [Obtainium](https://github.com/ImranR98/Obtainium), rewritten from Flutter to native Kotlin and Jetpack Compose.

It also ports features and app sources from other Obtainium forks: ObtainX, Updatium, ObtainiumPlus, Discoverium and Obtainmond. [PORTING.md](PORTING.md) lists the exact commits integrated so far.

This is an independent fork and is not affiliated with or supported by the Obtainium project. Please report GoatStore problems here, not upstream.

## Branches

- `master`: the GoatStore app.
- `main`: the original Obtainium code, for tracking upstream.

## Build

Requires JDK 21 and the Android SDK.

```
bash gradlew :app:assembleRelease
```

For a signed release, create `key.properties` in the project root with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Never commit this file.

## License

[GPL-3.0](LICENSE.txt), the same as Obtainium.
