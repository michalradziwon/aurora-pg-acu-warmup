# --- Stage 1: maven build ---
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -q -B dependency:go-offline || true
COPY src ./src
RUN mvn -q -B -DskipTests package

# --- Stage 2: jlink custom JRE ---
# Starts from `jdeps --print-module-deps` against the shaded jar then UNION the
# runtime-loaded modules jdeps' static analysis misses: java.logging
# (slf4j-logback), java.net.http (TLS bits in pgjdbc + AWS SDK), java.xml (RDS
# XML parsing), jdk.crypto.ec (TLS ECDHE), jdk.unsupported (sun.misc.Unsafe).
# Notably absent:
#  - java.desktop (jdeps wanted it for an AWT/ImageIO static ref that never
#    runs in our codepath; including it would add ~15 MB)
#  - java.security.jgss (Kerberos; Aurora uses SigV4/IAM, not Kerberos —
#    verified by passing the DockerRunE2EIT after dropping it)
#  - jdk.crypto.cryptoki (PKCS#11; Aurora doesn't use hardware tokens)
#  - jdk.localedata (the en locale data baked into java.base is enough)
FROM amazoncorretto:17-alpine-jdk AS jre-build
RUN apk add --no-cache binutils
RUN jlink \
    --add-modules java.base,java.logging,java.management,java.naming,java.net.http,java.sql,java.xml,jdk.crypto.ec,jdk.httpserver,jdk.management,jdk.unsupported \
    --no-header-files --no-man-pages --strip-debug --strip-native-debug-symbols=objcopy=/usr/bin/objcopy --compress=2 \
    --output /opt/jre

# --- Stage 3: runtime ---
FROM alpine:3.19
RUN apk add --no-cache gcompat ca-certificates
WORKDIR /app
COPY --from=jre-build /opt/jre /opt/jre
COPY --from=build /src/target/aurora-pg-warmup-*-shaded.jar /app/aurora-pg-warmup.jar
RUN mkdir -p /results /logs
VOLUME ["/results", "/logs"]
ENV PATH="/opt/jre/bin:${PATH}" \
    JAVA_HOME="/opt/jre" \
    LOG_FILE="/logs/aurora-pg-warmup.log"
ENTRYPOINT ["/opt/jre/bin/java", "-jar", "/app/aurora-pg-warmup.jar"]
