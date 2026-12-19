buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("com.android.tools.build:gradle:9.5.2")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.2.10")
    }
}

allprojects {
    repositories {
        google()
        mavenCentral()
    }
}

tasks.register("clean").configure {
    delete("build")
}

// Runs the Tauri CLI development flow, which starts Vite, builds/installs the app, and launches it.
tasks.register<Exec>("tauriAndroidDev") {
    workingDir = rootProject.projectDir.resolve("../../..")
    commandLine("cmd", "/c", "npm", "run", "android:dev")
}

