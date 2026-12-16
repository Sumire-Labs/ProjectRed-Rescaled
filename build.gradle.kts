import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import groovy.json.JsonOutput
import me.modmuss50.mpp.ModPublishExtension
import me.modmuss50.mpp.ReleaseType
import net.minecraftforge.renamer.gradle.RenameJar
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.attributes.java.TargetJvmEnvironment
import org.gradle.api.attributes.java.TargetJvmVersion
import org.jetbrains.gradle.ext.Gradle
import org.jetbrains.gradle.ext.runConfigurations
import org.jetbrains.gradle.ext.settings

plugins {
    id("com.cleanroommc.versioning") version "3.4.0"
    `java-library`
    // ProjectRed: Scala 3 modules.
    scala
    `maven-publish`
    id("com.cleanroommc.cleanroomgradle")
    id("com.cleanroommc.tokenenvoy") version "3.0.0"
    id("com.gradleup.shadow") version "9.6.1" apply false
    id("org.jetbrains.gradle.plugin.idea-ext") version "1.4.1"
    id("me.modmuss50.mod-publish-plugin") version "2.2.1" apply false
}

fun propertyString(name: String): String = providers.gradleProperty(name).get()
fun propertyFlag(name: String): Boolean = propertyString(name).toBoolean()

val modId = propertyString("mod_id")
val modName = propertyString("mod_name")
val modLicense = propertyString("mod_license").trim()
val modPackage = propertyString("root_package")
val modVersion = version.toString()
val mixinEnabled = propertyFlag("enable_mixin")
val shadowEnabled = propertyFlag("enable_shadow")
val testingEnabled = propertyFlag("enable_junit_testing")
val configuredTransformers = providers.gradleProperty("access_transformers").orElse("").get()
    .split(Regex("\\s+")).filter(String::isNotBlank)
val atEnabled = providers.gradleProperty("use_access_transformer").map(String::toBoolean)
    .orElse(configuredTransformers.isNotEmpty()).get()
val accessTransformerNames = if (atEnabled) configuredTransformers.ifEmpty { listOf("${modId}_at.cfg") } else emptyList()
val configuredCoremod = providers.gradleProperty("coremod_plugin_class").orElse("").get()
val coremodEnabled = providers.gradleProperty("enable_coremod").map(String::toBoolean)
    .orElse(configuredCoremod.isNotBlank()).get()
val coremodClass = if (coremodEnabled) configuredCoremod.ifBlank { "$modPackage.core.LoadingPlugin" } else ""

group = modPackage
// ProjectRed: release.yml, the smoke scripts and the Brynhildr instance use this jar name.
base.archivesName.set("ProjectRed-Rescaled")
scala { scalaVersion.set(propertyString("scala_version")) }
tasks.withType<ScalaCompile>().configureEach {
    options.encoding = "UTF-8"
    scalaCompileOptions.additionalParameters = listOf("-release:25", "-Ximport-suggestion-timeout:0")
}
require(modId.matches(Regex("[a-z][a-z0-9_-]*"))) {
    "mod_id must start with a lowercase letter and contain only lowercase letters, numbers, underscores or hyphens."
}

if (shadowEnabled) apply(plugin = "com.gradleup.shadow")

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(25))
    if (propertyFlag("generate_sources_jar")) withSourcesJar()
    if (propertyFlag("generate_javadocs_jar")) withJavadocJar()
}

val contain = configurations.create("contain")
val containedFiles = contain.elements
configurations.implementation { extendsFrom(contain) }
if (shadowEnabled) {
    val shade = configurations.create("shade")
    configurations.implementation { extendsFrom(shade) }
}
listOfNotNull(contain, configurations.findByName("shade")).forEach { embedded ->
    embedded.isCanBeConsumed = false
    embedded.attributes {
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
        attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
        attributeProvider(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, java.toolchain.languageVersion.map { it.asInt() })
    }
}

