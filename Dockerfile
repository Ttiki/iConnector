FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /workspace

COPY pom.xml .
COPY src ./src

RUN mvn -B -ntp clean verify

FROM eclipse-temurin:17-jre
WORKDIR /app

COPY --from=build /workspace/target/iconnector.jar /app/iconnector.jar

USER 10001:10001

ENV SERVER_PORT=8080 \
    SERVER_ADDRESS=0.0.0.0

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "/app/iconnector.jar"]