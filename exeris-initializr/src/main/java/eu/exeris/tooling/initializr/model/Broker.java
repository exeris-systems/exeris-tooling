package eu.exeris.tooling.initializr.model;

import java.util.Arrays;
import java.util.Optional;

/**
 * The message broker a written project is configured for: the event binding its POM declares and the
 * broker its compose file starts.
 *
 * <p>A broker changes what the initializr writes around the application and nothing the build
 * generates. The generated code stays on the kernel's events SPI, so a project with a broker and one
 * without it generate the same main code (ADR-115, obligation 18).
 *
 * @since 0.12
 */
public enum Broker {

    /** No broker. The kernel's in-memory event provider delivers events inside one process. */
    NONE("none"),

    /**
     * Apache Kafka, through the Community Kafka binding {@code exeris-kernel-community-kafka}. The
     * compose file starts one broker, and each service consumes in its own consumer group with
     * manual commit. Needs PostgreSQL, because the broker is a service of the compose file.
     */
    KAFKA("kafka");

    private final String cliValue;

    Broker(String cliValue) {
        this.cliValue = cliValue;
    }

    /**
     * Returns the value that selects this broker on the command line ({@code --broker=<value>}).
     *
     * @return the lower-case value, {@code none} or {@code kafka}
     * @since 0.12
     */
    public String cliValue() {
        return cliValue;
    }

    /**
     * Finds the broker a command-line value names, matched exactly.
     *
     * @param value the value given to {@code --broker}
     * @return the broker, or empty when {@code value} names none
     * @since 0.12
     */
    public static Optional<Broker> fromCliValue(String value) {
        return Arrays.stream(values()).filter(b -> b.cliValue.equals(value)).findFirst();
    }
}
