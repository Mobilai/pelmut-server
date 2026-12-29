import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

/** Der Server zählt für sich, unabhängig von der App. Erhöht wird nur, wenn sich an ihm etwas ändert. */
val serverVersion = providers.fileContents(layout.projectDirectory.file("VERSION")).asText.map { it.trim() }

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(libs.zxing.core) // QR-Code zum Einrichten
    testImplementation(kotlin("test"))
}

tasks.test {
    useJUnitPlatform()
    // Wie im Betrieb, siehe serve() in Main.kt
    for (k in listOf("parallelism", "maxPoolSize")) systemProperty("jdk.virtualThreadScheduler.$k", 128)
}

/** Eine einzige Datei mit allem, was der Server braucht: java -jar pelmut-server.jar */
tasks.register<Jar>("serverJar") {
    archiveFileName.set("pelmut-server.jar")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest { attributes("Main-Class" to "app.pelmut.server.MainKt", "Implementation-Version" to serverVersion.get()) }
    from(sourceSets.main.get().output)
    from(configurations.runtimeClasspath.map { cp -> cp.map { if (it.isDirectory) it else zipTree(it) } })
    from("LICENSE")
    exclude("META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA", "module-info.class", "META-INF/versions/*/module-info.class")
}

/** Im fertigen Paket liegt das Jar schon daneben, gebaut wird dort nur noch das Image. */
val bundleFiles = tasks.register("bundleFiles") {
    val source = file("Dockerfile")
    val out = layout.buildDirectory.dir("bundle")
    inputs.file(source)
    outputs.dir(out)
    doLast {
        val docker = source.readText()
        val dir = out.get().asFile.apply { mkdirs() }
        File(dir, "Dockerfile").writeText(docker.substring(docker.indexOf("# ---- Laufzeit")).replace("--from=build /src/build/dist/", ""))
    }
}

/** Fertiges Paket zum Kopieren auf einen Server, auch ohne Docker: ./gradlew bundle */
tasks.register<Tar>("bundle") {
    val name = "pelmut-server-${serverVersion.get()}"
    archiveFileName.set("$name.tar.gz")
    destinationDirectory.set(layout.buildDirectory.dir("dist"))
    compression = Compression.GZIP
    into(name)
    from(tasks.named("serverJar"), bundleFiles)
    from(".env.example", "compose.yaml", "compose.bauen.yaml", "pelmut-server.sh", "pelmut-server.service", "LICENSE", "VERSION", "README.md", "CHANGELOG.md")
    from("docs/SELBST-HOSTEN.md") { into("docs") }
}
