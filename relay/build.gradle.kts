plugins { application }

dependencies {
    implementation(project(":core"))
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("io.javalin:javalin:7.3.0")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.20")
}

application {
    mainClass.set("io.github.voicegate.relay.RelayMain")
}

// The page travels with the relay, in web/ next to lib/. RelayMain looks for it there.
distributions.main {
    distributionBaseName.set("VoiceGate-Relay")
    contents {
        from(rootProject.file("web")) { into("web") }
        from(rootProject.files("LICENSE", "THIRD_PARTY_NOTICES.md"))
    }
}

// No build times or file order in the archive, so two builds on one machine are the same.
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.distTar { enabled = false }
