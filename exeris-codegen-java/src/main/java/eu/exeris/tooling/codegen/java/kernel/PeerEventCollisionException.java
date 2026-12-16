package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.diagnostics.DiagnosticId;

/**
 * Generation refused: two events of the build and the peer events it lists cannot be registered
 * together ({@link DiagnosticId#PEER_EVENT_COLLISION}).
 *
 * <p>The message is already formatted with the identifier, so a caller prints it unchanged.
 *
 * @since 0.12
 */
public final class PeerEventCollisionException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /** Not {@code transient}: the identifier code must survive serialization with the message. */
    private final String code;

    /**
     * Creates the refusal. The message is prefixed with the identifier's code.
     *
     * @param message what collides and the way out, without the identifier
     */
    public PeerEventCollisionException(String message) {
        super(DiagnosticId.PEER_EVENT_COLLISION.format(message));
        this.code = DiagnosticId.PEER_EVENT_COLLISION.code();
    }

    /**
     * The identifier code the message carries.
     *
     * @return {@code EXT-PLUG-2009}
     */
    public String code() {
        return code;
    }
}
