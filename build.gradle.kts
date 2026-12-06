plugins {
    id("net.fabricmc.fabric-loom") version "1.17.12"
}

group = "org.example"
version = "1.7.0"

val minecraftVersion = "26.3"

repositories {
    mavenCentral()
    maven("https://maven.fabricmc.net/")
    maven {
        url = uri("https://maven.notenoughupdates.org/releases/")
        name = "NotEnoughUpdates"
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$minecraftVersion")
    // MC 26.1+ is unobfuscated — no mappings or remapping needed
    implementation("net.fabricmc:fabric-loader:0.20.1")
    implementation("net.fabricmc.fabric-api:fabric-api:0.167.0+26.3")

    // MoulConfig - updated for MC 26.3
    implementation("org.notenoughupdates.moulconfig:modern-26.3:4.8.0")
    include("org.notenoughupdates.moulconfig:modern-26.3:4.8.0")

    // MoulConfig's classes are written in Kotlin and expect the stdlib to be provided
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.21")
    include("org.jetbrains.kotlin:kotlin-stdlib:2.4.21")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

// Jar is named IslandTime-<mod version>-<minecraft version>.jar
tasks.jar {
    archiveClassifier.set(minecraftVersion)
}