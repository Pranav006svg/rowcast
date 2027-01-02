plugins {
    id("com.diffplug.spotless") version "8.12.0"
}

repositories { mavenCentral() }

spotless {
    java {
        target("browser/src/**/*.java", "engine/src/**/*.java", "shell/src/**/*.java", "experiments/*/src/**/*.java")
        googleJavaFormat("2.0.0").aosp()
    }
}

subprojects {
    tasks.withType<JavaCompile>().configureEach {
        options.release = 25
        options.encoding = "UTF-8"
    }
}
