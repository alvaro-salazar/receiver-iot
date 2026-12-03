package com.denkitronik.receiveriot.services;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

import com.denkitronik.receiveriot.entities.Location;
import com.denkitronik.receiveriot.repositories.LocationRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class LocationServiceTests {

    @MockBean
    private LocationRepository locationRepository;

    @Autowired
    private LocationService locationService;

    @SpyBean
    private RestTemplate restTemplate;

    private Location location;

    private static final PostgreSQLContainer<?> timescaleDB = new PostgreSQLContainer<>(
            DockerImageName.parse("timescale/timescaledb:latest-pg14")
                    .asCompatibleSubstituteFor("postgres")
    );

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", timescaleDB::getJdbcUrl);
        registry.add("spring.datasource.username", timescaleDB::getUsername);
        registry.add("spring.datasource.password", timescaleDB::getPassword);
    }

    @BeforeAll
    static void startContainer() {
        timescaleDB.start();
    }

    @BeforeEach
    void setupTest() {
        location = new Location();
        location.setCity("Bogotá");
        location.setState("Cundinamarca");
        location.setCountry("Colombia");

        when(locationRepository.findByCityAndStateAndCountry("TestCity", "TestState", "TestCountry"))
                .thenReturn(Optional.empty());
        when(locationRepository.save(any(Location.class))).thenAnswer(invocation -> invocation.getArgument(0));

        // LocationService construye su propio RestTemplate con new dentro del
        // constructor, de modo que el @SpyBean de arriba no llegaba a usarse nunca:
        // estas pruebas llamaban de verdad a geocode.xyz. El servicio respondia
        // 429 cuando la suite corria dos veces seguidas, y la prueba fallaba por
        // algo que no tiene que ver con lo que mide.
        //
        // El arreglo de fondo es recibir el RestTemplate por constructor. Mientras
        // eso llegue, se mete el espia en el campo para que las peticiones no
        // salgan de la maquina.
        ReflectionTestUtils.setField(locationService, "restTemplate", restTemplate);

        // Respuesta de referencia de geocode.xyz: las coordenadas llegan como
        // texto, no como numeros. Cada prueba que necesite otra la sustituye.
        Map<String, Object> respuesta = new HashMap<>();
        respuesta.put("latt", "6.25184");
        respuesta.put("longt", "-75.56359");
        doReturn(respuesta).when(restTemplate).getForObject(anyString(), eq(Map.class));
    }

    @Test
    void testGetOrCreateLocation_ExistingLocation() {
        when(locationRepository.findByCityAndStateAndCountry("Bogotá", "Cundinamarca", "Colombia"))
                .thenReturn(Optional.of(location));

        Location result = locationService.getOrCreateLocation("Bogotá", "Cundinamarca", "Colombia");

        assertNotNull(result);
        assertEquals("Bogotá", result.getCity());
        verify(locationRepository, never()).save(any(Location.class));
    }

    @Test
    void testGetOrCreateLocation_NewLocation() {
        when(locationRepository.findByCityAndStateAndCountry("Medellín", "Antioquia", "Colombia"))
                .thenReturn(Optional.empty());
        when(locationRepository.save(any(Location.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Location result = locationService.getOrCreateLocation("Medellín", "Antioquia", "Colombia");

        assertNotNull(result);
        assertEquals("Medellín", result.getCity());
    }


    @Test
    void testGetCoordinatesFromApi_NullLatitudeLongitude() {
        // Simula la respuesta de la API con valores null en las claves "latt" y "longt"
        Map<String, Object> apiResponse = new HashMap<>();
        apiResponse.put("latt", null);
        apiResponse.put("longt", null);

        doReturn(apiResponse)
                .when(restTemplate)
                .getForObject(anyString(), eq(Map.class));

        RuntimeException exception = assertThrows(RuntimeException.class, () -> {
            locationService.getOrCreateLocation("TestCity", "TestState", "TestCountry");
        });

        assertFalse(exception.getMessage().contains("No se pudo obtener las coordenadas para la ciudad"),
                "El mensaje de la excepción debe indicar que no se pudo obtener las coordenadas");
    }

}
