# 生产环境后端镜像：JDK 21 构建，JRE 运行时并带 Tesseract OCR 语言数据。
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-jammy
RUN apt-get update \
    && apt-get install -y --no-install-recommends tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system kb \
    && useradd --system --gid kb --home-dir /app --shell /usr/sbin/nologin kb \
    && mkdir -p /app/data/storage \
    && chown -R kb:kb /app

COPY --from=build /build/target/kb-qa-system-*.jar /app/app.jar

USER kb
WORKDIR /app
ENV KB_STORAGE_ROOT=/app/data/storage \
    KB_TESSDATA_PATH=/usr/share/tesseract-ocr/4.00/tessdata \
    JAVA_OPTS="-XX:MaxRAMPercentage=75"
EXPOSE 8080
VOLUME ["/app/data/storage"]
HEALTHCHECK --interval=15s --timeout=5s --start-period=90s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8080/actuator/health/liveness || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
