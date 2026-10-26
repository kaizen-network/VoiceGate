plugins {
    `java-library`
    id("com.gradleup.shadow")
}

// The oldest supported Paper API, so the plugin runs on 1.21.11 and every newer Paper.
val paperApi = "io.papermc.paper:paper-api:1.21.11-R0.1-20260511.115010-91"

repositories {
    // Each repository serves only the groups it is used for.
    maven("https://repo.papermc.io/repository/maven-public/") {
        content {
            includeGroup("io.papermc.paper")
            includeGroup("com.mojang")
            includeGroup("net.md-5")
        }
    }
    maven("https://maven.maxhenkel.de/repository/public") { content { includeGroup("de.maxhenkel.voicechat") } }
    maven("https://repo.opencollab.dev/main/") { content { includeGroupAndSubgroups("org.geysermc") } }
    maven("https://repo.viaversion.com") { content { includeGroup("com.viaversion") } }
}

dependencies {
    implementation(project(":core"))
    // Gson comes with Paper, so it is not shaded.
    compileOnly(paperApi)
    compileOnly("de.maxhenkel.voicechat:voicechat-api:2.6.0")
    // Optional at runtime. Not transitive, so their snapshot-only dependencies stay off the classpath; Paper already brings what Cumulus needs.
    compileOnly("org.geysermc.floodgate:api:2.2.5-20260917.145236-21") { isTransitive = false }
    compileOnly("org.geysermc.cumulus:cumulus:1.1.2") { isTransitive = false }
    compileOnly("com.viaversion:viaversion-api:5.12.1") { isTransitive = false }
    testImplementation(paperApi)
    testImplementation("de.maxhenkel.voicechat:voicechat-api:2.6.0")
    testImplementation(project(":relay"))
}

tasks.jar {
    enabled = false
}

tasks.shadowJar {
    archiveBaseName.set("VoiceGate-Paper")
    archiveClassifier.set("")
}

tasks.assemble { dependsOn(tasks.shadowJar) }

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("plugin.yml") { expand("version" to version) }
}
