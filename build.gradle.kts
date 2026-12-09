// Kotlin 2.5.0 and Spigot+Paper 1.20.6 and ShadowJar
plugins {
    kotlin("jvm") version "2.5.0"
    id("com.gradleup.shadow") version "9.6.1"
}

group = "me.dreamfallen"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://hub.spigotmc.org/nexus/content/groups/public/")
}

dependencies {
    compileOnly("org.spigotmc:spigot-api:1.20.6-R0.1-SNAPSHOT")
    implementation("org.joml:joml:1.10.5")
}

kotlin {
    jvmToolchain(21)
}

tasks.processResources {
    val props = mapOf("version" to version)
    inputs.properties(props)
    filteringCharset = "UTF-8"
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.jar {
    enabled = false
}

tasks.shadowJar {
    archiveClassifier.set("")
    relocate("kotlin", "me.dreamfallen.nexo.libs.kotlin")
    relocate("org.joml", "me.dreamfallen.nexo.libs.joml")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
