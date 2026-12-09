FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY mvnw ./
COPY .mvn ./.mvn
COPY url-shortener ./url-shortener
RUN chmod +x mvnw && ./mvnw -B -ntp -f url-shortener/pom.xml -DskipTests package
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/url-shortener/target/url-shortener-0.1.0.jar app.jar
USER 10001
ENTRYPOINT ["java", "-jar", "app.jar"]
