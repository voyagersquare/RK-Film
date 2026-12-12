plugins {
    id("org.jetbrains.kotlin.jvm")
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":filmcore"))
}

application {
    mainClass.set("com.voyagersquare.rkfilm.cli.MainKt")
}

tasks.named<JavaExec>("run") {
    // relativne putanje u --args računaju se od korijena repozitorija
    systemProperty("rkfilm.root", rootProject.projectDir.absolutePath)
}
