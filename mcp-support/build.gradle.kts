dependencies {
    api("io.modelcontextprotocol.sdk:mcp:2.2.1")
    implementation("org.slf4j:slf4j-api")
    // Every service that uses this library is a web application and brings its own.
    compileOnly("jakarta.servlet:jakarta.servlet-api")
    compileOnly("jakarta.validation:jakarta.validation-api")
    compileOnly("org.springframework.boot:spring-boot")
    testImplementation("jakarta.validation:jakarta.validation-api")
    testImplementation("jakarta.servlet:jakarta.servlet-api")
    testImplementation("org.springframework:spring-test")
    testImplementation("org.springframework:spring-web")
}
