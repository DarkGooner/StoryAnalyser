plugins { alias(libs.plugins.kotlin.jvm) }

// Target Java 17 bytecode with whatever JDK runs Gradle (no toolchain download needed).
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    api(project(":parser:api"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(project(":domain"))
    testImplementation(libs.kotlinx.coroutines.test)
}
