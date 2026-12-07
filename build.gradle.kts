plugins {
    kotlin("jvm") version "2.1.20"
    id("com.gradleup.shadow") version "9.6.1"
}

group = "com.dreamfallen"
version = "1.0.0-SNAPSHOT"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.20.6-R0.1-SNAPSHOT")

    // Adventure BOM & Platform Bukkit (needed for Spigot compatibility)
    implementation(platform("net.kyori:adventure-bom:4.17.0"))
    implementation("net.kyori:adventure-api")
    implementation("net.kyori:adventure-platform-bukkit:4.3.4")

    implementation(kotlin("stdlib"))
}

kotlin {
    jvmToolchain(21)
}

tasks {
    // Replaces Maven's <filtering>true</filtering> on src/main/resources
    processResources {
        val props = mapOf("version" to version)
        inputs.properties(props)
        filteringCharset = "UTF-8"
        filesMatching("plugin.yml") {
            expand(props)
        }
    }

    // Replaces maven-shade-plugin
    shadowJar {
        archiveClassifier.set("") // Outputs nexo-1.0.0-SNAPSHOT.jar directly

        relocate("kotlin", "com.dreamfallen.nexo.libs.kotlin")
        relocate("net.kyori", "com.dreamfallen.nexo.libs.kyori")

        // Excludes signature files just like your Maven filter
        exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    }

    // Ensures running `./gradlew build` produces the shaded JAR
    build {
        dependsOn(shadowJar)
    }
}
