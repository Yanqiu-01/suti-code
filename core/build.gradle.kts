plugins { id("org.jetbrains.kotlin.jvm") }
kotlin { jvmToolchain(17); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
 // Android supplies XmlPullParser; use the JVM implementation for host tests only.
 compileOnly("net.sf.kxml:kxml2:2.3.0")
 testImplementation("net.sf.kxml:kxml2:2.3.0")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
 implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
 implementation("com.squareup.okhttp3:okhttp:4.12.0")
 implementation("org.jsoup:jsoup:1.23.2")
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
}

// The end-to-end Agent test launches this exact Python runner, so changes invalidate cached tests.
tasks.withType<Test>().configureEach {
    inputs.file(rootProject.file("tools/andcode-runner.py"))
}

// Runs the production installer against the real checksum-pinned first-install image.
tasks.register<JavaExec>("verifyLocalImage") {
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("dev.andcode.core.LocalEnvironmentImageProbe")
    args(providers.gradleProperty("runtimeImage").orElse(rootProject.file("build/local-runtime/ubuntu-base.tar.gz").path).get(), rootProject.file("build-logs/local-image.json").path)
}
