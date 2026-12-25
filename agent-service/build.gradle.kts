dependencies {
    implementation(project(":mcp-support"))
    implementation("org.springframework.ai:spring-ai-starter-model-openai")
    implementation("org.springframework.ai:spring-ai-starter-model-anthropic")
    implementation("org.springframework.ai:spring-ai-starter-model-google-genai")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    runtimeOnly("org.postgresql:postgresql")
}

// Runs the agent on this machine, with everything else in Docker. See infra/compose.dev.yml.
tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    doFirst {
        // The same .env that Docker Compose reads. A variable of the shell wins there too.
        val file = rootProject.file(".env")
        val settings = (if (file.exists()) file.readLines() else emptyList())
            .filter { it.contains("=") && !it.trimStart().startsWith("#") }
            .associate { it.substringBefore("=").trim() to it.substringAfter("=").substringBefore(" #").trim().trim('"', '\'') }
            .filterValues { it.isNotEmpty() } + System.getenv()
        environment(settings)
        // From here the machine itself is localhost.
        settings.filterKeys { it in setOf("LOCAL_LLM_URL", "LLM_BASE_URL") }
            .forEach { (name, url) -> environment(name, url.replace("host.docker.internal", "localhost")) }
        environment("DB_URL", "jdbc:postgresql://localhost:5433/demo")
        environment("DB_PASSWORD", settings["AGENT_DB_PASSWORD"] ?: "agent")
        environment("GATEWAY_URL", "http://localhost:8084")
        // Waiting at a breakpoint must not end the investigation.
        environment("MAX_DURATION", settings["MAX_DURATION"] ?: "60m")
    }
}