dependencies {
    implementation(cleanroom.userdev(propertyString("cleanroom_version")) {
        accessTransformers.from(accessTransformerNames.map { "src/main/resources/META-INF/$it" })
    })
    if (propertyFlag("enable_jetbrains_annotations")) {
        compileOnly("org.jetbrains:annotations:26.1.0")
    }
    if (propertyFlag("use_asset_mover")) {
        implementation("com.cleanroommc:assetmover:${propertyString("asset_mover_version")}")
    }
    if (testingEnabled) {
        testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
        testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    }
}
if (mixinEnabled) {
    // Match the compile-only APIs to the processors selected from this Loader.
    configurations.compileOnly.get().dependencies.addAllLater(providers.provider {
        configurations.annotationProcessor.get().allDependencies.filter {
            it.group == "com.cleanroommc" && it.name in setOf("cleanmix", "mixinextras-common")
        }.map { (it.copy() as ModuleDependency).apply { isTransitive = false } }
    })
}

sourceSets.main {
    val packagePath = modPackage.replace('.', '/')
    val enabledTransformers = accessTransformerNames
    if (!mixinEnabled) java.exclude("$packagePath/mixin/**")
    if (coremodClass.isBlank()) java.exclude("$packagePath/core/**")
    resources.exclude {
        it.path.startsWith("META-INF/") && it.name.endsWith("_at.cfg") &&
            it.path.removePrefix("META-INF/") !in enabledTransformers
    }
    if (!mixinEnabled) resources.exclude("*.mixin.json")
}
if (!testingEnabled) sourceSets.test {
    java.setSrcDirs(emptyList<String>())
    scala.setSrcDirs(emptyList<String>())
    resources.setSrcDirs(emptyList<String>())
}

tokenEnvoy {
    sourceSet("main") {
        set("MOD_ID", modId)
        // ProjectRed: dependency ranges in mcmod.info.
        set("CLEANROOM_VERSION", propertyString("cleanroom_version"))
        set("SCALA_VERSION", propertyString("scala_version"))
        set("CCL_VERSION", propertyString("ccl_version"))
        set("TJPCORE_VERSION", propertyString("tjpcore_version"))
        set("FMP_VERSION", propertyString("fmp_version"))
        set("MOD_NAME", modName)
        set("MOD_VERSION", modVersion)
        set("MOD_UPDATE_JSON", propertyString("mod_update_json"))
        set("MOD_PACKAGE", modPackage)
        set("CLIENT_PROXY", "$modPackage.proxy.ClientProxy")
        set("SERVER_PROXY", "$modPackage.proxy.CommonProxy")
        set("MIXIN_REFMAP", providers.gradleProperty("cg.userdev.refmap"))
        set("MOD_ID_JSON", JsonOutput.toJson(modId))
        set("MOD_NAME_JSON", JsonOutput.toJson(modName))
        set("MOD_VERSION_JSON", JsonOutput.toJson(modVersion))
        set("MOD_DESCRIPTION_JSON", JsonOutput.toJson(propertyString("mod_description")))
        set("MOD_AUTHORS_JSON", JsonOutput.toJson(propertyString("mod_authors").split(',').map(String::trim).filter(String::isNotBlank)))
        set("MOD_CREDITS_JSON", JsonOutput.toJson(propertyString("mod_credits")))
        set("MOD_URL_JSON", JsonOutput.toJson(propertyString("mod_url")))
        set("MOD_UPDATE_JSON_JSON", JsonOutput.toJson(propertyString("mod_update_json")))
        set("MOD_LOGO_JSON", JsonOutput.toJson(propertyString("mod_logo_path")))
        set("MOD_ISSUE_TRACKER_JSON", JsonOutput.toJson(propertyString("mod_issue_tracker")))
        set("MOD_LICENSE_JSON", JsonOutput.toJson(modLicense))
        set("PACK_DESCRIPTION_JSON", JsonOutput.toJson("$modName Resources"))
        classes { include("**/*.class") }
        resources { include("mcmod.info", "pack.mcmeta", "*.mixin.json") }
    }
}

tasks.processResources {
    filteringCharset = "UTF-8"
    rename("modid.mixin.json", "$modId.mixin.json")
}
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
tasks.withType<Jar>().configureEach {
    // ProjectRed: verifyDistribution checks META-INF/LICENSE.md.
    from(listOf("LICENSE.md", "README.md")) { into("META-INF") }
    from("gradle/TEMPLATE-LICENSE.md") { into("META-INF") }
    if (name == "jar" || name == "shadowJar") {
        val embeddedFiles = containedFiles
        doFirst {
            val files = embeddedFiles.get()
            if (files.isNotEmpty()) {
                (this as Jar).manifest.attributes(
                    "ContainedDeps" to files.joinToString(" ") { it.asFile.name },
                    "NonModDeps" to "true"
                )
            }
        }
    }
}
tasks.test {
    enabled = testingEnabled
    // src/test contains in-game Forge regression fixtures; :runServer executes them.
    failOnNoDiscoveredTests.set(false)
    useJUnitPlatform()
    testLogging.showStandardStreams = propertyFlag("show_testing_output")
}

