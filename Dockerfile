FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
# mvnw needs unzip: without it, it fetches the tar.gz, which fails the pinned checksum of the zip.
RUN apt-get update -qq && apt-get install -y -qq --no-install-recommends unzip >/dev/null
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN ./mvnw -B -ntp -q dependency:go-offline
COPY src/ src/
RUN ./mvnw -B -ntp -q -Dmaven.test.skip=true package \
    && mv target/*.jar /application.jar \
    && java -Djarmode=tools -jar /application.jar extract --layers --destination /extracted

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "application.jar"]
