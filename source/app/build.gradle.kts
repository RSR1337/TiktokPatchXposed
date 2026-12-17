import com.android.build.api.artifact.SingleArtifact
import com.android.build.gradle.tasks.GenerateBuildConfig
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

plugins {
    alias(libs.plugins.android.application)
}

// Opt in to the Android UI suite without loading emulator images for ordinary builds.
val settingsUiTests = providers.gradleProperty("settingsUiTests").orNull == "true"

android {
    namespace = "com.golda.patchertiktok"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.golda.patchertiktok"
        minSdk = 27
        targetSdk = 37
        versionCode = 54
        versionName = "4.5.0"
    }
    buildFeatures {
        buildConfig = true
    }
    androidResources {
        // UI strings live in code; only the LSPosed description is localized as a resource.
        localeFilters += listOf("en", "ru", "uk", "be", "de", "es", "pt", "fr", "it", "pl", "tr", "in", "ar", "zh")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    if (settingsUiTests) {
        sourceSets.getByName("testDebug").java.directories.add("src/settingsUiTest/java")
        testOptions.unitTests.isIncludeAndroidResources = true
    }
    packaging {
        // META-INF/xposed/* is the modern module descriptor and must stay in the APK.
        resources.excludes += listOf("META-INF/*", "META-INF/androidx/**", "META-INF/com/**", "kotlin/**", "**.properties")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    lint {
        // ModSettingsActivity is created by the hook inside TikTok, not from this manifest.
        disable += "Instantiatable"
    }
}

// AGP 9.5 writes its file notice as Javadoc before the package. JDK 23 checks for an
// attached declaration. Keep the notice as an ordinary file comment on every generation.
tasks.withType<GenerateBuildConfig>().configureEach {
    val generatedSources = sourceOutputDir
    doLast {
        val dir = generatedSources.orNull?.asFile ?: return@doLast
        dir.walkTopDown().filter { it.name == "BuildConfig.java" }.forEach { file ->
            val source = file.readText()
            if (source.startsWith("/**") && "Automatically generated file" in source.substringBefore("*/")) {
                file.writeText(source.replaceFirst("/**", "/*"))
            }
        }
    }
}

// Core is used only for its Java helpers. Its receiver permission and component factory
// belong to neither the standalone module nor TikTok. Process the actual APK manifest,
// since the JVM test manifest is assembled separately without library declarations.
abstract class ModuleManifest : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputManifest: RegularFileProperty
    @get:OutputFile abstract val outputManifest: RegularFileProperty

    @TaskAction fun generate() {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(inputManifest.get().asFile)
        val root = xml.documentElement
        val receiver = root.getAttribute("package") + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        for (i in root.childNodes.length - 1 downTo 0) {
            val node = root.childNodes.item(i) as? org.w3c.dom.Element ?: continue
            when (node.tagName) {
                "permission", "uses-permission" -> if (node.getAttribute("android:name") == receiver) {
                    root.removeChild(node)
                }
                "application" -> if (node.getAttribute("android:appComponentFactory") == "androidx.core.app.CoreComponentFactory") {
                    node.removeAttribute("android:appComponentFactory")
                }
            }
        }
        TransformerFactory.newInstance().newTransformer().transform(DOMSource(xml), StreamResult(outputManifest.get().asFile))
    }
}

androidComponents.onVariants { variant ->
    val task = tasks.register<ModuleManifest>("prepare${variant.name.replaceFirstChar { it.uppercase() }}ModuleManifest")
    variant.artifacts.use(task)
        .wiredWithFiles(ModuleManifest::inputManifest, ModuleManifest::outputManifest)
        .toTransform(SingleArtifact.MERGED_MANIFEST)
}

dependencies {
    // WindowInsetsControllerCompat uses SimpleArrayMap. Keep the host's Kotlin runtime separate.
    implementation(libs.androidx.core) { isTransitive = false }
    implementation(libs.androidx.collection) { isTransitive = false }
    implementation(libs.gifdecoder) { isTransitive = false }
    compileOnly(libs.androidx.annotation)
    compileOnly(libs.annotation.optin)
    compileOnly(libs.libxposed.annotation)
    testImplementation(libs.junit)
    testImplementation(libs.json)
    if (settingsUiTests) {
        testImplementation(libs.robolectric)
        // Robolectric references android.annotation.RequiresApi, absent from the public SDK.
        // Keep the rest of android-all off the classpath so tests still compile against public APIs.
        val framework = configurations.detachedConfiguration(create(libs.test.framework.get()))
        val annotations = tasks.register<Jar>("extractRobolectricAnnotations") {
            from(framework.elements.map { zipTree(it.single().asFile) })
            include("android/annotation/RequiresApi.class")
            archiveFileName.set("robolectric-annotations.jar")
            destinationDirectory.set(layout.buildDirectory.dir("intermediates/robolectric-annotations"))
        }
        testCompileOnly(files(annotations.flatMap { it.archiveFile }))
        testCompileOnly(libs.androidx.annotation)
        testCompileOnly(libs.annotation.optin)
    }
    compileOnly(libs.libxposed.api)
    compileOnly(files("libs/xposed-api-82.jar"))
}

if (settingsUiTests) {
    tasks.withType<Test>().configureEach {
        systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
        systemProperty("maven.repo.local", File(gradle.gradleUserHomeDir, "robolectric"))
        maxHeapSize = "1536m"
    }
}
