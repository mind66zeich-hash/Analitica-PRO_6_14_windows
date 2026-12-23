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
    // aspetto: FlatLaf (temi chiaro/scuro) e i caratteri Inter e JetBrains Mono inclusi nel programma
    implementation("com.formdev:flatlaf:3.7.1")
    implementation("com.formdev:flatlaf-fonts-inter:4.0")
    implementation("com.formdev:flatlaf-fonts-jetbrains-mono:2.304")
    // PDF: testo e pagine scansionate come immagini (Apache 2.0)
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    // decompilazione di APK, DEX, JAR, AAR e .class (jadx, Apache 2.0)
    implementation("io.github.skylot:jadx-core:1.5.6")
    implementation("io.github.skylot:jadx-dex-input:1.5.6")
    implementation("io.github.skylot:jadx-java-input:1.5.6")
    testImplementation("junit:junit:4.13.2")
}

application {
    mainClass.set("it.coscienza.desktop.MainKt")
    applicationName = "coscienza-desktop"
    applicationDefaultJvmArgs = listOf("-Xmx2g", "-Dawt.useSystemAAFontSettings=on", "-Dswing.aatext=true")
}

tasks.test {
    useJUnit()
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = false }
}
