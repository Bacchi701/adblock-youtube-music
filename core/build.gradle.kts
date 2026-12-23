plugins {
    alias(libs.plugins.kotlin.jvm)
}

/** Logica sin Android: la app depende de este modulo y nunca al reves. */
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Estas pruebas ejecutan los scripts reales de la app: si cambian, hay que repetirlas.
tasks.test {
    inputs.dir(rootProject.file("app/src/main/assets"))
        .withPropertyName("scriptsDeLaApp")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
