FROM twistedbytes/centos9-stream as builder

ENV SBT_VERSION 1.9.9
ENV JAVA_VERSION 21.0.2
ENV GRADLE_VERSION 9.5.0

# Bintray preparation
RUN rm -f /etc/yum.repos.d/bintray-rpm.repo
RUN curl -L https://www.scala-sbt.org/sbt-rpm.repo > sbt-rpm.repo
RUN mv sbt-rpm.repo /etc/yum.repos.d/

# Required packages installation
RUN yum install -y git wget unzip sbt-${SBT_VERSION}

# Java installation
WORKDIR /opt/java
RUN wget https://download.java.net/java/GA/jdk21.0.2/f2283984656d49d69e91c558476027ac/13/GPL/openjdk-21.0.2_linux-x64_bin.tar.gz
RUN tar -xvzf openjdk-${JAVA_VERSION}_linux-x64_bin.tar.gz && \
    rm openjdk-${JAVA_VERSION}_linux-x64_bin.tar.gz
RUN chmod +x /opt/java/jdk-${JAVA_VERSION}/bin/java
ENV JAVA_HOME=/opt/java/jdk-${JAVA_VERSION}
ENV PATH="${PATH}:/opt/java/jdk-${JAVA_VERSION}/bin"

# Gradle installation
WORKDIR /opt/gradle
RUN wget https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip
RUN unzip gradle-${GRADLE_VERSION}-bin.zip && \
    rm gradle-${GRADLE_VERSION}-bin.zip
ENV PATH="${PATH}:/opt/gradle/gradle-${GRADLE_VERSION}/bin"

# Copying sources
# Only the submodule's git dir: scalachess-wrapper/.git is a gitfile pointing
# here, and its sbt-git plugin wants a repository. The checkout's own
# .git/config carries the remote's credentials, which have no place in a build
# layer (EG-700).
COPY ./.git/modules/scalachess-wrapper /app/.git/modules/scalachess-wrapper
COPY ./build.gradle.kts /app/build.gradle.kts
# Carries kotlin.daemon.jvmargs. Without it the builder's Kotlin daemon
# takes its default heap and the compile dies with "Not enough memory" —
# which the local wrapper never hits, so it only ever fails here.
COPY ./gradle.properties /app/gradle.properties
COPY ./src /app/src
COPY ./gradle /app/gradle
COPY ./scalachess-wrapper/ /app/scalachess-wrapper/

# Building scalachess wrapper and publishing it along with scalachess and scalalib
# to local M2 repository
RUN git config --global url.https://github.com/.insteadOf git://github.com/
WORKDIR /app/scalachess-wrapper
RUN sbt publishM2

# Building server
WORKDIR /app
RUN gradle bootJar

FROM eclipse-temurin:21-jre-alpine

WORKDIR /app
COPY --from=builder /app/build/libs/*.jar /app/pc2e.jar

# Running server
EXPOSE 8080
CMD ["java", "-jar", "/app/pc2e.jar"]

