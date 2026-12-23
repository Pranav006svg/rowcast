import org.teavm.gradle.api.JSModuleType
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
}

teavm.wasmGC {
    mainClass = "rowcast.experiment.Browser"
    targetFileName = "engine.wasm"
    optimization = OptimizationLevel.AGGRESSIVE
}

// Kept only to reproduce the comparison. JavaScript output gets float results wrong.
teavm.js {
    mainClass = "rowcast.experiment.Browser"
    targetFileName = "engine.js"
    moduleType = JSModuleType.ES2015
    optimization = OptimizationLevel.AGGRESSIVE
    strict = providers.gradleProperty("strictJs").isPresent
}

val site by tasks.registering(Sync::class) {
    description = "Collects the page and both browser builds in build/site."
    dependsOn("generateWasmGC", "copyWasmGCRuntime", "generateJavaScript")
    from("web")
    from(layout.buildDirectory.dir("generated/teavm/wasm-gc"))
    from(layout.buildDirectory.dir("generated/teavm/js"))
    into(layout.buildDirectory.dir("site"))
}

val report = layout.buildDirectory.file("jvm-report.txt")

val jvmReport by tasks.registering(JavaExec::class) {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "rowcast.experiment.Jvm"
    args(report.get().asFile.path)
    outputs.file(report)
}

tasks.register<Exec>("browserCheck") {
    description = "Runs the WebAssembly build under Node and fails if it differs from the JVM."
    group = "verification"
    dependsOn(site, jvmReport)
    commandLine("node", "check.mjs")
}
