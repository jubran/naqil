plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }

dependencies {
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

// The class path of the command-line tool that scripts/interop.sh runs.
tasks.register("cliClasspath") {
    val path = sourceSets["test"].runtimeClasspath
    dependsOn("testClasses")
    doLast { println("CP=" + path.asPath) }
}
