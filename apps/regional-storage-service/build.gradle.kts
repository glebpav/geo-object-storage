plugins {
    java
    id("org.springframework.boot") version "4.0.10"
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-liquibase")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.apache.kafka:kafka-clients:4.3.1")
    implementation("software.amazon.awssdk:s3:2.60.3")
    runtimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-kafka")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

tasks.bootJar {
    archiveFileName.set("app.jar")
}

val probes = sourceSets.create("probes") {
    java.srcDir(rootProject.file("deploy/compose/probes"))
}

dependencies {
    add(probes.implementationConfigurationName, "software.amazon.awssdk:s3:2.60.3")
    add(probes.implementationConfigurationName, "org.apache.kafka:kafka-clients:4.3.1")
    add(probes.runtimeOnlyConfigurationName, "org.slf4j:slf4j-simple:2.0.17")
}

tasks.register<Sync>("stageProbeClasspath") {
    dependsOn(probes.classesTaskName)
    into(layout.buildDirectory.dir("stage02-probes"))
    from(probes.output) { into("classes") }
    from(configurations[probes.runtimeClasspathConfigurationName]) { into("lib") }
}

apply(from = rootProject.file("gradle/source-rules.gradle.kts"))