apply(from = "gradle/scripts/dependencies.gradle.kts")
apply(from = "gradle/scripts/mixin.gradle.kts")
apply(from = "gradle/scripts/runs.gradle.kts")

idea {
    module {
        inheritOutputDirs = true
        isDownloadSources = true
    }
    project {
        settings {
            runConfigurations {
                // ProjectRed: scope to the root project; module run tasks are disabled.
                create("1. Build", Gradle::class.java) { taskNames = listOf(":build") }
                create("2. Run Client", Gradle::class.java) { taskNames = listOf(":runClient") }
                create("3. Run Server", Gradle::class.java) { taskNames = listOf(":runServer") }
            }
        }
    }
}

tasks.jar {
    duplicatesStrategy = DuplicatesStrategy.FAIL
    from(contain) { into("/") }
    manifest {
        attributes("ModType" to "CRL")
        if (mixinEnabled) attributes("MixinConfigs" to "$modId.mixin.json")
        if (accessTransformerNames.isNotEmpty()) attributes("FMLAT" to accessTransformerNames.joinToString(" "))
        if (coremodClass.isNotBlank()) {
            attributes("FMLCorePlugin" to coremodClass)
            if (propertyFlag("coremod_includes_mod")) {
                attributes("FMLCorePluginContainsFMLMod" to "true", "ForceLoadAsMod" to "true")
            }
        }
    }
}
if (shadowEnabled) {
    val shadowJar = tasks.named<ShadowJar>("shadowJar") {
        dependsOn(tasks.jar)
        configurations = listOf(project.configurations.getByName("shade"))
        archiveClassifier.set("shadow-mcp")
        destinationDirectory.set(layout.buildDirectory.dir("intermediates/shadow"))
        from(contain) { into("/") }
    }
    tasks.named<RenameJar>("reobfJar") {
        from(shadowJar)
        archiveClassifier.set("")
    }
}

val modDescription = propertyString("mod_description")
val modUrl = propertyString("mod_url")
// Like ForgeDevEnv: the repository name defaults to mod_name, without whitespace.
// It names the publish task (publishMavenJavaPublicationTo<Name>Repository) and the <Name>Username/Password properties.
val mavenName = propertyString("maven_name").ifBlank { modName }.replace(Regex("\\s"), "")
val mavenUrl = propertyString("maven_url")
val curseforgeProjectId = propertyString("curseforge_project_id")
val modrinthProjectId = propertyString("modrinth_project_id")
val remotePublishing = propertyFlag("publish_to_maven")
val localPublishing = propertyFlag("publish_to_local_maven")
val clientSide = propertyFlag("client_side")
val serverSide = propertyFlag("server_side")
require(clientSide || serverSide) { "At least one of client_side and server_side must be true." }
val reobfJar = tasks.named<RenameJar>("reobfJar")

if (remotePublishing || localPublishing) {
    configure<PublishingExtension> {
        publications {
            create<MavenPublication>("mavenJava") {
                from(components["java"])
                groupId = modPackage
                artifactId = modId
                artifact(reobfJar) { classifier = "srg" }
                pom {
                    name.set(modName)
                    description.set(modDescription)
                    if (modUrl.isNotBlank()) url.set(modUrl)
                    if (modLicense.isNotBlank()) licenses {
                        license {
                            name.set(modLicense)
                            // SPDX list page; LicenseRef-* ids have none.
                            if (modLicense.matches(Regex("[A-Za-z0-9.+-]+")) && !modLicense.startsWith("LicenseRef-")) {
                                url.set("https://spdx.org/licenses/$modLicense.html")
                            }
                            distribution.set("repo")
                        }
                    }
                }
            }
        }
        if (remotePublishing && !localPublishing) {
            require(mavenUrl.isNotBlank()) { "Set maven_url before enabling publish_to_maven." }
            repositories {
                maven {
                    name = mavenName
                    url = uri(mavenUrl)
                    credentials {
                        // ForgeDevEnv's MAVEN_USER and MAVEN_PASS work too. Unset Actions secrets arrive as "".
                        fun firstSet(vararg names: String) = names.map { providers.environmentVariable(it) }
                            .reduce { first, next -> first.filter(String::isNotBlank).orElse(next) }
                            .filter(String::isNotBlank)
                        username = firstSet("MAVEN_USERNAME", "MAVEN_USER")
                            .orElse(providers.gradleProperty("${mavenName}Username")).orNull
                        password = firstSet("MAVEN_PASSWORD", "MAVEN_PASS")
                            .orElse(providers.gradleProperty("${mavenName}Password")).orNull
                    }
                }
            }
        }
    }
}

