import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeHotReload)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(projects.core)
    implementation(compose.desktop.currentOs)
    implementation(libs.compose.components.resources)
    implementation(libs.compose.material3)
    implementation(libs.filekit.dialogs)
    implementation(libs.kotlinx.coroutines.swing)

    testImplementation(testFixtures(projects.core))
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnitPlatform()
    maxParallelForks = 3
    listOf("LEGIT_SCREENSHOTS", "LEGIT_SCREENSHOT_REPO", "LEGIT_SCREENSHOT_COMMIT").forEach {
        inputs.property(it, providers.environmentVariable(it).orElse(""))
    }
}

val appVersion = "1.0.1"
val appDescription = "A desktop Git client with a commit graph."
val logo = layout.projectDirectory.file("src/main/composeResources/drawable/logo.png")

/** Tells the app its own version, which it shows in the settings menu. */
val versionFolder = layout.buildDirectory.dir("generated/version")
val writeVersion = tasks.register<WriteProperties>("writeVersion") {
    destinationFile = versionFolder.map { it.file("version.properties") }
    property("version", appVersion)
}

sourceSets.main {
    resources.srcDir(files(versionFolder) { builtBy(writeVersion) })
}

compose {
    desktop {
        application {
            mainClass = "legit.app.MainKt"

            nativeDistributions {
                // Linux has packageDeb instead.
                targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
                packageName = "legit"
                packageVersion = appVersion
                description = appDescription

                modules("java.instrument", "jdk.security.auth", "jdk.unsupported")

                linux {
                    iconFile = logo
                }
            }
        }
    }

    resources {
        packageOfResClass = "legit.app"
    }
}

/**
 * Makes the installer for Linux. The plugin can't change what the computer's list of apps shows, so this gives jpackage the
 * entry in `packaging`. Its StartupWMClass is what the window calls itself, which comes from the main class's name.
 */
val packageDeb = tasks.register<Exec>("packageDeb") {
    group = "compose desktop"
    description = "Makes a .deb installer"

    val app = tasks.named<AbstractJPackageTask>("createDistributable").flatMap { it.destinationDir }
    val entry = layout.projectDirectory.dir("packaging")
    val output = layout.buildDirectory.dir("compose/binaries/main/deb")

    inputs.dir(app)
    inputs.dir(entry)
    inputs.file(logo)
    outputs.dir(output)

    executable = providers.systemProperty("java.home").get() + "/bin/jpackage"
    // Without the shortcut there's no entry at all.
    args("--type", "deb", "--name", "legit", "--app-version", appVersion, "--description", appDescription, "--linux-shortcut")
    args("--resource-dir", entry.asFile.path, "--icon", logo.asFile.path)
    argumentProviders.add {
        listOf("--app-image", app.get().dir("legit").asFile.path, "--dest", output.get().asFile.path)
    }
}

if (System.getProperty("os.name") == "Linux") {
    tasks.matching { it.name == "packageDistributionForCurrentOS" }.configureEach { dependsOn(packageDeb) }
}
