# ---- build ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
# Dependencies first so they cache across source-only changes.
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q clean package -DskipTests

# ---- run ----
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/*.jar app.jar
# Render's free instance has 512 MB; let the JVM size its heap from the cgroup
# limit instead of the container's apparent total memory. Out of memory, the JVM
# exits (and the container restarts) rather than running on half-broken.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
# Render injects PORT; application.properties binds to it.
ENTRYPOINT ["sh","-c","exec java $JAVA_OPTS -jar /app/app.jar"]
