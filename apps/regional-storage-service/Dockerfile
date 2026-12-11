FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY gradlew settings.gradle.kts ./
COPY gradle/ gradle/
COPY libraries/ libraries/
COPY apps/ apps/
RUN --mount=type=cache,target=/root/.gradle,sharing=locked ./gradlew --no-daemon :apps:regional-storage-service:bootJar

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /workspace/apps/regional-storage-service/build/libs/app.jar /app/service.jar
COPY --chmod=0555 apps/regional-storage-service/start.sh /app/start.sh
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["/app/start.sh"]
