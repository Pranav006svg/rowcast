plugins {
    java
}

repositories { mavenCentral() }

// The engine itself has no runtime libraries. Only the tests do.
dependencies {
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    // SQLite itself, to compare answers with.
    testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("--enable-native-access=ALL-UNNAMED") // SQLite is C code.
    // Tests share nothing, so they run side by side. The million tree operations take the longest.
    systemProperty("junit.jupiter.execution.parallel.enabled", "true")
    systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
    testLogging { events("passed", "skipped", "failed") }
}
