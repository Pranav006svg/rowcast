plugins {
    java
}

repositories { mavenCentral() }

// For breakTree, which runs the engine's tests outside Gradle against many broken copies.
val testLibraries = configurations.create("testLibraries")

dependencies {
    implementation(project(":engine"))
    testLibraries(platform("org.junit:junit-bom:6.1.3"))
    testLibraries("org.junit.jupiter:junit-jupiter")
    testLibraries("org.junit.platform:junit-platform-console")
}

fun program(name: String, about: String) =
    tasks.register<JavaExec>(name) {
        description = about
        group = "verification"
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass = "rowcast.experiment.tree." + name.replaceFirstChar { it.uppercase() }
    }

program("measureTree", "Counts page reads and measures how full the pages of a B+ tree are.")
program("treeExample", "Draws a tree with three keys per node after each step, from its trace.")

tasks.register<Exec>("breakTree") {
    description = "Puts mistakes into a copy of the tree and fails if the tests miss one."
    group = "verification"
    dependsOn(":engine:testClasses")
    workingDir = rootDir
    commandLine("node", "experiments/tree/break.mjs", testLibraries.asPath)
}
