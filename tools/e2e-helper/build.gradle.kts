plugins { java }

repositories {
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://maven.maxhenkel.de/repository/public")
    mavenCentral()
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.11-R0.1-20260511.115010-91")
    compileOnly("de.maxhenkel.voicechat:voicechat-api:2.6.0")
}

java.toolchain.languageVersion.set(JavaLanguageVersion.of(25))

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
    options.encoding = "UTF-8"
}

tasks.jar { archiveFileName.set("VoiceGateE2E.jar") }
