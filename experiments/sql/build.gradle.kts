plugins {
    java
}

repositories { mavenCentral() }

// For breakParser, which runs the engine's tests outside Gradle against many broken copies.
val testLibraries = configurations.create("testLibraries")

dependencies {
    implementation(project(":engine"))
    testLibraries(platform("org.junit:junit-bom:6.1.3"))
    testLibraries("org.junit.jupiter:junit-jupiter")
    testLibraries("org.junit.platform:junit-platform-console")
    testLibraries("org.xerial:sqlite-jdbc:3.55.0.0")
}

tasks.register<JavaExec>("parseExample") {
    description = "Shows a statement as tokens, step by step, and as a tree. Takes --args=\"SELECT ...\"."
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "rowcast.experiment.sql.ParseExample"
}

tasks.register<JavaExec>("measureJoins") {
    description = "Measures nested loop, hash join and index join on small and large tables."
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "rowcast.experiment.sql.MeasureJoins"
    args(layout.buildDirectory.file("joins.db").get().asFile.path)
}

val recorded = layout.buildDirectory.file("trace.json")

tasks.register<JavaExec>("recordTrace") {
    description = "Runs a three-table join and writes all its trace events to a JSON file."
    group = "verification"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "rowcast.experiment.sql.RecordTrace"
    args(recorded.get().asFile.path)
    outputs.file(recorded)
    outputs.upToDateWhen { false }
}

val conditions = layout.buildDirectory.file("conditions.txt")

val randomConditions by tasks.registering(JavaExec::class) {
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass = "rowcast.experiment.sql.RandomConditions"
    args(conditions.get().asFile.path)
    outputs.file(conditions)
}

tasks.register<Exec>("precedenceCheck") {
    description = "Asks SQLite whether the parser groups operators as it does."
    group = "verification"
    dependsOn(randomConditions)
    commandLine("node", "precedence.mjs")
}

tasks.register<Exec>("breakQueries") {
    description = "Puts mistakes into a copy of the query engine and fails if the tests miss one."
    group = "verification"
    dependsOn(":engine:testClasses")
    workingDir = rootDir
    commandLine("node", "experiments/sql/break-queries.mjs", testLibraries.asPath)
}

tasks.register<Exec>("breakJoins") {
    description = "Puts mistakes into a copy of the joins and groups and fails if the tests miss one."
    group = "verification"
    dependsOn(":engine:testClasses")
    workingDir = rootDir
    commandLine("node", "experiments/sql/break-joins.mjs", testLibraries.asPath)
}

tasks.register<Exec>("breakParser") {
    description = "Puts mistakes into a copy of the parser and fails if the tests miss one."
    group = "verification"
    dependsOn(":engine:testClasses")
    workingDir = rootDir
    commandLine("node", "experiments/sql/break.mjs", testLibraries.asPath)
}
