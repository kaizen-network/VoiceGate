plugins { application }

dependencies {
    implementation(project(":core"))
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("io.javalin:javalin:7.2.3")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.18")
}

application {
    mainClass.set("io.github.voicegate.relay.RelayMain")
}
