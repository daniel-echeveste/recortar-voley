// Núcleo del detector en Kotlin puro (sin Android): se usa en la app y se
// valida en el PC contra la herramienta de Python con la tarea "validar".
plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
}

// ./gradlew :nucleo:validar --args="detector"   (ver Validar.kt)
tasks.register<JavaExec>("validar") {
    group = "verification"
    description = "Compara el núcleo Kotlin con los resultados de Python"
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.lascanterasbeachvolley.autorrecorte.nucleo.ValidarKt")
    maxHeapSize = "6g"
    workingDir = rootProject.projectDir.parentFile
}
