plugins {
    java
}

dependencies {
    implementation(project(":engine"))
}

fun program(name: String, about: String) =
    tasks.register<JavaExec>(name) {
        description = about
        group = "verification"
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass = "rowcast.experiment.pool." + name.replaceFirstChar { it.uppercase() }
    }

program("compareEviction", "Counts page reads for each way of choosing the page that leaves.")
program("measurePool", "Counts page reads and writes of real work through pools of several sizes.")
program("poolExample", "Prints eight page requests on a pool of three frames.")
