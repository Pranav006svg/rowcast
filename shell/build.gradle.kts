plugins {
    application
}

repositories { mavenCentral() }

dependencies {
    implementation(project(":engine"))
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application {
    applicationName = "rowcast"
    mainClass = "rowcast.shell.Main"
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "skipped", "failed") }
}
