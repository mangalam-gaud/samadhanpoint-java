FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY backend/pom.xml .
COPY backend/src ./src
RUN apt-get update && apt-get install -y --no-install-recommends maven && rm -rf /var/lib/apt/lists/* && mvn -B -q package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN groupadd -r appgroup && useradd -r -g appgroup -u 1001 appuser
COPY --from=build /src/target/samadhanpoint.jar app.jar
RUN chown appuser:appgroup /app/app.jar
USER 1001
EXPOSE 8080
ENTRYPOINT ["java","-XX:+UseContainerSupport","-XX:MaxRAMPercentage=75","-jar","/app/app.jar"]
