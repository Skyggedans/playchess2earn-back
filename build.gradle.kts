import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("org.springframework.boot") version "3.3.0"
    id("io.spring.dependency-management") version "1.1.6"
    kotlin("jvm") version "2.0.0"
    kotlin("kapt") version "2.0.0"
    kotlin("plugin.spring") version "2.0.0"
    kotlin("plugin.jpa") version "2.0.0"
    kotlin("plugin.lombok") version "2.0.0"
    kotlin("plugin.allopen") version "2.0.0"
    id("io.freefair.lombok") version "8.6"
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
}

extra["springCloudGcpVersion"] = "4.9.4"
extra["springCloudVersion"] = "2022.0.5"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-client")
    implementation("org.springframework.boot:spring-boot-starter-thymeleaf")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-websocket")
    implementation("org.springframework.boot:spring-boot-configuration-processor")
    implementation("org.springframework.security:spring-security-messaging")
    implementation("javax.cache:cache-api:1.1.1")
    implementation("com.antkorwin:xsync:1.3")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("com.google.cloud:spring-cloud-gcp-starter-storage")
    implementation("com.playchess2earn:scalachess-wrapper_3:0.0.1")
    implementation("io.jsonwebtoken:jjwt:0.12.3")
    implementation("org.ehcache:ehcache:3.10.8")
    implementation("org.hibernate:hibernate-jcache:6.5.2.Final")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("org.lichess:scalachess_3:16.0.6")
    implementation("org.lichess:scalalib-core_3:11.1.5")
    implementation("org.mapstruct:mapstruct:1.5.5.Final")
    implementation("org.mapstruct.extensions.spring:mapstruct-spring-annotations:1.1.1")
    implementation("org.scala-lang:scala3-library_3:3.3.3")
    implementation("org.typelevel:cats-core_3:2.10.0")
    implementation("org.typelevel:alleycats-core_3:2.10.0")
    implementation("org.typelevel:cats-parse_3:1.0.0")
    implementation("org.typelevel:kittens_3:3.3.0")

    // --- Crypto / Blockchain ---
    implementation("org.web3j:core:4.12.0")
    implementation("org.web3j:contracts:4.12.0")

    compileOnly("org.projectlombok:lombok")
    runtimeOnly("org.postgresql:postgresql")
    annotationProcessor("org.projectlombok:lombok:1.18.30")
    annotationProcessor("org.projectlombok:lombok-mapstruct-binding:0.2.0")
    annotationProcessor("org.mapstruct:mapstruct-processor:1.5.5.Final")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    kapt("org.mapstruct:mapstruct-processor:1.5.3.Final")
}

dependencyManagement {
    imports {
        mavenBom("com.google.cloud:spring-cloud-gcp-dependencies:${property("springCloudGcpVersion")}")
        mavenBom("org.springframework.cloud:spring-cloud-dependencies:${property("springCloudVersion")}")
    }
}

tasks.withType<KotlinCompile> {
    compilerOptions {
        freeCompilerArgs.add("-Xjsr305=strict")
        jvmTarget = JvmTarget.JVM_21
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}

tasks.bootBuildImage {
    builder.set("paketobuildpacks/builder-jammy-base:latest")
}
