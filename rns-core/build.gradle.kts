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
val bouncycastleVersion: String by project
val junitVersion: String by project
val kotestVersion: String by project

dependencies {
    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:$coroutinesVersion")

    // Cryptography - BouncyCastle for JVM
    implementation("org.bouncycastle:bcprov-jdk18on:$bouncycastleVersion")

    // MessagePack for serialization (api: exposed via Transport/Identity persistence methods)
    api("org.msgpack:msgpack-core:0.9.8")

    // Compression - Apache Commons Compress for BZ2
    implementation("org.apache.commons:commons-compress:1.26.0")

    // Logging — SLF4J API only; consumers supply their own binding (Logback, Log4j2, etc.)
    implementation("io.github.microutils:kotlin-logging-jvm:3.0.5")

    // Testing
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:$junitVersion")
    testImplementation("io.kotest:kotest-runner-junit5:$kotestVersion")
    testImplementation("io.kotest:kotest-assertions-core:$kotestVersion")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:$coroutinesVersion")
    testRuntimeOnly("org.slf4j:slf4j-simple:2.0.9")
}
