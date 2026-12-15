FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -q dependency:go-offline
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -q package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
# tesseract is the Linux OCR engine; the frozen tessdata files below are the same
# ones verified by config/ocr-lock.json on Windows.
RUN apt-get update \
 && apt-get install -y --no-install-recommends tesseract-ocr \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system audit && useradd --system --gid audit --home /app audit \
 && mkdir -p /app/work && chown -R audit:audit /app/work
COPY --from=build /build/target/java-freight-audit-1.0.0.jar app.jar
COPY fixtures ./fixtures
COPY tools/en-ner-person.bin ./tools/en-ner-person.bin
COPY tools/tessdata ./tools/tessdata
COPY config/ocr-lock.json ./config/ocr-lock.json
USER audit
EXPOSE 8086
ENTRYPOINT ["java","-jar","app.jar"]
