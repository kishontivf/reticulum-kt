plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlinx.kover")
    `maven-publish`
}

java { withSourcesJar() }

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])

            // JitPack writes the repository's license into the POM it builds. A local publish has
            // no such step, so the POM names the license itself. Without it, an app that checks
            // the licenses of what it ships refuses a local snapshot.
            pom {
                licenses {
                    license {
                        name.set("Mozilla Public License 2.0")
                        url.set("https://api.github.com/licenses/mpl-2.0")
                        distribution.set("repo")
                    }
                }
            }
        }
    }
}

val coroutinesVersion: String by project
val junitVersion: String by project
val kotestVersion: String by project

dependencies {
    api(project(":rns-core"))

    // Coroutines — `api` because Interface.online: StateFlow<Boolean> is a public API
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")

    // Testing
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("io.kotest:kotest-runner-junit5:$kotestVersion")
    testImplementation("io.kotest:kotest-assertions-core:$kotestVersion")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")
}
