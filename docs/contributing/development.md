# Development

## Build

```
./gradlew build
```

On Windows, run `.\gradlew.bat build`. It needs JDK 25; the result runs on Java 21 or newer.

| Output | What it is |
| --- | --- |
| `platform-paper/build/libs/VoiceGate-Paper-<version>.jar` | The plugin |
| `relay/build/distributions/VoiceGate-Relay-<version>.zip` | The relay with the page |

`docker build -t voicegate-relay .` builds the relay image.

The version is set only in `gradle.properties`.

## Project layout

| Folder | What is in it |
| --- | --- |
| `core` | The audio frames, link codes, and tokens that the relay and the plugin share |
| `relay` | The web server: serves the page and passes messages and audio on. `Hub` holds the logic and runs on one thread. |
| `platform-paper` | The Paper plugin |
| `web` | The page: plain HTML, CSS, and JavaScript modules, with no build step |
| `tools` | The end-to-end run, the docs check, and the store uploads |

To work on the page, run the relay with `WEB_ROOT` set to the `web` folder and open `http://localhost:8080`. Browsers allow the microphone on `localhost` without HTTPS. Files are read on every request, except the ones in `web/lang`, which need a restart.

## Dependencies

Versions are locked in the `gradle.lockfile` of each module, and `gradle/verification-metadata.xml` holds a SHA-256 for every dependency file. The Paper and Floodgate APIs are fixed snapshot builds and are left out of the lock files, but not out of the checksums.

To change a dependency:

1. Change its version in the module's `build.gradle.kts`.
2. Run `./gradlew :relay:dependencies :platform-paper:dependencies :core:dependencies --write-locks`. The plugin's tests use the relay, so a relay change also changes the plugin's lock file.
3. Delete `gradle/verification-metadata.xml` and run `./gradlew --write-verification-metadata sha256 build` with `GRADLE_USER_HOME` set to a new, empty folder. With a filled cache, Gradle leaves out files that a clean machine needs, and it cannot extend a list that has dated snapshot builds in it.
4. Check in the diff that only the entries you expect changed, and compare new checksums with the ones the library's author or repository publishes.
5. Update `THIRD_PARTY_NOTICES.md` if the library is bundled.
