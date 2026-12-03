package com.denkitronik.receiveriot;


import com.denkitronik.receiveriot.entities.Location;
import com.denkitronik.receiveriot.entities.Measurement;
import com.denkitronik.receiveriot.entities.Device;
import com.denkitronik.receiveriot.entities.User;
import com.denkitronik.receiveriot.services.*;
import tools.jackson.databind.ObjectMapper;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

import javax.net.ssl.SSLSocketFactory;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.security.KeyManagementException;
import java.security.KeyStore;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.SSLContext;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Set;

/**
 * Clase que se encarga de recibir y procesar los mensajes MQTT
 */
@Component
public class MqttController {

    private MqttAsyncClient client;                         // Cliente MQTT de Eclipse Paho
    private final UserService userService;                  // Servicio de usuario
    private final LocationService locationService;          // Servicio de ubicación (ciudad, estado, país)
    private final MeasurementService measurementService;    // Servicio de medición (variable)
    private final DeviceService deviceService;              // Servicio de sensor
    private final DataService dataService;                  // Servicio de datos (mediciones)
    private static final Logger logger = LoggerFactory.getLogger(MqttController.class);

    /** Espera antes del primer reintento de conexion, en milisegundos. */
    private static final long ESPERA_INICIAL_MS = 2_000L;

    /** Tope de la espera entre reintentos, en milisegundos. */
    private static final long ESPERA_MAXIMA_MS = 60_000L;

    @Value("${mqtt.broker.url}")    // Lee de application.properties el valor de mqtt.broker.url
    private String brokerUrl;
    @Value("${mqtt.client.id}")     // Lee de application.properties el valor de mqtt.client.id
    private String clientId;
    @Value("${mqtt.username}")      // Lee de application.properties el valor de mqtt.username
    private String username;
    @Value("${mqtt.password}")      // Lee de application.properties el valor de mqtt.password
    private String password;
    @Value("${mqtt.qos}")           // Lee de application.properties el valor de mqtt.qos
    private int qos;
    @Value("${mqtt.topic}")         // Lee de application.properties el valor de mqtt.topic
    private String topic;


    /**
     * Constructor de la clase MqttController que inyecta los servicios necesarios
     */
    public MqttController(UserService userService, LocationService locationService, MeasurementService measurementService, DeviceService deviceService, DataService dataService) {
        this.userService = userService;
        this.locationService = locationService;
        this.measurementService = measurementService;
        this.deviceService = deviceService;
        this.dataService = dataService;
    }

    /**
     * Metodo de inicialización que se ejecuta al arrancar la aplicación
     */
    @PostConstruct
    public void init() throws CertificateException, KeyStoreException, MqttException, NoSuchAlgorithmException, IOException, KeyManagementException {

        // Cargar el certificado de Let's Encrypt para TLS
        SSLSocketFactory socketFactory = getSocketFactoryWithLetsEncrypt();

        MqttConnectOptions options = new MqttConnectOptions();
        options.setUserName(this.username);
        options.setPassword(this.password.toCharArray());
        options.setAutomaticReconnect(true);
        options.setMaxReconnectDelay((int) ESPERA_MAXIMA_MS);
        options.setKeepAliveInterval(60);
        options.setConnectionTimeout(30);
        options.setCleanSession(false);
        options.setSocketFactory(socketFactory);  // Configuración de TLS

        // Crear el cliente MQTT con el ID, el broker URL y con persistencia en memoria
        client = new MqttAsyncClient(this.brokerUrl, this.generateClientId(), new MemoryPersistence());
        client.setCallback(new MqttCallbackExtended() {

            /**
             * Se ejecuta en cuanto la conexion queda establecida, tanto en la
             * primera como en cada una de las que haga la reconexion
             * automatica.
             *
             * <p>La suscripcion va aqui, y no al lado del connect, porque este
             * es el unico punto por el que pasan todas las conexiones. Una
             * suscripcion hecha solo durante el arranque se pierde con la
             * primera caida: el enlace vuelve, pero nadie vuelve a pedir el
             * topico.</p>
             */
            @Override
            public void connectComplete(boolean reconexion, String servidor) {
                try {
                    client.subscribe(topic, qos);
                    logger.info("Suscrito al tópico {} en {} ({})", topic, servidor,
                            reconexion ? "reconexión" : "primera conexión");
                } catch (MqttException e) {
                    logger.error("Conectado a {} pero sin suscripción a {}: {}",
                            servidor, topic, e.getMessage());
                }
            }

            /**
             * Se ejecuta cuando se cae una conexion ya establecida.
             *
             * <p>Aqui no se reconecta a mano. De eso se encarga
             * setAutomaticReconnect, y hacerlo tambien desde aqui pondria dos
             * reconexiones a competir sobre el mismo cliente, ademas de
             * bloquear el hilo con el que la biblioteca avisa de los
             * eventos.</p>
             */
            @Override
            public void connectionLost(Throwable causa) {
                // La causa puede llegar nula cuando el broker cierra limpiamente.
                logger.warn("Conexión perdida ({}); la biblioteca reintentará sola",
                        causa == null ? "sin causa informada" : causa.getMessage());
            }

            @Override
            public void messageArrived(String topic, MqttMessage message) {
                processMessage(topic, message); // Procesar el mensaje recibido
            }

            @Override
            public void deliveryComplete(IMqttDeliveryToken token) {
                // El receptor solo se suscribe: no publica nada que entregar.
            }
        });

        conectarConReintentos(options);
    }

