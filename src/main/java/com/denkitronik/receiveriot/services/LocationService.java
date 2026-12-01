package com.denkitronik.receiveriot.services;

import com.denkitronik.receiveriot.entities.Location;
import com.denkitronik.receiveriot.repositories.LocationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;

@Service
public class LocationService {

    private static final Logger logger = LoggerFactory.getLogger(LocationService.class);
    private static final String GEOCODER = "https://geocode.xyz";
    private static final Map<String, Double> SIN_COORDENADAS =
            Map.of("latitude", 0.0, "longitude", 0.0);

    private final LocationRepository locationRepository;
    private final RestTemplate restTemplate;

    public LocationService(LocationRepository locationRepository, RestTemplate restTemplate) {
        this.locationRepository = locationRepository;
        this.restTemplate = restTemplate;
    }

    public Location getOrCreateLocation(String city, String state, String country) {
        return locationRepository.findByCityAndStateAndCountry(city, state, country).orElseGet(() -> {
            Location newLocation = new Location();
            newLocation.setCity(city);
            newLocation.setState(state);
            newLocation.setCountry(country);

            Map<String, Double> coordinates = getCoordinatesFromApi(city, state, country);
            newLocation.setLatitude(coordinates.get("latitude"));
            newLocation.setLongitude(coordinates.get("longitude"));
            return locationRepository.save(newLocation);
        });
    }

    /**
     * Pide las coordenadas de la ciudad a un servicio de geocodificacion.
     *
     * <p>Las coordenadas sirven solo para situar el dispositivo en el mapa del
     * tablero. Si el servicio no contesta, contesta mal o limita por
     * frecuencia, se devuelven ceros y se sigue adelante: perder una medicion
     * de temperatura porque un geocodificador ajeno esta ocupado no tiene
     * sentido. La ubicacion queda creada y las coordenadas se pueden corregir
     * despues.</p>
     */
    private Map<String, Double> getCoordinatesFromApi(String city, String state, String country) {
        String url = UriComponentsBuilder.fromUriString(GEOCODER)
                .pathSegment(city, state, country)
                .queryParam("json", "1")
                .toUriString();
        try {
            Map<String, Object> response = restTemplate.getForObject(url, Map.class);
            if (response == null) {
                logger.warn("El geocodificador no devolvio nada para {}/{}/{}", city, state, country);
                return SIN_COORDENADAS;
            }
            Object latt = response.get("latt");
            Object longt = response.get("longt");
            if (!(latt instanceof String textoLat) || !(longt instanceof String textoLon)
                    || textoLat.contains("Throttled") || textoLon.contains("Throttled")) {
                logger.warn("Respuesta del geocodificador sin coordenadas utiles para {}/{}/{}",
                        city, state, country);
                return SIN_COORDENADAS;
            }
            return Map.of("latitude", Double.parseDouble(textoLat),
                          "longitude", Double.parseDouble(textoLon));
        } catch (RuntimeException e) {
            // Incluye el 429 del limite de frecuencia, los tiempos de espera y
            // un numero mal formado. Ninguno justifica descartar la medicion.
            logger.warn("No se pudieron obtener las coordenadas de {}/{}/{}: {}",
                    city, state, country, e.getMessage());
            return SIN_COORDENADAS;
        }
    }

}

