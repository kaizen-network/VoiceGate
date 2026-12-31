# Dependency notices

VoiceGate is GPL-3.0-only. Bundled dependencies keep the licenses below.

## Plugin

| Bundled library | Version | License | Notes |
| --- | --- | --- | --- |
| bStats Metrics | 3.2.1 | MIT | Relocated to `io.github.voicegate.internal.bstats`, license in `META-INF/licenses/bStats.txt` |

Paper, Gson, Adventure, Simple Voice Chat, Floodgate, Cumulus and ViaVersion are supplied by the server at runtime and are not bundled. The project license is `META-INF/LICENSE` in the jar.

## Relay

The relay (the `relay` distribution and the Docker image) ships these libraries unmodified, each as its own jar in `lib/`, with the license and notice files its upstream jar contains.

| Bundled library | Version | License |
| --- | --- | --- |
| Javalin | 7.3.0 | Apache-2.0 |
| Eclipse Jetty (server, servlet, WebSocket and their EE10 modules) | 12.1.15 | EPL-2.0 or Apache-2.0 |
| Jakarta Servlet API | 6.0.0 | EPL-2.0 or GPL-2.0 with Classpath-exception-2.0 |
| Jakarta Annotations API | 2.1.1 | EPL-2.0 or GPL-2.0 with Classpath-exception-2.0 |
| Jakarta Interceptors API | 2.1.0 | EPL-2.0 or GPL-2.0 with Classpath-exception-2.0 |
| Jakarta Transactions API | 2.0.1 | EPL-2.0 or GPL-2.0 with Classpath-exception-2.0 |
| Jakarta Contexts and Dependency Injection API and Language Model | 4.0.1 | Apache-2.0 |
| Jakarta Dependency Injection API | 2.0.1 | Apache-2.0 |
| ASM (asm, asm-commons, asm-tree) | 9.11.1 | BSD-3-Clause |
| Kotlin Standard Library | 2.2.20 | Apache-2.0 |
| JetBrains Annotations | 13.0 | Apache-2.0 |
| Gson | 2.14.0 | Apache-2.0 |
| Error Prone Annotations | 2.48.0 | Apache-2.0 |
| SLF4J API and SLF4J Simple | 2.0.20 | MIT |

The Docker image is built on `eclipse-temurin:25.0.5.1_2-jre`. The Java runtime and the system files in that base image keep their own licenses.

## Page

The voice page bundles no code from other projects. It includes two fonts, latin characters only, both under the SIL Open Font License 1.1:

- Inter, `web/fonts/inter.woff2`, license in `web/fonts/inter-OFL.txt`
- Plus Jakarta Sans, `web/fonts/plus-jakarta-sans.woff2`, license in `web/fonts/plus-jakarta-sans-OFL.txt`

Development and test dependencies are listed in the Gradle lock files.

## Data sent to third parties

When `BRAND_FONT_DISPLAY` or `BRAND_FONT_BODY` names a font other than the two above, the page loads it from Google Fonts (`fonts.googleapis.com` and `fonts.gstatic.com`), so the player's browser contacts Google. When `BRAND_LOGO_URL` is set, the browser loads the logo from that address.

The plugin sends anonymous usage statistics to bStats, which can be turned off. See `docs/security-and-privacy.md`.

Nothing else is sent anywhere. Audio goes only between the browser, the relay and the game server, and is not stored.
