import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

buildscript {
    // Make the project's plugin task types available to this applied Kotlin script.
    dependencies {
        classpath(files(rootProject.buildscript.configurations.getByName("classpath")))
    }
}

// Project-specific customizations. Applied after the template scripts.
// With enable_shadow=true:
// tasks.named<ShadowJar>("shadowJar") {
//     relocate("org.example.library", "${providers.gradleProperty("root_package").get()}.internal.library")
// }

// ProjectRed: Scala module subprojects bundled into the root jar.
apply(from = "gradle/scripts/projectred.gradle.kts")
// ProjectRed: in-game smoke tests, :smokeJar / :reobfSmokeJar and production smoke staging.
apply(from = "gradle/scripts/smoke.gradle.kts")
// ProjectRed: optional Scalar fixture for verification.
apply(from = "gradle/scripts/fixtures.gradle.kts")
