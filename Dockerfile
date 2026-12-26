FROM maven:3.9.9-eclipse-temurin-21 AS build

WORKDIR /app

COPY tomato-live-backend/pom.xml ./pom.xml
COPY tomato-live-backend/src ./src

RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:21-jre

WORKDIR /app

COPY --from=build /app/target/*.jar app.jar

EXPOSE 10000

ENTRYPOINT ["sh", "-c", "java -jar app.jar --server.port=${PORT:-10000}"]
