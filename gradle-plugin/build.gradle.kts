plugins {
    kotlin("jvm")
    id("com.gradle.plugin-publish") version "2.0.0"
    `java-gradle-plugin`
}

val testPluginClasspath by configurations.creating

dependencies {
    val kotlinVersion: String by project
    val kspVersion: String by project
    implementation("com.google.devtools.ksp:symbol-processing-gradle-plugin:$kspVersion")
    implementation(project(":lib"))
    api(project(":compiler"))
    compileOnly(gradleApi())

    testImplementation(gradleTestKit())
    testImplementation("junit:junit:4.13.2")
    testPluginClasspath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
}

tasks.named<PluginUnderTestMetadata>("pluginUnderTestMetadata") {
    pluginClasspath.from(testPluginClasspath)
}

tasks.named<Test>("test") {
    val compilerProject = project(":compiler")
    val libProject = project(":lib")
    dependsOn(":compiler:jar", ":lib:jvmJar")
    doFirst {
        val compilerJar = compilerProject.tasks.named<Jar>("jar").get().archiveFile.get().asFile
        val compilerDeps = compilerProject.configurations.getByName("runtimeClasspath").files
        val libJar = libProject.tasks.named<Jar>("jvmJar").get().archiveFile.get().asFile
        systemProperty("k2d.compilerClasspath", (listOf(compilerJar) + compilerDeps).joinToString(File.pathSeparator) { it.absolutePath })
        systemProperty("k2d.libJar", libJar.absolutePath)
    }
}

group = "com.glureau.k2d"
tasks.named<Jar>("jar") {
    manifest {
        attributes(
            "Implementation-Title" to project.name,
            // Critical for the plugin to setup the compiler with the same version.
            "Implementation-Version" to project.version,
        )
    }
}

gradlePlugin {
    website = "https://github.com/glureau/k2d"
    vcsUrl = "https://github.com/glureau/k2d"

    plugins {
        create("k2d") {
            id = "com.glureau.k2d"
            implementationClass = "com.glureau.k2d.K2DPlugin"
            displayName = "Kotlin to Documentation"
            description = "Generate markdown content from Kotlin code"
            tags = listOf("k2d", "kotlin", "documentation")
        }
    }
}

kotlin {
    jvmToolchain(17)
}
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
