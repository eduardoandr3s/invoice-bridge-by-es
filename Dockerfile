FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src src
COPY docs/openapi.json docs/openapi.json
RUN mvn -B package
FROM eclipse-temurin:21-jre
COPY --from=build /app/target/invoicebridge-*.jar /app.jar
USER 10001
ENTRYPOINT ["java","-jar","/app.jar"]
