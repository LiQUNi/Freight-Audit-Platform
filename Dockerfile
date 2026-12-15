FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -q package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd --system audit && useradd --system --gid audit --home /app audit
COPY --from=build /build/target/java-freight-audit-1.0.0.jar app.jar
COPY fixtures ./fixtures
COPY tools/en-ner-person.bin ./tools/en-ner-person.bin
USER audit
EXPOSE 8086
ENTRYPOINT ["java","-jar","app.jar"]
