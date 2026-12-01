package com.denkitronik.receiveriot.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/**
 * Cliente HTTP para las llamadas a servicios externos.
 *
 * <p>Se declara como bean en vez de construirlo dentro de cada servicio por dos
 * razones. La primera son los plazos: una llamada sin plazo dentro del camino
 * de un mensaje MQTT puede dejar el procesamiento detenido indefinidamente si
 * el servicio del otro lado no contesta. La segunda es que un bean se puede
 * sustituir en las pruebas sin levantar la red.</p>
 */
@Configuration
public class RestTemplateConfig {

    @Bean
    public RestTemplate restTemplate() {
        SimpleClientHttpRequestFactory fabrica = new SimpleClientHttpRequestFactory();
        fabrica.setConnectTimeout(Duration.ofSeconds(3));
        fabrica.setReadTimeout(Duration.ofSeconds(5));
        return new RestTemplate(fabrica);
    }
}
