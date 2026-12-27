plugins {
    kotlin("jvm") version "2.4.21"
}

kotlin { jvmToolchain(21) }

repositories { mavenCentral() }

dependencies {
    implementation("tools.jackson.core:jackson-core:3.3.1")
    testImplementation(kotlin("test"))
}

// 훅은 java -jar로 바로 실행하므로 의존 라이브러리까지 한 파일에 담는다.
tasks.jar {
    manifest { attributes("Main-Class" to "MainKt") }
    from(configurations.runtimeClasspath.map { files -> files.map { zipTree(it) } })
    exclude("META-INF/versions/**", "META-INF/maven/**", "META-INF/*.kotlin_module", "module-info.class")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    // JVM은 JAR가 바뀌어도 빠른 시작용 캐시를 다시 만들지 않으므로, 지워서 다음 실행 때 새로 만들게 한다.
    val startupCache = layout.buildDirectory.file("trajectory-eval.jsa").get().asFile
    doLast { startupCache.delete() }
}

// hook.sh는 build/built보다 새로운 소스가 있으면 다시 빌드하라고 알린다. JAR의 시각은 내용이 같으면 바뀌지 않아 쓸 수 없다.
val hook by tasks.registering {
    description = "Claude Code 훅이 실행할 JAR를 만든다."
    dependsOn(tasks.jar)
    val stamp = layout.buildDirectory.file("built").get().asFile
    doLast { stamp.writeText("") }
}

tasks.assemble { dependsOn(hook) }

tasks.test { useJUnitPlatform() }
