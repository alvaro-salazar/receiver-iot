package com.denkitronik.receiveriot.entities;

import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * DataEntity que representa los datos de las mediciones de los dispositivos
 */
@Getter
@Setter
@Entity
@Table(name = "data")
@IdClass(DataEntityId.class)
public class DataEntity {

    /** Instante de la medición, en milisegundos. Es la columna por la que
     *  TimescaleDB reparte la hipertabla, de modo que tiene que formar parte
     *  de la clave primaria. */
    @Id
    @Column(name = "unix_time", nullable = false)
    private Long unixTime;

    private float variableValue;

    @NotNull(message = "Base time cannot be null")
    private ZonedDateTime baseTime;

    @Id
    @NotNull(message = "Measurement cannot be null")
    @ManyToOne
    @JoinColumn(name = "variable_id")
    private Measurement variable;

    @Id
    @NotNull(message = "Device cannot be null")
    @ManyToOne
    @JoinColumn(name = "device_id")
    private Device device;

    /**
     * Rellena lo que falte justo antes de guardar.
     *
     * <p>El instante solo se pone si nadie lo puso antes. Así quien crea la
     * medición puede decir cuándo se tomó —por ejemplo, si algún día el
     * dispositivo envía su propia marca de tiempo— sin que este método se lo
     * pise.</p>
     */
    @PrePersist
    public void prePersist() {
        if (this.baseTime == null) {
            this.baseTime = ZonedDateTime.now(ZoneId.of("America/Bogota"));
        }
        if (this.unixTime == null) {
            this.unixTime = this.baseTime.toInstant().toEpochMilli();
        }
    }
}
