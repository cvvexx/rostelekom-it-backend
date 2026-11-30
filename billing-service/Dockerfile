FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace

COPY pom.xml .
COPY billing-service/pom.xml billing-service/pom.xml
COPY billing-service/src billing-service/src
RUN --mount=type=cache,target=/root/.m2/repository \
    mvn -B -U -f billing-service/pom.xml -DskipTests package || \
    mvn -B -U -f billing-service/pom.xml -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/billing-service/target/*.jar app.jar
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "app.jar"]
