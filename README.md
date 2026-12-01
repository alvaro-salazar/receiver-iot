
# Receiver IoT

Este proyecto es una aplicación desarrollada en **Spring Boot** para recibir, procesar y almacenar datos de dispositivos IoT que se comunican a través del protocolo **MQTT**. Los mensajes de los dispositivos son procesados y almacenados en una base de datos **TimescaleDB**, con el uso de TLS y autenticación mediante usuario y contraseña para garantizar la seguridad de las comunicaciones.

## Características

- **Recepción de datos vía MQTT**: La aplicación escucha mensajes provenientes de dispositivos IoT a través de un broker MQTT.
- **Seguridad**: Uso de **TLS** y autenticación con usuario y contraseña en el broker MQTT.
- **Almacenamiento en TimescaleDB**: Los datos recibidos son almacenados en una base de datos TimescaleDB, optimizada para series temporales.
- **Manejo de diferentes dispositivos**: Soporte para múltiples dispositivos con identificadores únicos (clientId).
- **Organización de datos**: Los datos se almacenan en tablas que aprovechan las funcionalidades de TimescaleDB, como las **hypertables** para optimización de series temporales.

## Requisitos

- **Java 11** o superior.
- **Docker y Docker Compose** para ejecutar TimescaleDB.
- **Broker MQTT** con soporte de TLS y autenticación de usuario.
- **Certificado raíz de Let's Encrypt** o similar para conexiones seguras.

## Instalación

### 1. Clonar el repositorio

Clona el repositorio en tu máquina local:

```bash
git clone https://github.com/alvaro-salazar/receiver-iot.git
cd receiver-iot
```

### 2. Configurar las propiedades de la aplicación

Modifica el archivo **`src/main/resources/application.properties`** para configurar las conexiones al broker MQTT y a la base de datos TimescaleDB.

Ejemplo de configuración:

```properties
# Configuración del broker MQTT
mqtt.broker.url=tcp://your-broker-url:8883
mqtt.username=device1
mqtt.password=a1b2c3d4
mqtt.clientId=ESP32-XXXXXX

# Configuración de la base de datos TimescaleDB
spring.datasource.url=jdbc:postgresql://localhost:5432/iotdb
spring.datasource.username=postgres
spring.datasource.password=password
```

### 3. Ejecutar TimescaleDB con Docker

Este proyecto incluye un archivo `docker-compose.yml` que configurará y levantará **TimescaleDB**. Puedes ejecutar el siguiente comando para iniciarlo:

```bash
docker-compose up -d
```

### 4. Compilar y ejecutar la aplicación

Compila y ejecuta la aplicación usando **Maven**:

```bash
mvn clean install
mvn spring-boot:run
```

### 5. Visualización de datos

Una vez que la aplicación esté ejecutándose, los datos enviados por los dispositivos IoT serán almacenados en **TimescaleDB**. Puedes acceder a la base de datos utilizando un cliente PostgreSQL para visualizar los datos.

### Ejemplo de consulta SQL en TimescaleDB:

```sql
SELECT * FROM data_entity WHERE time > NOW() - INTERVAL '1 hour';
```

## Esquema de Tópicos MQTT

Los tópicos en los que la aplicación publica y suscribe datos tienen la siguiente estructura:

```plaintext
<pais>/<estado>/<ciudad>/<device-id>/<usuario>/out  // Para publicaciones
<pais>/<estado>/<ciudad>/<device-id>/<usuario>/in   // Para suscripciones
```

### Ejemplo:

```plaintext
colombia/valle/tulua/ESP32-CC50E3B65DD/device1/out
```

## La estampa de tiempo la pone el receptor

Cada medición se guarda con el instante en que el mensaje **llega al receptor**,
no con el instante que informe el dispositivo. La línea responsable está en
`MqttController.processMessage`:

```java
ZonedDateTime instante = ZonedDateTime.now();
```

Es una decisión deliberada y conviene conocer sus dos caras.

### Por qué el reloj del dispositivo no sirve de referencia

Una ESP32 no tiene reloj con batería. Al encenderse su contador arranca en cero
y solo queda en hora cuando un servidor NTP le contesta, lo que exige que la red
ya esté levantada. Un dispositivo recién reiniciado, o uno en una red que
bloquea el puerto 123, publicaría mediciones fechadas en 1970. Confiar en el
reloj del dispositivo equivale a confiar en el reloj peor sincronizado de toda
la flota, y ese reloj no avisa cuando está mal: entrega un número con la misma
seguridad que si fuera correcto.

El receptor, en cambio, corre en un servidor cuyo reloj mantiene el sistema
operativo contra NTP de forma permanente.

### Las variables de un mismo mensaje comparten instante

El instante se calcula una sola vez por mensaje, antes de recorrer el JSON. Las
dos mediciones de `{"temperatura":24.3,"humedad":65.1}` quedan con la misma
estampa. Sin eso caerían en milisegundos distintos y una consulta que cruce
temperatura con humedad tendría que emparejarlas por aproximación en lugar de
por igualdad.

### Lo que esta decisión cuesta

La estampa es hora de llegada, no hora de medición. Entre una y otra median el
tiempo de la red y el que el mensaje haya esperado en el broker. Para datos
ambientales muestreados cada pocos minutos, esa diferencia de segundos queda
por debajo del ruido del propio sensor.

Deja de ser aceptable en un caso concreto: si el dispositivo almacena
mediciones mientras está sin red y las envía todas juntas al reconectar, la
hora de llegada las apilaría en un mismo instante y la serie temporal quedaría
falseada. Un dispositivo con esa capacidad debe incluir su propia estampa en el
payload, y el receptor debe preferirla cuando venga. El firmware de esta serie
no almacena mediciones: publica y olvida.

## Funcionalidades Principales

- **Recepción de datos**: La aplicación escucha los datos enviados por los dispositivos IoT a través de MQTT.
- **Procesamiento de datos**: Los datos se procesan para obtener variables como temperatura, humedad, entre otras, y se almacenan en la base de datos.
- **Reconexión automática**: La aplicación maneja desconexiones de forma automática para reconectarse al broker MQTT en caso de fallos en la conexión.

## Seguridad

- **Conexiones seguras**: El uso de **TLS** asegura que las comunicaciones entre la aplicación y el broker MQTT estén cifradas.
- **Autenticación**: La autenticación mediante usuario y contraseña garantiza que solo dispositivos autorizados puedan conectarse.

## Contribuciones

Las contribuciones son bienvenidas. Si deseas colaborar en el proyecto, abre un **issue** o envía un **pull request** con tus sugerencias.

## Licencia

Este proyecto está bajo la licencia MIT. Consulta el archivo [LICENSE](LICENSE) para más información.
(c) 2025
