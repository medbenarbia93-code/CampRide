# Image d'exécution générique des quatre jars Spring Boot (compilés avant, voir build.sh).
# Aucun secret ni source dans l'image : la configuration arrive par variables d'environnement à l'exécution.
FROM eclipse-temurin:17-jre
ARG JAR
RUN useradd --system --uid 10001 --no-create-home campride
WORKDIR /app
COPY --chmod=0444 ${JAR} /app/app.jar
USER 10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+UseSerialGC -Xss512k -XX:TieredStopAtLevel=1"
ENTRYPOINT ["java","-jar","/app/app.jar"]
