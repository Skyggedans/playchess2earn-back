import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("org.springframework.boot") version "3.5.13"
    id("io.spring.dependency-management") version "1.1.7"
    kotlin("jvm") version "2.3.21"
    kotlin("kapt") version "2.3.21"
    kotlin("plugin.spring") version "2.3.21"
    kotlin("plugin.jpa") version "2.3.21"
    kotlin("plugin.lombok") version "2.3.21"
    kotlin("plugin.allopen") version "2.3.21"
    id("io.freefair.lombok") version "9.5.0"
}

group = "com.playchess2earn"
version = "0.0.1-SNAPSHOT"

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

repositories {
    mavenCentral()
    mavenLocal()
    maven { url = uri("https://jitpack.io") }
}

allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.Embeddable")
    annotation("jakarta.persistence.MappedSuperclass")
}

kapt {
    keepJavacAnnotationProcessors = true
}

springBoot {
    mainClass.set("com.playchess2earn.chess.ChessApplicationKt")
    // Emits META-INF/build-info.properties so Spring's BuildProperties bean
    // is available at runtime (used by HomeController).
    buildInfo()
}

extra["awsSdkVersion"] = "2.31.0"
extra["springCloudGcpVersion"] = "7.4.6" // 8.x requires Spring Boot 4.0
extra["springCloudVersion"] = "2025.0.0" // 2025.1.x requires Spring Boot 4.0
extra["springModulithVersion"] = "1.4.11"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    // Prometheus scrape endpoint (/actuator/prometheus) + Micrometer registry.
    implementation("io.micrometer:micrometer-registry-prometheus")
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-client")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    // TCP client used by Spring's STOMP broker relay to connect to RabbitMQ.
    implementation("io.projectreactor.netty:reactor-netty")
    implementation("org.springframework.boot:spring-boot-configuration-processor")
    implementation("org.springframework.security:spring-security-messaging")
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.springframework.modulith:spring-modulith-starter-jdbc")
    // Already at runtime through the starters; compiled against for the
    // listener a publication is for (TargetEventPublication), by which the
    // resubmission job picks the pool to dose it by (EG-525).
    implementation("org.springframework.modulith:spring-modulith-events-core")
    implementation("org.flywaydb:flyway-core")
    // Distributed locks (RLock) for cross-instance critical sections that used to
    // rely on JVM-local locking. Core artifact only — we wire a RedissonClient by
    // hand from the existing Redis properties and leave Spring's RedisConnectionFactory
    // (caches, RedisTemplate) untouched, so this adds locks without changing cache behaviour.
    implementation("org.redisson:redisson:3.35.0")
    // Single-flight scheduled jobs across nodes: a @Scheduled method marked with
    // @SchedulerLock runs once per tick cluster-wide (over Redis) instead of once
    // per replica. Used for the live-games broadcast.
    implementation("net.javacrumbs.shedlock:shedlock-spring:5.16.0")
    implementation("net.javacrumbs.shedlock:shedlock-provider-redis-spring:5.16.0")
    // Crypto wallet: BIP-39/32/44 HD derivation, secp256k1, keccak, ECDSA (reused
    // for Tron signing) and ABI encode/decode. core only — no web3j:contracts (ABI
    // is hand-encoded) and no Tron SDK (TronGrid is hit over Spring RestClient).
    implementation("org.web3j:core:4.12.0")
    // Offline IP -> country lookup for the jurisdiction wall. The mmdb file is
    // NOT bundled: a geoipupdate sidecar keeps it fresh on a shared volume, so
    // the MaxMind licence key never enters the application.
    implementation("com.maxmind.geoip2:geoip2:4.2.1")
    // The post-game recap and coach (EG-794): the official Anthropic SDK.
    implementation("com.anthropic:anthropic-java:3.12.0")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("com.google.cloud:spring-cloud-gcp-starter-storage")
    implementation("com.playchess2earn:scalachess-wrapper_3:0.0.1")
    implementation("io.jsonwebtoken:jjwt:0.12.3")
    implementation("io.livekit:livekit-server:0.8.0")
    implementation("software.amazon.awssdk:s3")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("com.github.lichess-org.scalachess:scalachess_3:17.15.5")
    implementation("org.lichess:scalalib-core_3:11.10.5")
    implementation("org.mapstruct:mapstruct:1.5.5.Final")
    implementation("org.mapstruct.extensions.spring:mapstruct-spring-annotations:1.1.1")
    implementation("org.scala-lang:scala3-library_3:3.8.3")
    implementation("org.typelevel:cats-core_3:2.13.0")
    implementation("org.typelevel:alleycats-core_3:2.13.0")
    implementation("org.typelevel:cats-parse_3:1.1.0")
    implementation("org.typelevel:kittens_3:3.5.0")
    compileOnly("org.projectlombok:lombok")
    runtimeOnly("org.postgresql:postgresql")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")
    annotationProcessor("org.projectlombok:lombok:1.18.30")
    annotationProcessor("org.projectlombok:lombok-mapstruct-binding:0.2.0")
    annotationProcessor("org.mapstruct:mapstruct-processor:1.5.5.Final")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // Repository tests run against a real Postgres, not an in-memory stand-in.
    // The bug that prompted these (an untyped null resolving to bytea inside
    // `lower(... || ? || ...)`) is a Postgres type-inference behaviour; H2 or
    // HSQL would have accepted the same query and reported all green.
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:junit-jupiter")
    testImplementation("org.testcontainers:postgresql")
    testRuntimeOnly("org.postgresql:postgresql")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.springframework.modulith:spring-modulith-docs")
    // The event registry and its repository type, for StompPushPublicationTest:
    // the starters put them on the runtime classpath only.
    testImplementation("org.springframework.modulith:spring-modulith-events-core")
    kapt("org.mapstruct:mapstruct-processor:1.5.3.Final")
}

