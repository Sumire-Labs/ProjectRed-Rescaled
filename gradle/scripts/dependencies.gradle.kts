import com.cleanroommc.gradle.api.ext.CleanroomExtension

val cleanroom = extensions.getByType<CleanroomExtension>()
val multipartDevelopmentLibraries = configurations.create("multipartDevelopmentLibraries")

repositories {
    // CleanroomGradle supplies CleanroomMC, Mojang and Maven Central.
    exclusiveContent {
        forRepository { maven("https://curse.cleanroommc.com") { name = "CleanroomCurseMaven" } }
        filter { includeGroup("curse.maven") }
    }
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") { name = "Modrinth" } }
        filter { includeGroup("maven.modrinth") }
    }
    // CleanroomGradle's own property: lets mavenLocal() serve the groups of its exclusive repositories too.
    // ProjectRed: local publication is opt-in; CI and releases always resolve the pinned remote coordinates.
    if (providers.gradleProperty("cg.repos.enableLocal").orElse("false").get().toBoolean()) mavenLocal()

    // ProjectRed: MrTJPCore-Rescaled, CBMultipart-Rescaled, CodeChickenLib, JEI and the IC engine.
    maven("https://artifact.sumirelabs.com/maven/releases") {
        content { includeModule("mrtjp.core", "mrtjpcore"); includeModule("codechicken", "CBMultipart-Rescaled") }
    }
    ivy("https://github.com/Refitbench/CodeChickenLib/releases/download") {
        patternLayout { artifact("[revision]/[artifact]-[revision]-universal.[ext]") }
        metadataSources { artifact() }
        content { includeModule("codechicken.lib", "codechickenlib") }
    }
    maven("https://maven.cleanroommc.com") {
        content { includeGroup("mezz") }
        metadataSources { mavenPom(); artifact() }
    }
    // Kept explicitly: the module subprojects copy this repository list.
    mavenCentral()
    maven("https://maven.covers1624.net") {
        content { includeModule("io.github.mrtjp", "fabrication-engine") }
    }
}

dependencies {
    // SRG Mod (deobfuscated by CleanroomGradle): add("implementation", cleanroom.deobf("curse.maven:had-enough-items-557549:4543375"))
    // Local SRG Mod: add("compileOnly", cleanroom.deobf(files("libs/other-mod.jar")))
    // MCP development jar: add("implementation", "group:artifact:version:dev")
    // Ordinary library: add("implementation", "group:artifact:version")
    // Embedded jar: add("contain", "group:artifact:version")
    // Shaded library (enable_shadow=true): add("shade", "group:artifact:version")
    // Relocation rules go in extra.gradle.kts.

    add("contain", "io.github.mrtjp:fabrication-engine:0.1.0-alpha-19") { isTransitive = false }
    add("implementation", "org.scala-lang:scala3-library_3:${providers.gradleProperty("scala_version").get()}")
    // MrTJPCore 3.1+ publishes its MCP jar as the main artifact, with Gradle module metadata.
    add("implementation", "mrtjp.core:mrtjpcore:${providers.gradleProperty("tjpcore_version").get()}")
    add("implementation", cleanroom.deobf("codechicken:CBMultipart-Rescaled:${providers.gradleProperty("fmp_version").get()}"))
    add("implementation", cleanroom.deobf("codechicken.lib:codechickenlib:${providers.gradleProperty("ccl_version").get()}"))
    add("implementation", cleanroom.deobf("mezz:jei:${providers.gradleProperty("jei_version").get()}@jar"))
    add(multipartDevelopmentLibraries.name, "codechicken:CBMultipart-Rescaled:${providers.gradleProperty("fmp_version").get()}") { isTransitive = false }
    // In production FML extracts CBMultipart's ContainedDeps. Expose the same jars in development.
    add("runtimeOnly", files(providers.provider {
        zipTree(multipartDevelopmentLibraries.singleFile).matching { include("*.jar") }.files
    }))
    val scalarJar = providers.gradleProperty("scalar_jar")
    if (scalarJar.isPresent) add("runtimeOnly", cleanroom.deobf(files(scalarJar.get())))
    else add("runtimeOnly", (cleanroom.deobf("curse.maven:scalar-1012168:${providers.gradleProperty("scalar_file").get()}") as ModuleDependency).apply { isTransitive = false })
}
