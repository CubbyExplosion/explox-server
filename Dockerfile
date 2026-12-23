# Build
FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /src
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src src
RUN mvn -B -q package -DskipTests

# Run
FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /src/target/explox-server.jar .
# Settings for a small host: 512 MB of memory, one server, fast to wake.
ENV JAVA_TOOL_OPTIONS="-XX:+UseSerialGC -XX:+UseCompactObjectHeaders -Xss512k -XX:MaxRAMPercentage=50"
# Record what a start needs, so the next starts are faster.
RUN java -XX:AOTCacheOutput=explox.aot -jar explox-server.jar --training-run
RUN useradd --system explox
USER explox
EXPOSE 4501
ENTRYPOINT ["java", "-XX:AOTCache=explox.aot", "-jar", "explox-server.jar"]