dependencyManagement {
    imports {
        mavenBom("com.google.cloud:spring-cloud-gcp-dependencies:${property("springCloudGcpVersion")}")
        mavenBom("org.springframework.cloud:spring-cloud-dependencies:${property("springCloudVersion")}")
        mavenBom("org.springframework.modulith:spring-modulith-bom:${property("springModulithVersion")}")
        mavenBom("software.amazon.awssdk:bom:${property("awsSdkVersion")}")
    }
}

tasks.withType<KotlinCompile> {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
        jvmTarget = JvmTarget.JVM_21
    }
}

// Unused-return-value checker (Kotlin 2.3, experimental). `full` marks every
// declaration of this module must-use, so a value computed and thrown away is a
// diagnostic wherever it sits -- including the shape that lost the series score
// for months, a Game copy dropped inside `also { incrementScoreForWinner(it, side) }`
// (RETURN_VALUE_NOT_USED_COERCION). Errors on main only: -Werror is off the
// table (dozens of unrelated UNCHECKED_CAST and deprecation warnings), and the
// test set is dominated by `verify(mock).f()` chains and assertThatThrownBy
// lambdas that no annotation can silence.
tasks.named<KotlinCompile>("compileKotlin") {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-Xreturn-value-checker=full",
            "-Xwarning-level=RETURN_VALUE_NOT_USED:error",
            "-Xwarning-level=RETURN_VALUE_NOT_USED_COERCION:error",
        )
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    // The test worker's heap. Gradle forks it with a 512m default that the
    // suite outgrew: 32 @DataJpaTest slices each boot a Spring context over
    // Testcontainers Postgres in the one worker, and past ~30 of them the
    // run dies with "Java heap space" somewhere in the middle — reported as
    // a handful of context-load failures that are collateral, not
    // assertions. Same reason and the same shape as kotlin.daemon.jvmargs in
    // gradle.properties; only this fork is sized, the Gradle daemon is not.
    // 3g since EG-794: every ArchUnit guard imports com.playchess2earn.chess
    // and resolves what it references from the classpath, which now includes
    // the Anthropic SDK's generated model classes; at 2g the worker died with
    // "Java heap space" two thirds of the way through.
    maxHeapSize = "3g"
}

tasks.register<Test>("gameRulesTest") {
    description = "The game-rules contract: the tests docs/game-rules.md names, and the test that keeps the two in step."
    group = "verification"

    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath

    // The same tests also run inside `test`; this task is the named, seconds-long
    // step a redesign is measured against on its own line of the CI log.
    useJUnitPlatform {
        includeTags("game-rules")
    }
}

tasks.register<Test>("generateModulithDocs") {
    description = "Generates Spring Modulith AsciiDoc and PlantUML documentation."
    group = "documentation"

    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath

    // Doc generation is the whole point of this task, so a failure must not be swallowed.
    systemProperty("modulith.docs.strict", "true")

    // Drop the javadoc.json emitted by spring-modulith-apt: its Kotlin signatures record
    // element/primitive types the Documenter's metadata source cannot reconcile with the
    // reflected method, so reading it dies with a JsonParseException before a single canvas
    // is written. Spring Modulith resolves it by path (BuildSystemUtils), not via the
    // classpath, so it has to be off disk. Without it the canvases render fine — they only
    // lose javadoc prose, not structure — and kapt writes it back on the next run.
    doFirst {
        delete(layout.buildDirectory.file("generated-spring-modulith/javadoc.json"))
    }

    useJUnitPlatform()
    filter {
        includeTestsMatching("com.playchess2earn.chess.ModularityTests.rendersModuleDocs")
    }

    outputs.dir(layout.buildDirectory.dir("spring-modulith-docs"))
}

tasks.bootRun {
    val envFile = file(".env")
    if (envFile.exists()) {
        envFile
            .readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .mapNotNull { line ->
                val idx = line.indexOf('=')
                if (idx > 0) line.substring(0, idx).trim() to line.substring(idx + 1).trim() else null
            }.forEach { (k, v) -> environment(k, v) }
    }
}

tasks.bootBuildImage {
    builder.set("paketobuildpacks/builder-jammy-base:latest")
}
