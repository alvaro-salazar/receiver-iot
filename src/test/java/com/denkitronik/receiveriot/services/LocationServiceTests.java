package com.denkitronik.receiveriot.services;

import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

import com.denkitronik.receiveriot.entities.Location;
import com.denkitronik.receiveriot.repositories.LocationRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class LocationServiceTests {

    @MockitoBean
    private LocationRepository locationRepository;

    @Autowired
    private LocationService locationService;

    @MockitoSpyBean
    private RestTemplate restTemplate;

    private Location bogota;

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
        bogota = ubicacion("Bogotá", "Cundinamarca", "Colombia", 4.60971, -74.08175);
        when(locationRepository.save(any(Location.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private Location ubicacion(String city, String state, String country, Double lat, Double lon) {
        Location location = new Location();
        location.setCity(city);
        location.setState(state);
        location.setCountry(country);
        location.setLatitude(lat);
        location.setLongitude(lon);
        return location;
    }

    /** Un resultado con la forma que devuelve el geocodificador de Open-Meteo. */
    private Map<String, Object> candidato(String name, String admin1, String countryCode,
                                          double lat, double lon) {
        Map<String, Object> resultado = new HashMap<>();
        resultado.put("name", name);
        resultado.put("admin1", admin1);
        resultado.put("country_code", countryCode);
        resultado.put("country", "Colombia");
        resultado.put("latitude", lat);
        resultado.put("longitude", lon);
        return resultado;
    }

    private void elGeocodificadorDevuelve(Map<String, Object>... candidatos) {
        doReturn(Map.of("results", List.of(candidatos)))
                .when(restTemplate).getForObject(anyString(), eq(Map.class));
    }

    @Test
    @DisplayName("Una ubicacion que ya existe con coordenadas no se vuelve a guardar")
    void testGetOrCreateLocation_ExistingLocation() {
        when(locationRepository.findByCityAndStateAndCountry("Bogotá", "Cundinamarca", "Colombia"))
                .thenReturn(Optional.of(bogota));

        Location result = locationService.getOrCreateLocation("Bogotá", "Cundinamarca", "Colombia");

        assertNotNull(result);
        assertEquals("Bogotá", result.getCity());
        assertEquals(4.60971, result.getLatitude());
        verify(locationRepository, never()).save(any(Location.class));
        verify(restTemplate, never()).getForObject(anyString(), eq(Map.class));
    }

    @Test
    @DisplayName("Una ciudad nueva se guarda con las coordenadas del geocodificador")
    void testGetOrCreateLocation_NewLocation() {
        when(locationRepository.findByCityAndStateAndCountry("tulua", "valle", "co"))
                .thenReturn(Optional.empty());
        elGeocodificadorDevuelve(candidato("Tuluá", "Valle del Cauca", "CO", 4.08484, -76.19548));

        Location result = locationService.getOrCreateLocation("tulua", "valle", "co");

        assertNotNull(result);
        assertEquals("tulua", result.getCity());
        assertEquals(4.08484, result.getLatitude(), 1e-6);
        assertEquals(-76.19548, result.getLongitude(), 1e-6);
    }

    @Test
    @DisplayName("Entre dos ciudades homonimas se escoge la del departamento correcto")
    void testEscogeElDepartamentoCorrecto() {
        when(locationRepository.findByCityAndStateAndCountry("santiago", "valle", "co"))
                .thenReturn(Optional.empty());
        elGeocodificadorDevuelve(
                candidato("Santiago", "Antioquia", "CO", 6.5, -75.5),
                candidato("Santiago", "Valle del Cauca", "CO", 3.9, -76.3));

        Location result = locationService.getOrCreateLocation("santiago", "valle", "co");

        assertEquals(3.9, result.getLatitude(), 1e-6,
                "Debe escoger la del Valle del Cauca, no la primera de la lista");
    }

    @Test
    @DisplayName("Una ciudad homonima en otro pais no se usa")
    void testDescartaOtroPais() {
        when(locationRepository.findByCityAndStateAndCountry("tulua", "valle", "co"))
                .thenReturn(Optional.empty());
        Map<String, Object> honduras = candidato("Tulua", "Choluteca", "HN", 13.3, -87.2);
        honduras.put("country", "Honduras");
        elGeocodificadorDevuelve(honduras);

        Location result = locationService.getOrCreateLocation("tulua", "valle", "co");

        assertEquals(0.0, result.getLatitude(),
                "Un homonimo en otro pais vale menos que no tener coordenadas");
    }

    @Test
    @DisplayName("Una ubicacion que quedo en (0, 0) se reintenta en el mensaje siguiente")
    void testReintentaLaUbicacionSinCoordenadas() {
        Location sinCoordenadas = ubicacion("tulua", "valle", "co", 0.0, 0.0);
        when(locationRepository.findByCityAndStateAndCountry("tulua", "valle", "co"))
                .thenReturn(Optional.of(sinCoordenadas));
        elGeocodificadorDevuelve(candidato("Tuluá", "Valle del Cauca", "CO", 4.08484, -76.19548));

        Location result = locationService.getOrCreateLocation("tulua", "valle", "co");

        assertEquals(4.08484, result.getLatitude(), 1e-6);
        verify(locationRepository).save(sinCoordenadas);
    }

    @Test
    @DisplayName("Si el reintento tampoco consigue coordenadas, la fila se deja como esta")
    void testElReintentoQueTampocoConsigueCoordenadas() {
        Location sinCoordenadas = ubicacion("tulua", "valle", "co", 0.0, 0.0);
        when(locationRepository.findByCityAndStateAndCountry("tulua", "valle", "co"))
                .thenReturn(Optional.of(sinCoordenadas));
        doThrow(new RuntimeException("503 Service Unavailable"))
                .when(restTemplate).getForObject(anyString(), eq(Map.class));

        Location result = locationService.getOrCreateLocation("tulua", "valle", "co");

        assertEquals(0.0, result.getLatitude());
        verify(locationRepository, never()).save(any(Location.class));
    }

    @Test
    @DisplayName("Una respuesta sin resultados deja la ubicacion creada con ceros")
    void testGetCoordinatesFromApi_SinResultados() {
        // El geocodificador contesta, pero no conoce la ciudad: la respuesta
        // llega sin la lista "results".
        doReturn(Map.of("generationtime_ms", 0.1))
                .when(restTemplate).getForObject(anyString(), eq(Map.class));
        when(locationRepository.findByCityAndStateAndCountry(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());

        // La ubicacion se crea igual: las coordenadas solo sirven para el mapa
        // del tablero, y perder una medicion porque el geocodificador no
        // conocio la ciudad no tendria sentido.
        Location resultado = locationService.getOrCreateLocation("TestCity", "TestState", "TestCountry");

        assertNotNull(resultado);
        assertEquals("TestCity", resultado.getCity());
        assertEquals(0.0, resultado.getLatitude(), "Sin coordenadas utiles, la latitud queda en cero");
        assertEquals(0.0, resultado.getLongitude(), "Sin coordenadas utiles, la longitud queda en cero");
    }

    @Test
    @DisplayName("Un error del geocodificador no descarta la medicion")
    void testGetCoordinatesFromApi_ErrorHttp() {
        doThrow(new RuntimeException("429 Too Many Requests"))
                .when(restTemplate).getForObject(anyString(), eq(Map.class));
        when(locationRepository.findByCityAndStateAndCountry(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());

        Location resultado = locationService.getOrCreateLocation("OtraCiudad", "OtroEstado", "OtroPais");

        assertNotNull(resultado, "La ubicacion se crea aunque el geocodificador falle");
        assertEquals(0.0, resultado.getLatitude());
    }

}