// Cleanroom ships MixinBooter, so only AssetMover is a required Mod.
// ProjectRed: CurseForge slug to Modrinth slug; Scalar is CurseForge-only.
val requiredMods = listOfNotNull(
    if (propertyFlag("use_asset_mover")) "assetmover" to "assetmover" else null,
    "codechicken-lib-cre" to "codechicken-lib-cre",
)
val curseforgeOnlyRequiredMods = listOf("scalar")
apply(plugin = "me.modmuss50.mod-publish-plugin")
configure<ModPublishExtension> {
    // publish.yml passes the jar attached to the GitHub Release, so publishMods doesn't rebuild it.
    // Choose at configuration time: orElse() would drop the task dependency on reobfJar.
    val publishJar = providers.gradleProperty("publish_jar").orNull
    if (publishJar != null) file.set(layout.projectDirectory.file(publishJar))
    else file.set(reobfJar.flatMap { it.output })
    version.set(modVersion)
    displayName.set("$modName $modVersion")
    type.set(versioning.stage.map { stage ->
        when (stage.name) {
            "ALPHA" -> ReleaseType.ALPHA
            "BETA", "RC" -> ReleaseType.BETA
            else -> ReleaseType.STABLE
        }
    })
    modLoaders.add("forge")
    maxRetries.set(5)
    val notes = providers.environmentVariable("CHANGELOG_FILE").orElse("RELEASE_NOTES.md")
    changelog.set(providers.fileContents(layout.projectDirectory.file(notes)).asText.orElse(""))
    if (curseforgeProjectId.isNotBlank()) {
        curseforge {
            projectId.set(curseforgeProjectId)
            accessToken.set(providers.environmentVariable("CURSEFORGE_TOKEN"))
            minecraftVersions.add("1.12.2")
            client.set(clientSide)
            server.set(serverSide)
            javaVersions.add(JavaVersion.VERSION_25)
            requiredMods.forEach { requires(it.first) }
            curseforgeOnlyRequiredMods.forEach { requires(it) }
        }
    }
    if (modrinthProjectId.isNotBlank()) {
        modrinth {
            projectId.set(modrinthProjectId)
            accessToken.set(providers.environmentVariable("MODRINTH_TOKEN"))
            minecraftVersions.add("1.12.2")
            requiredMods.forEach { requires(it.second) }
        }
    }
}
apply(from = "gradle/scripts/verification.gradle.kts")
apply(from = "gradle/scripts/extra.gradle.kts")

// ProjectRed: release.yml marks every type except "stable" as a GitHub prerelease.
val releaseType = versioning.stage.map { stage ->
    when (stage.name) {
        "ALPHA" -> "alpha"
        "BETA", "RC" -> "beta"
        else -> "stable"
    }
}
tasks.register("printReleaseType") {
    inputs.property("releaseType", releaseType)
    doLast { println(inputs.properties.getValue("releaseType")) }
}
val publishMaven = remotePublishing && !localPublishing
val publishCurseforge = curseforgeProjectId.isNotBlank()
val publishModrinth = modrinthProjectId.isNotBlank()
// A plain String: a provider of reobfJar's output would make this task build the jar.
val distributionJarName = reobfJar.get().output.get().asFile.name
tasks.register("printReleaseInfo") {
    // Plain values only: the configuration cache can't store a lambda that reaches into the build script.
    val info = mapOf(
        "version" to modVersion, "jar" to distributionJarName, "maven" to publishMaven,
        "curseforge" to publishCurseforge, "modrinth" to publishModrinth
    )
    inputs.property("info", releaseType.map { type -> JsonOutput.toJson(info + ("type" to type)) })
    doLast { println(inputs.properties.getValue("info")) }
}
