# Imagen base con Java 17.
#
# Antes era openjdk:17-jdk-slim, pero esa imagen oficial quedo descontinuada y
# sus etiquetas se retiraron de Docker Hub: la construccion fallaba con
# "openjdk:17-jdk-slim: not found". El relevo recomendado es Eclipse Temurin.
# Basta el entorno de ejecucion, no el kit completo: aqui solo se ejecuta un
# jar ya compilado.
FROM eclipse-temurin:17-jre-noble
LABEL authors="alvaro-salazar"
# Establecer el directorio de trabajo dentro del contenedor
WORKDIR /app

# Copiar el archivo JAR generado al contenedor
COPY target/receiver-iot-0.0.1-SNAPSHOT.jar app.jar

# Exponer el puerto en el que la aplicación se ejecuta
EXPOSE 8080

# Comando para ejecutar la aplicación Spring Boot
ENTRYPOINT ["java", "-jar", "app.jar"]
