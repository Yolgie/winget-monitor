plugins {
    kotlin("jvm") version "2.5.0"
    application
}

group = "at.cnoize"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.slf4j:slf4j-api:2.0.20")
    runtimeOnly("ch.qos.logback:logback-classic:1.6.10")

    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("com.google.code.gson:gson:2.15.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

val installedApplication = tasks.installDist.map { it.destinationDir }

tasks.test {
    useJUnitPlatform()
    inputs.dir(installedApplication)
    systemProperty("wingetMonitor.installDir", installedApplication.get().absolutePath)
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("at.cnoize.wingetmonitor.WingetMonitorKt")
}
