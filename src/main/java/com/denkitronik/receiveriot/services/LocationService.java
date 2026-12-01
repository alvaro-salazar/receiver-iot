package com.denkitronik.receiveriot.services;

import com.denkitronik.receiveriot.entities.Location;
import com.denkitronik.receiveriot.repositories.LocationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class LocationService {

    private static final Logger logger = LoggerFactory.getLogger(LocationService.class);

    /**
     * Servicio de geocodificacion de Open-Meteo. No pide llave ni registro y no
     * limita por frecuencia las consultas sueltas que hace este servicio, que
     * son una por ciudad nueva.
     */
    private static final String GEOCODER = "https://geocoding-api.open-meteo.com/v1/search";

    private static final Map<String, Double> SIN_COORDENADAS =
            Map.of("latitude", 0.0, "longitude", 0.0);

    private final LocationRepository locationRepository;
    private final RestTemplate restTemplate;

    public LocationService(LocationRepository locationRepository, RestTemplate restTemplate) {
        this.locationRepository = locationRepository;
        this.restTemplate = restTemplate;
    }

    /**
     * Devuelve la ubicacion de la ciudad, creandola si es la primera vez que
     * aparece.
     *
     * <p>Si la ubicacion ya existe pero quedo sin coordenadas, se vuelve a
     * preguntar al geocodificador. Sin ese reintento una sola falla ajena
     * dejaria el dispositivo fuera del mapa para siempre, porque la fila ya
     * esta creada y nadie la vuelve a mirar.</p>
     */
    public Location getOrCreateLocation(String city, String state, String country) {
        Optional<Location> existente =
                locationRepository.findByCityAndStateAndCountry(city, state, country);

        if (existente.isPresent()) {
            Location ubicacion = existente.get();
            if (!tieneCoordenadas(ubicacion)) {
                return reintentarCoordenadas(ubicacion, city, state, country);
            }
            return ubicacion;
        }

        Location nueva = new Location();
        nueva.setCity(city);
        nueva.setState(state);
        nueva.setCountry(country);

        Map<String, Double> coordenadas = getCoordinatesFromApi(city, state, country);
        nueva.setLatitude(coordenadas.get("latitude"));
        nueva.setLongitude(coordenadas.get("longitude"));
        return locationRepository.save(nueva);
    }

    /**
     * Una ubicacion esta sin coordenadas si son nulas o si son el par (0, 0),
     * que es lo que se guarda cuando el geocodificador no contesta. El punto
     * (0, 0) cae en el golfo de Guinea, asi que ninguna ciudad lo usa de
     * verdad.
     */
    private boolean tieneCoordenadas(Location ubicacion) {
        Double latitud = ubicacion.getLatitude();
        Double longitud = ubicacion.getLongitude();
        if (latitud == null || longitud == null) {
            return false;
        }
        return latitud != 0.0 || longitud != 0.0;
    }

    private Location reintentarCoordenadas(Location ubicacion, String city, String state, String country) {
        Map<String, Double> coordenadas = getCoordinatesFromApi(city, state, country);
        if (coordenadas == SIN_COORDENADAS) {
            return ubicacion;
        }
        logger.info("La ubicacion {}/{}/{} ya tiene coordenadas: {}, {}",
                city, state, country, coordenadas.get("latitude"), coordenadas.get("longitude"));
        ubicacion.setLatitude(coordenadas.get("latitude"));
        ubicacion.setLongitude(coordenadas.get("longitude"));
        return locationRepository.save(ubicacion);
    }

    /**
     * Pide las coordenadas de la ciudad al servicio de geocodificacion.
     *
     * <p>Las coordenadas sirven solo para situar el dispositivo en el mapa del
     * tablero. Si el servicio no contesta, contesta mal o limita por
     * frecuencia, se devuelven ceros y se sigue adelante: perder una medicion
     * de temperatura porque un geocodificador ajeno esta ocupado no tiene
     * sentido. La ubicacion queda creada y el siguiente mensaje de ese
     * dispositivo vuelve a intentarlo.</p>
     */
    @SuppressWarnings("unchecked")
    private Map<String, Double> getCoordinatesFromApi(String city, String state, String country) {
        String url = UriComponentsBuilder.fromUriString(GEOCODER)
                .queryParam("name", city)
                .queryParam("count", 10)
                .queryParam("format", "json")
                .toUriString();
        try {
            Map<String, Object> respuesta = restTemplate.getForObject(url, Map.class);
            if (respuesta == null || !(respuesta.get("results") instanceof List<?> resultados)) {
                logger.warn("El geocodificador no encontro la ciudad {}/{}/{}", city, state, country);
                return SIN_COORDENADAS;
            }
            return escoger((List<Map<String, Object>>) resultados, state, country, city);
        } catch (RuntimeException e) {
            // Incluye los tiempos de espera, los errores del servicio y un
            // numero mal formado. Ninguno justifica descartar la medicion.
            logger.warn("No se pudieron obtener las coordenadas de {}/{}/{}: {}",
                    city, state, country, e.getMessage());
            return SIN_COORDENADAS;
        }
    }

    /**
     * El geocodificador devuelve varias ciudades con el mismo nombre: hay un
     * Tulua en Colombia y un Tulua en Honduras. Se exige que el pais coincida
     * y se prefiere el resultado cuyo departamento tambien coincida.
     */
    private Map<String, Double> escoger(List<Map<String, Object>> resultados,
                                        String state, String country, String city) {
        Map<String, Object> aceptable = null;
        for (Map<String, Object> candidato : resultados) {
            if (!coincidePais(candidato, country)) {
                continue;
            }
            if (coincideDepartamento(candidato, state)) {
                return coordenadasDe(candidato);
            }
            if (aceptable == null) {
                aceptable = candidato;
            }
        }
        if (aceptable == null) {
            logger.warn("El geocodificador no tiene a {} en el pais {}", city, country);
            return SIN_COORDENADAS;
        }
        return coordenadasDe(aceptable);
    }

    private Map<String, Double> coordenadasDe(Map<String, Object> candidato) {
        if (!(candidato.get("latitude") instanceof Number latitud)
                || !(candidato.get("longitude") instanceof Number longitud)) {
            return SIN_COORDENADAS;
        }
        return Map.of("latitude", latitud.doubleValue(), "longitude", longitud.doubleValue());
    }

    /**
     * El dispositivo puede nombrar el pais con el codigo de dos letras del
     * tema ("co") o con el nombre completo ("colombia"); el geocodificador
     * devuelve los dos campos.
     */
    private boolean coincidePais(Map<String, Object> candidato, String country) {
        return igual(candidato.get("country_code"), country)
                || igual(candidato.get("country"), country);
    }

    /**
     * El tema abrevia el departamento ("valle") y el geocodificador lo nombra
     * completo ("Valle del Cauca"), asi que basta con que uno contenga al otro.
     */
    private boolean coincideDepartamento(Map<String, Object> candidato, String state) {
        String esperado = normalizar(state);
        String obtenido = normalizar(candidato.get("admin1"));
        if (esperado.isEmpty() || obtenido.isEmpty()) {
            return false;
        }
        return obtenido.contains(esperado) || esperado.contains(obtenido);
    }

    private boolean igual(Object valor, String esperado) {
        String texto = normalizar(valor);
        return !texto.isEmpty() && texto.equals(normalizar(esperado));
    }

    /** Pasa a minusculas y quita las tildes, para comparar "Bogota" con "Bogotá". */
    private String normalizar(Object valor) {
        if (!(valor instanceof String texto)) {
            return "";
        }
        return Normalizer.normalize(texto.trim().toLowerCase(), Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
    }

}
