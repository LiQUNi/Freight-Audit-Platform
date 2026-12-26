FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY legacy-host/pom.xml legacy-host/pom.xml
COPY services/document-service/pom.xml services/document-service/pom.xml
RUN --mount=type=cache,target=/root/.m2 mvn -q -pl legacy-host -am dependency:go-offline
COPY legacy-host/src ./legacy-host/src
RUN --mount=type=cache,target=/root/.m2 mvn -q -pl legacy-host -am package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
# tesseract is the Linux OCR engine; the frozen tessdata files below are the same
# ones verified by config/ocr-lock.json on Windows.
RUN apt-get update \
 && apt-get install -y --no-install-recommends tesseract-ocr \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system audit && useradd --system --gid audit --home /app audit \
 && mkdir -p /app/work && chown -R audit:audit /app/work
COPY --from=build /build/legacy-host/target/legacy-host-1.0.0.jar app.jar
COPY fixtures ./fixtures
COPY tools/en-ner-person.bin ./tools/en-ner-person.bin
COPY tools/tessdata ./tools/tessdata
COPY config/ocr-lock.json ./config/ocr-lock.json
USER audit
EXPOSE 8086
ENTRYPOINT ["java","-jar","app.jar"]
