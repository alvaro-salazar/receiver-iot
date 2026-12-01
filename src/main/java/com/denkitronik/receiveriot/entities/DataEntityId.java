package com.denkitronik.receiveriot.entities;

import java.io.Serializable;
import java.util.Objects;

/**
 * Clave primaria compuesta de {@link DataEntity}.
 *
 * <p>Una medición queda identificada por tres cosas: cuándo se tomó, de qué
 * dispositivo vino y a qué variable corresponde. El instante por sí solo no
 * basta: un mismo mensaje trae varias variables y se escriben en el mismo
 * milisegundo, de modo que con una clave de un solo campo la segunda
 * sobrescribía a la primera sin dar error.</p>
 *
 * <p>Los tipos de los campos son los de los identificadores de las entidades
 * asociadas, que es lo que exige {@code @IdClass} cuando la clave incluye
 * relaciones.</p>
 */
public class DataEntityId implements Serializable {

    private Long unixTime;
    private Long variable;
    private Long device;

    public DataEntityId() {
    }

    public DataEntityId(Long unixTime, Long variable, Long device) {
        this.unixTime = unixTime;
        this.variable = variable;
        this.device = device;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DataEntityId otra)) return false;
        return Objects.equals(unixTime, otra.unixTime)
                && Objects.equals(variable, otra.variable)
                && Objects.equals(device, otra.device);
    }

    @Override
    public int hashCode() {
        return Objects.hash(unixTime, variable, device);
    }
}
