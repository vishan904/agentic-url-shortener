FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY mvnw ./
COPY .mvn ./.mvn
COPY orchestrator ./orchestrator
RUN chmod +x mvnw && ./mvnw -B -ntp -f orchestrator/pom.xml -DskipTests package
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends git && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /app/orchestrator/target/orchestrator-0.1.0.jar app.jar
COPY demo/fixtures ./demo/fixtures
ENTRYPOINT ["java", "-jar", "app.jar"]
