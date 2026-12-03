package com.denkitronik.receiveriot;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.denkitronik.receiveriot.entities.Device;
import com.denkitronik.receiveriot.entities.Location;
import com.denkitronik.receiveriot.entities.Measurement;
import com.denkitronik.receiveriot.entities.User;
import com.denkitronik.receiveriot.services.DataService;
import com.denkitronik.receiveriot.services.DeviceService;
import com.denkitronik.receiveriot.services.LocationService;
import com.denkitronik.receiveriot.services.MeasurementService;
import com.denkitronik.receiveriot.services.UserService;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.List;
import org.mockito.ArgumentCaptor;

/**
 * Pruebas del procesado del mensaje MQTT.
 *
 * No levantan el contexto de Spring ni una base de datos: los cinco servicios van
 * simulados, de modo que lo que se mide aqui es solo que decide el controlador con
 * cada campo del mensaje.
 */
class MqttControllerTests {

    private static final String TOPIC = "co/valle/tulua/ESP32-DE-PRUEBA/sensor_01/out";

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

        // El registro del controlador se recoge en una lista para poder mirarlo.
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

    private List<String> erroresRegistrados() {
        return registro.list.stream()
                .filter(evento -> evento.getLevel() == Level.ERROR)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private void recibir(String payload) {
        recibirDe(TOPIC, payload);
    }

    private void recibirDe(String tema, String payload) {
        controller.processMessage(tema, new MqttMessage(payload.getBytes()));
    }

    @Test
    void registra_las_dos_mediciones_de_un_mensaje_normal() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1}");

        verify(dataService, times(2))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
        verify(measurementService).getOrCreateMeasurement("temperatura");
        verify(measurementService).getOrCreateMeasurement("humedad");
    }

    /**
     * El firmware firmado publica la version junto a cada medicion. La version es
     * texto, no un numero, y no es una medicion: no le corresponde una fila.
     */
    @Test
    void la_version_del_firmware_no_se_guarda_como_medicion() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1, \"version\": \"1.1.0\"}");

        verify(dataService, times(2))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
        verify(measurementService, never()).getOrCreateMeasurement("version");
    }

    /**
     * El sintoma que se veia en produccion. Las dos mediciones llegaban a la base de
     * datos, porque la version va al final del mensaje, pero el casteo de la version
     * lanzaba y el error quedaba registrado en **cada** mensaje: una linea de ERROR
     * cada pocos segundos por una situacion que no es un error.
     */
    @Test
    void un_mensaje_normal_con_version_no_deja_errores_en_el_registro() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1, \"version\": \"1.1.0\"}");

        assertEquals(List.of(), erroresRegistrados(),
                     "la version no es un error: no debe quedar nada en el registro de errores");
    }

    /**
     * La regresion que importa. Con el bucle entero dentro de un solo try, un campo
     * de texto al principio del mensaje se llevaba por delante las mediciones que
     * venian detras.
     */
    @Test
    void un_campo_de_texto_al_principio_no_impide_registrar_lo_que_sigue() {
        recibir("{\"version\": \"1.1.0\", \"temperatura\": 30.5, \"humedad\": 47.1}");

        verify(dataService, times(2))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
    }

    /**
     * Una version como "1.1" si se puede convertir a numero. Aceptar numeros entre
     * comillas la guardaria como una medicion llamada version, que es justo lo que
     * no se quiere.
     */
    @Test
    void un_numero_entre_comillas_no_cuenta_como_medicion() {
        recibir("{\"temperatura\": 30.5, \"version\": \"1.1\"}");

        verify(dataService, times(1))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
        verify(measurementService, never()).getOrCreateMeasurement("version");
    }

    @Test
    void los_enteros_tambien_son_mediciones() {
        recibir("{\"pulsos\": 12}");

        verify(dataService, times(1))
                .createData(eq(12.0f), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
    }

    @Test
    void un_campo_nulo_se_salta_sin_lanzar() {
        assertDoesNotThrow(() -> recibir("{\"temperatura\": 30.5, \"humedad\": null}"));

        verify(dataService, times(1))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
    }

    @Test
    void un_payload_que_no_es_json_no_tumba_el_procesado() {
        assertDoesNotThrow(() -> recibir("esto no es json"));

        verifyNoInteractions(dataService);
    }

    /**
     * Si la base de datos falla al guardar una medicion, la siguiente se sigue
     * intentando. Antes el fallo de la primera abortaba el mensaje completo.
     */
    @Test
    void el_fallo_al_guardar_una_medicion_no_detiene_las_demas() {
        doThrow(new RuntimeException("la base de datos no responde"))
                .when(measurementService).getOrCreateMeasurement("temperatura");

        assertDoesNotThrow(() -> recibir("{\"temperatura\": 30.5, \"humedad\": 47.1}"));

        verify(measurementService).getOrCreateMeasurement("humedad");
        verify(dataService, times(1))
                .createData(anyFloat(), any(Device.class), any(Measurement.class), any(ZonedDateTime.class));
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

    /**
     * El dispositivo se busca una vez por mensaje, no una por variable.
     */
    @Test
    void el_dispositivo_se_busca_una_sola_vez_por_mensaje() {
        recibir("{\"temperatura\": 30.5, \"humedad\": 47.1, \"presion\": 1013.2}");

        verify(deviceService, times(1))
                .getOrCreateDevice(anyString(), any(User.class), any(Location.class));
    }

    /**
     * Un tema con menos niveles de los esperados lanzaba
     * ArrayIndexOutOfBoundsException desde el hilo de la biblioteca MQTT, donde no
     * hay quien la atrape.
     */
    @Test
    void un_tema_demasiado_corto_se_descarta_sin_lanzar() {
        assertDoesNotThrow(() -> recibirDe("co/valle/tulua", "{\"temperatura\": 30.5}"));

        verifyNoInteractions(dataService);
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