    /**
     * Conecta al broker y sigue reintentando hasta conseguirlo.
     *
     * <p>Hace falta un bucle propio porque <code>setAutomaticReconnect</code>
     * solo cubre las caidas de una conexion que ya llego a establecerse: si el
     * primer intento falla, la biblioteca devuelve el error y no vuelve a
     * intentarlo nunca. Arrancar el receptor un segundo antes que el broker
     * bastaba para dejarlo en pie, escuchando nada, hasta que alguien lo
     * reiniciara a mano.</p>
     *
     * <p>El bucle corre en un hilo aparte para no retrasar el arranque de la
     * aplicacion, y ese hilo es demonio para que no impida apagarla. La espera
     * se duplica en cada intento hasta el tope, que es la misma cortesia que
     * la biblioteca tiene con el broker al reconectar.</p>
     */
    private void conectarConReintentos(MqttConnectOptions options) {
        Thread hilo = new Thread(() -> {
            long espera = ESPERA_INICIAL_MS;
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    logger.info("Conectando al broker MQTT: {}", this.brokerUrl);
                    client.connect(options).waitForCompletion();
                    // El aviso de exito y la suscripcion los da connectComplete.
                    return;
                } catch (MqttException e) {
                    logger.error("No se pudo conectar a {} ({}); se reintenta en {} s",
                            this.brokerUrl, e.getMessage(), espera / 1000);
                    try {
                        Thread.sleep(espera);
                    } catch (InterruptedException interrumpido) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    espera = Math.min(espera * 2, ESPERA_MAXIMA_MS);
                }
            }
        }, "mqtt-conexion");
        hilo.setDaemon(true);
        hilo.start();
    }

    /**
     * Metodo que se encarga de procesar los mensajes recibidos
     *
     * @param topic   Tópico del mensaje
     * @param message Mensaje MQTT
     */
    /** Niveles que tiene un tema valido: pais/region/ciudad/dispositivo/usuario/sentido. */
    private static final int NIVELES_DEL_TEMA = 6;

    /**
     * Campos que el dispositivo publica para describirse a si mismo y no para medir
     * el ambiente. No son mediciones, de modo que no les corresponde una fila en la
     * tabla de datos y verlos en el mensaje no es motivo de aviso.
     *
     * El firmware firmado publica la version con cada medicion, y no en un mensaje
     * aparte, porque la lista de accesos del broker deja a cada dispositivo publicar
     * en un solo topico: no hay donde poner un canal de estado. Sin esta lista, el
     * registro sacaba un WARN por cada mensaje, varias veces por minuto, por algo
     * que el firmware hace a proposito.
     *
     * Saltarse el campo sigue decidiendose por el tipo del valor y no por su nombre,
     * que es lo robusto. Esta lista decide solo el nivel con el que se registra: un
     * campo de texto que nadie espera si merece un aviso.
     */
    private static final Set<String> CAMPOS_DESCRIPTIVOS = Set.of("version");

    void processMessage(String topic, MqttMessage message) {
        String payload = new String(message.getPayload());
        logger.info("Mensaje recibido!!: {}", payload);

        // Extraer datos del topico
        String[] topicData = topic.split("/");
        if (topicData.length < NIVELES_DEL_TEMA) {
            logger.warn("Tema con {} niveles en vez de {}; se descarta: {}",
                    topicData.length, NIVELES_DEL_TEMA, topic);
            return;
        }

        // Solo se archivan las mediciones que publica el dispositivo. Lo que
        // viaja por el canal de entrada son ordenes dirigidas a el, y una orden
        // no es una medicion: registrarla ensuciaria la serie de tiempo.
        String sentido = topicData[5];
        if (!"out".equals(sentido)) {
            logger.debug("Mensaje del canal '{}' ignorado: {}", sentido, topic);
            return;
        }

        String country = topicData[0];
        String state = topicData[1];
        String city = topicData[2];
        String deviceId = topicData[3];
        String user = topicData[4];

        // Obtener o crear el usuario, la ubicacion y el dispositivo
        User userObj = userService.getUser(user);
        Location locationObj = locationService.getOrCreateLocation(city, state, country);
        Device deviceObj = deviceService.getOrCreateDevice(deviceId, userObj, locationObj);

        // Crear un ObjectMapper para procesar el payload JSON
        ObjectMapper objectMapper = new ObjectMapper();

        try {
            // Convertir el payload JSON a un Map
            Map<String, Object> jsonPayload = objectMapper.readValue(payload, Map.class);

            // Todas las variables de un mismo mensaje se midieron a la vez, de
            // modo que comparten instante. Asi una consulta que cruce
            // temperatura con humedad encuentra las dos en la misma fila de
            // tiempo en lugar de en dos milisegundos distintos.
            ZonedDateTime instante = ZonedDateTime.now();

            // Iterar sobre las variables del JSON para registrar las mediciones
            for (Map.Entry<String, Object> entry : jsonPayload.entrySet()) {
                String variable = entry.getKey();
                Object valorCrudo = entry.getValue();

                // Una variable que no sea numerica se salta, y el resto del
                // mensaje sigue su curso. Abortar aqui haria que un solo campo
                // de texto tirara las mediciones que venian detras.
                if (!(valorCrudo instanceof Number numero)) {
                    if (CAMPOS_DESCRIPTIVOS.contains(variable)) {
                        logger.debug("El campo '{}' describe al dispositivo y no es una medicion; se omite",
                                variable);
                    } else {
                        logger.warn("La variable '{}' del tema {} no es numerica ({}); se omite",
                                variable, topic,
                                valorCrudo == null ? "null" : valorCrudo.getClass().getSimpleName());
                    }
                    continue;
                }

                // Obtener o crear la variable de medicion
                Measurement variableObj = measurementService.getOrCreateMeasurement(variable);

                // Registrar la medicion en la base de datos
                dataService.createData(numero.floatValue(), deviceObj, variableObj, instante);
            }
        } catch (Exception e) {
            // Manejo de excepciones en caso de error al procesar el JSON o almacenar datos
            logger.error("Error al procesar el payload JSON: {}", e.getMessage());
        }
    }

    /**
     * Metodo que se encarga de configurar el contexto SSL con el certificado público de Let's Encrypt
     *
     * @return SocketFactory configurado con el certificado de Let's Encrypt
     * @throws Exception Excepción en caso de error al cargar el certificado
     */
    private SSLSocketFactory getSocketFactoryWithLetsEncrypt() throws CertificateException, KeyStoreException, NoSuchAlgorithmException, IOException, KeyManagementException {
        // Cargar el certificado público de Let's Encrypt desde src/main/resources
        InputStream fis = getClass().getClassLoader().getResourceAsStream("isrgrootx1.pem");

        if (fis == null) {
            throw new FileNotFoundException("No se pudo encontrar el archivo de certificado 'isrgrootx1.pem'");
        }

        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        X509Certificate caCert = (X509Certificate) cf.generateCertificate(fis);

        // Configurar KeyStore con el certificado público
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        ks.setCertificateEntry("caCert", caCert);

        // Configurar TrustManager con el KeyStore
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);

        // Crear el contexto SSL con el TrustManager
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, tmf.getTrustManagers(), null);

        return sslContext.getSocketFactory();
    }

    /**
     * Genera el identificador con el que el cliente se presenta al broker.
     *
     * <p>Ese identificador tiene que ser <strong>el mismo entre arranques</strong>.
     * Con <code>cleanSession(false)</code> el broker guarda la suscripcion y
     * encola lo que llegue mientras el receptor esta caido, pero solo se lo
     * entrega a un cliente que vuelva diciendo el mismo nombre. Uno nuevo en
     * cada arranque hace que el broker vea un cliente distinto, deje la sesion
     * anterior colgando y no entregue a nadie lo que tenia guardado.</p>
     *
     * <p>Antes se le anadia la hora del arranque, y tambien el nombre del
     * equipo. Ninguna de las dos sirve: la hora cambia siempre, y el nombre del
     * equipo cambia tambien en cuanto el receptor corre dentro de un
     * contenedor, porque ahi el nombre es el identificador del contenedor, que
     * es nuevo en cada <code>docker run</code>.</p>
     *
     * <p>Queda, entonces, el valor de <code>mqtt.client.id</code> tal cual. A
     * cambio, quien levante dos receptores contra el mismo broker tiene que
     * darle a cada uno el suyo. Esa colision se nota en el acto, porque el
     * broker echa al primero cuando el segundo se presenta con su nombre; la
     * perdida silenciosa de la sesion no se notaba nunca.</p>
     *
     * @return identificador estable del cliente
     */
    public String generateClientId() {
        return this.clientId;
    }
}
