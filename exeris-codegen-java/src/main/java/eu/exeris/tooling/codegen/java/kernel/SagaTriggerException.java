package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.diagnostics.DiagnosticId;

/**
 * Generation refused: a {@code @Saga} trigger the generated application cannot serve
 * ({@link DiagnosticId#SAGA_TRIGGER_SCHEDULED_REFUSED} or
 * {@link DiagnosticId#SAGA_TRIGGER_EVENT_SOURCE_UNRESOLVED}).
 *
 * <p>The annotation processor refuses these on the declaration; this exception is the same refusal
 * for metadata handed to the pipeline directly, and for an {@code EVENT} source that can only be
 * resolved against every entity of the build. The message is already formatted with the
 * identifier, so a caller prints it unchanged.
 *
 * @since 0.12
 */
public final class SagaTriggerException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /** Not {@code transient}: the identifier code must survive serialization with the message. */
    private final String code;

    /**
     * Creates the refusal. The message is prefixed with the identifier's code.
     *
     * @param id      the refusal's identifier
     * @param message what was refused and the way out, without the identifier
     */
    public SagaTriggerException(DiagnosticId id, String message) {
        super(id.format(message));
        this.code = id.code();
    }

    /**
     * The identifier code the message carries.
     *
     * @return for example {@code EXT-PROC-1036}
     */
    public String code() {
        return code;
    }
}
