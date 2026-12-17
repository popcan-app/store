import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
}

val release = Properties().apply { rootProject.file("version.properties").inputStream().use(::load) }

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

android {
    namespace = "app.popcan.store"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "app.popcan.store"
        minSdk = 36
        targetSdk = 36
        versionCode = release.getProperty("versionCode").toInt()
        versionName = release.getProperty("versionName")
    }

    testBuildType = "release"

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = null
            vcsInfo.include = false
        }
    }

    androidResources {
        ignoreAssetsPatterns += "PublicSuffixDatabase.list"
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        resources.excludes += listOf(
            "com/aurora/gplayapi/device/**",
            "DebugProbesKt.bin",
            "META-INF/androidx/**",
            "META-INF/native-image/**",
            "META-INF/org/jetbrains/**",
            "core/**",
            "google/protobuf/**",
            "META-INF/*.version",
            "META-INF/**/*.pro",
            "META-INF/versions/**",
            "kotlin/**",
            "kotlin-tooling-metadata.json",
        )
    }

    lint {
        checkReleaseBuilds = false
        warningsAsErrors = true
        abortOnError = true
        disable += listOf(
            "GradleDependency",
            "AndroidGradlePluginVersion",
            "NewerVersionAvailable",
            "OldTargetApi",
        )
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.maxHeapSize = "2g"
                it.systemProperty("fuzz.iterations", providers.gradleProperty("fuzz.iterations").getOrElse("2000"))
                providers.gradleProperty("fuzz.seed").orNull?.let { seed -> it.systemProperty("fuzz.seed", seed) }
            }
        }
    }
}

val licenceAssets = tasks.register<Sync>("licenceAssets") {
    from(rootProject.file("LICENSE")) { rename { "GPL-3.0.txt" } }
    from(rootProject.file("LICENSES"))
    from(rootProject.file("NOTICE")) { rename { "NOTICE.txt" } }
    into(layout.buildDirectory.dir("licences/licences"))
}

android.sourceSets.getByName("main").assets.directories.add(layout.buildDirectory.dir("licences").get().asFile.path)
tasks.named("preBuild") { dependsOn(licenceAssets) }

val robolectricAndroid: Configuration by configurations.creating { isTransitive = false }

dependencies {
    implementation(libs.gplayapi)
    implementation(libs.coroutines.core)
    implementation(libs.okhttp)
    implementation(libs.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.protobuf.javalite)
    testImplementation(libs.robolectric)
    robolectricAndroid(libs.robolectric.android)
}

val robolectricJars = tasks.register<Sync>("robolectricJars") {
    from(robolectricAndroid)
    into(layout.buildDirectory.dir("robolectric"))
}

tasks.withType<Test>().configureEach {
    dependsOn(robolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", layout.buildDirectory.dir("robolectric").get().asFile.path)
    systemProperty("store.root", rootProject.projectDir.path)
    val networkTests = providers.gradleProperty("network").isPresent
    useJUnit {
        if (networkTests) includeCategories("app.popcan.store.Network") else excludeCategories("app.popcan.store.Network")
    }
    if (networkTests) {
        outputs.upToDateWhen { false }
        testLogging.showStandardStreams = true
    }
}

val librarySources: Configuration by configurations.creating { isTransitive = false }

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val ids = variant.runtimeConfiguration.incoming.artifactView {
        attributes.attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar")
    }.artifacts.resolvedArtifacts.map { artifacts ->
        artifacts.map { it.id.componentIdentifier }.filterIsInstance<ModuleComponentIdentifier>()
            .map { "${it.group}:${it.module}:${it.version}" }.distinct().sorted()
    }
    librarySources.dependencies.addAllLater(ids.map { list -> list.map { project.dependencies.create("$it:sources@jar") } })

    tasks.register("libraries") {
        val output = layout.buildDirectory.file("libraries.txt")
        inputs.property("ids", ids)
        outputs.file(output)
        doLast { output.get().asFile.writeText(ids.get().joinToString("\n", postfix = "\n")) }
    }
}

tasks.register<Sync>("librarySources") {
    from(librarySources)
    into(layout.buildDirectory.dir("library-sources"))
}
