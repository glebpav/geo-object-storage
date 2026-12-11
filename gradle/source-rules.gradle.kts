import org.gradle.jvm.toolchain.JavaToolchainService

val sourceRules = rootProject.layout.projectDirectory.file("gradle/SourceRules.java")
val productionSources = layout.projectDirectory.dir("src/main/java")
val verificationMarker = layout.buildDirectory.file("reports/source-rules/passed.txt")
val sourceRulesJdk = extensions.getByType<JavaToolchainService>().launcherFor {
    languageVersion.set(JavaLanguageVersion.of(25))
}

val verifySourceRules = tasks.register<JavaExec>("verifySourceRules") {
    group = "verification"
    description = "Check Java argument layout and application boundaries."
    javaLauncher.set(sourceRulesJdk)
    mainClass.set(sourceRules.asFile.absolutePath)
    args(productionSources.asFile.absolutePath, verificationMarker.get().asFile.absolutePath)
    inputs.file(sourceRules)
    inputs.dir(productionSources).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(verificationMarker)
}

tasks.named("check") {
    dependsOn(verifySourceRules)
}
