package com.denkitronik.receiveriot;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.denkitronik.receiveriot.entities.Device;
import com.denkitronik.receiveriot.entities.Location;
import com.denkitronik.receiveriot.entities.Measurement;
import com.denkitronik.receiveriot.entities.User;
import com.denkitronik.receiveriot.services.DataService;
import com.denkitronik.receiveriot.services.DeviceService;
import com.denkitronik.receiveriot.services.LocationService;
import com.denkitronik.receiveriot.services.MeasurementService;
import com.denkitronik.receiveriot.services.UserService;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Pruebas del procesado del mensaje MQTT.
 *
 * No levantan el contexto de Spring ni una base de datos: los cinco servicios van
 * simulados, de modo que lo que se mide es solo que decide el controlador con cada
 * campo del mensaje y con cada tema. Corren en segundos y no necesitan Docker, a
 * diferencia del resto de la suite.
 */
class MqttControllerTests {

    private static final String TEMA = "co/valle/tulua/ESP32-DE-PRUEBA/sensor_01/out";

    private MeasurementService measurementService;
    private DeviceService deviceService;
    private DataService dataService;
    private MqttController controller;
    private ListAppender<ILoggingEvent> registro;

    @BeforeEach
    void prepararLosServiciosSimulados() {
        UserService userService = mock(UserService.class);
        LocationService locationService = mock(LocationService.class);
        measurementService = mock(MeasurementService.class);
        deviceService = mock(DeviceService.class);
        dataService = mock(DataService.class);

        when(userService.getUser(anyString())).thenReturn(new User());
        when(locationService.getOrCreateLocation(anyString(), anyString(), anyString()))
                .thenReturn(new Location());
        when(measurementService.getOrCreateMeasurement(anyString())).thenReturn(new Measurement());
        when(deviceService.getOrCreateDevice(anyString(), any(User.class), any(Location.class)))
                .thenReturn(new Device());

        controller = new MqttController(userService, locationService, measurementService,
                                        deviceService, dataService);

        // El registro del controlador se recoge en una lista para poder mirarlo: parte
        // de lo que se comprueba aqui es con que nivel se registra cada cosa.
        registro = new ListAppender<>();
        registro.start();
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(MqttController.class))
                .addAppender(registro);
    }

    @AfterEach
    void soltarElRegistro() {
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(MqttController.class))
                .detachAppender(registro);
        registro.stop();
    }

    private void recibir(String payload) {
        recibirDe(TEMA, payload);
    }

    private void recibirDe(String tema, String payload) {
        controller.processMessage(tema, new MqttMessage(payload.getBytes()));
    }

    private List<String> registradas(Level nivel) {
        return registro.list.stream()
                .filter(evento -> evento.getLevel() == nivel)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private void seGuardaron(int cuantas) {
        verify(dataService, times(cuantas))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
    }

    @Test
    void registra_las_dos_mediciones_de_un_mensaje_normal() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1}");

        seGuardaron(2);
        verify(measurementService).getOrCreateMeasurement("temperatura");
        verify(measurementService).getOrCreateMeasurement("humedad");
    }

    @Test
    void los_enteros_tambien_son_mediciones() {
        recibir("{\"pulsos\": 12}");

        verify(dataService).createData(eq(12.0f), any(Device.class), any(Measurement.class),
                                       any(ZonedDateTime.class));
    }

    /**
     * El firmware firmado publica la version junto a cada medicion. Es texto, no es
     * una medicion, y no le corresponde una fila.
     */
    @Test
    void la_version_del_firmware_no_se_guarda_como_medicion() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1, \"version\": \"1.1.0\"}");

        seGuardaron(2);
        verify(measurementService, never()).getOrCreateMeasurement("version");
    }

    /**
     * La version viaja en cada mensaje, varias veces por minuto. Avisar de ella seria
     * llenar el registro por algo que el firmware hace a proposito.
     */
    @Test
    void la_version_no_deja_avisos_en_el_registro() {
        recibir("{\"temperatura\": 30.5, \"version\": \"1.1.0\"}");

        assertEquals(List.of(), registradas(Level.WARN),
                     "la version es un campo esperado: no debe dejar avisos");
        assertEquals(List.of(), registradas(Level.ERROR));
    }

    /**
     * El otro lado de lo anterior: un campo de texto que nadie espera si tiene que
     * avisar, porque suele ser una errata en el firmware.
     */
    @Test
    void un_campo_de_texto_inesperado_si_deja_aviso() {
        recibir("{\"temperatura\": 30.5, \"origen\": \"esp32-s3\"}");

        seGuardaron(1);
        assertEquals(1, registradas(Level.WARN).size(),
                     "un campo de texto que no se espera tiene que avisar");
        assertTrue(registradas(Level.WARN).get(0).contains("origen"));
    }

    /**
     * Con el recorrido dentro de un solo try, un campo de texto al principio del
     * mensaje se llevaba por delante las mediciones que venian detras.
     */
    @Test
    void un_campo_de_texto_al_principio_no_impide_registrar_lo_que_sigue() {
        recibir("{\"version\": \"1.1.0\", \"temperatura\": 30.5, \"humedad\": 47.1}");

        seGuardaron(2);
    }

    /**
     * Una version como "1.1" si se puede convertir a numero. Aceptar numeros entre
     * comillas la guardaria como una medicion llamada version, que apareceria en
     * Grafana al lado de la temperatura.
     */
    @Test
    void un_numero_entre_comillas_no_cuenta_como_medicion() {
        recibir("{\"temperatura\": 30.5, \"version\": \"1.1\"}");

        seGuardaron(1);
        verify(measurementService, never()).getOrCreateMeasurement("version");
    }

    @Test
    void un_campo_nulo_se_salta_sin_lanzar() {
        assertDoesNotThrow(() -> recibir("{\"temperatura\": 30.5, \"humedad\": null}"));

        seGuardaron(1);
    }

    @Test
    void un_payload_que_no_es_json_no_tumba_el_procesado() {
        assertDoesNotThrow(() -> recibir("esto no es json"));

        verifyNoInteractions(dataService);
    }

    /**
     * Las variables de un mensaje se midieron a la vez. Con un now() por variable,
     * una consulta que cruce temperatura con humedad no las encuentra en la misma
     * fila de tiempo y en Grafana salen como series que no coinciden.
     */
    @Test
    void todas_las_mediciones_de_un_mensaje_comparten_instante() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1}");

        ArgumentCaptor<ZonedDateTime> instantes = ArgumentCaptor.forClass(ZonedDateTime.class);
        verify(dataService, times(2))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), instantes.capture());

        assertEquals(instantes.getAllValues().get(0), instantes.getAllValues().get(1),
                     "las dos mediciones del mismo mensaje deben llevar la misma hora");
    }

    @Test
    void el_dispositivo_se_busca_una_sola_vez_por_mensaje() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1, \"presion\": 1013.2}");

        verify(deviceService, times(1))
                .getOrCreateDevice(anyString(), any(User.class), any(Location.class));
    }

    /**
     * Un tema con menos niveles de los esperados lanzaba
     * ArrayIndexOutOfBoundsException desde el hilo de la biblioteca MQTT, donde no
     * hay quien la atrape: el mensaje se perdia con un rastro ilegible.
     */
    @Test
    void un_tema_demasiado_corto_se_descarta_sin_lanzar() {
        assertDoesNotThrow(() -> recibirDe("co/valle/tulua", "{\"temperatura\": 30.5}"));

        verifyNoInteractions(dataService);
        assertEquals(1, registradas(Level.WARN).size());
    }

    /**
     * La suscripcion ya filtra por "out", de modo que esta guarda es la que protege
     * de un cambio de configuracion posterior: una orden no es una medicion.
     */
    @Test
    void un_mensaje_del_canal_de_entrada_no_se_archiva() {
        assertDoesNotThrow(() -> recibirDe("co/valle/tulua/ESP32-DE-PRUEBA/sensor_01/in",
                                           "{\"consigna\": 25.0}"));

        verifyNoInteractions(dataService);
    }
}
