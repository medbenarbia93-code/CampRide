FROM eclipse-temurin:17-jre
WORKDIR /app
COPY target/carpooling-service-0.0.1-SNAPSHOT.jar app.jar
EXPOSE 8082
ENTRYPOINT ["java","-jar","app.jar"]
