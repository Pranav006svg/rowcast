import org.teavm.gradle.api.OptimizationLevel

plugins {
    java
    id("org.teavm") version "0.17.1"
}

repositories { mavenCentral() }

dependencies {
    implementation(project(":engine"))
    compileOnly(teavm.libs.jsoApis)
    teavm(teavm.libs.jsoApis)
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

teavm.wasmGC {
    mainClass = "rowcast.browser.Main"
    targetFileName = "engine.wasm"
    optimization = OptimizationLevel.AGGRESSIVE
}

tasks.test {
    useJUnitPlatform()
    testLogging { events("passed", "skipped", "failed") }
}

val forSite by tasks.registering(Sync::class) {
    description = "Compiles the engine to WebAssembly and puts it where the site finds it."
    group = "build"
    dependsOn("generateWasmGC", "copyWasmGCRuntime")
    from(layout.buildDirectory.dir("generated/teavm/wasm-gc")) { include("*.wasm", "*.js") }
    into(rootProject.file("site/public/engine"))
}

tasks.register<JavaExec>("recordRuns") {
    description = "Runs the example queries of the site and writes them to site/public/runs."
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "rowcast.browser.RecordRuns"
    args(rootProject.file("site/public/runs").path)
}

tasks.register<Exec>("liveCheck") {
    description = "Fails if the WebAssembly build answers an example in another way than the JVM."
    group = "verification"
    dependsOn(forSite)
    commandLine("node", "check.mjs")
}
