FROM eclipse-temurin:21-jdk AS java
FROM eclipse-temurin:21-jdk AS warm
WORKDIR /warm
COPY mvnw ./
COPY .mvn ./.mvn
COPY demo/fixtures/greenfield.zip ./baseline.zip
RUN jar xf baseline.zip pom.xml src && chmod +x mvnw && ./mvnw -B -ntp -DskipTests clean verify && ./mvnw -B -ntp -Dtest=ShortLinksTest test

FROM postgres:17.12-bookworm
RUN apt-get update && apt-get install -y --no-install-recommends python3 && rm -rf /var/lib/apt/lists/*
COPY --from=java /opt/java/openjdk /opt/java/openjdk
COPY --from=warm /root/.m2/repository /opt/repository
COPY --from=warm /root/.m2/wrapper/dists /opt/maven-cache
COPY demo/build-worker.py /opt/build-worker.py
ENV JAVA_HOME=/opt/java/openjdk PATH="/opt/java/openjdk/bin:/usr/lib/postgresql/17/bin:${PATH}"
ENTRYPOINT ["python3", "/opt/build-worker.py"]
