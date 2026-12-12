// Versione desktop Linux: progetto Gradle indipendente da quello Android. Compila le stesse sorgenti del nucleo (../core).
plugins {
    kotlin("jvm") version "2.0.21"
    application
}

kotlin {
    sourceSets {
        named("main") { kotlin.srcDir("../core/src/main/kotlin") }
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation("junit:junit:4.13.2")
}

application {
    mainClass.set("it.coscienza.desktop.MainKt")
    applicationName = "coscienza-desktop"
    applicationDefaultJvmArgs = listOf("-Xmx1g", "-Dawt.useSystemAAFontSettings=on", "-Dswing.aatext=true")
}

tasks.test {
    useJUnit()
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}
