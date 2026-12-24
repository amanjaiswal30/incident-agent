import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    java
    id("org.springframework.boot") version "4.2.1" apply false
}

// Libraries have no main class, so they are built as plain jars.
val libraries = setOf("mcp-support")

subprojects {
    if (!file("src/main/java").exists()) return@subprojects

    val isLibrary = name in libraries
    apply(plugin = if (isLibrary) "java-library" else "java")
    if (!isLibrary) apply(plugin = "org.springframework.boot")

    repositories { mavenCentral() }

    dependencies {
        "implementation"(platform(SpringBootPlugin.BOM_COORDINATES))
        "implementation"(platform("org.springframework.ai:spring-ai-bom:2.1.1"))
        if (!isLibrary) {
            "implementation"("org.springframework.boot:spring-boot-starter-webmvc")
            "implementation"("org.springframework.boot:spring-boot-starter-actuator")
            "runtimeOnly"("io.micrometer:micrometer-registry-prometheus")
        }
        "testImplementation"("org.springframework.boot:spring-boot-starter-test")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release = 17
        options.compilerArgs.add("-parameters")
    }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }
    if (!isLibrary) tasks.named<Jar>("jar") { enabled = false }

    // The files in config/ are packed as defaults, so a service also runs without the folder.
    val configName = mapOf("agent-service" to "agent", "gateway" to "gateway", "tools-server" to "tools")[name]
    if (configName != null) {
        dependencies { "implementation"("org.springframework.boot:spring-boot-starter-validation") }
        tasks.named<ProcessResources>("processResources") {
            from(rootProject.file("config")) {
                include("$configName.yml", "$configName-*.yml", "teams.yml")
                if (configName == "agent") include("runbooks.yml")
                into("defaults")
            }
        }
    }
}
