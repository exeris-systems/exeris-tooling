package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.diagnostics.DiagnosticId;

import java.io.Serial;
import java.util.Objects;

/**
 * Raised when a service cannot be added to a workspace: the directory is not a workspace the
 * initializr wrote, the service collides with one the workspace has, or a peer does not exist.
 * Nothing has been written when it is raised.
 *
 * @since 0.12
 */
public final class WorkspaceException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** The identifier the command line prints; never {@code null}. */
    private final DiagnosticId diagnostic;

    /**
     * Creates the exception.
     *
     * @param diagnostic the identifier the command line prints
     * @param message    what is wrong, for a person
     * @since 0.12
     */
    public WorkspaceException(DiagnosticId diagnostic, String message) {
        super(message);
        this.diagnostic = Objects.requireNonNull(diagnostic, "diagnostic");
    }

    /**
     * Creates the exception, keeping the failure that caused it.
     *
     * @param diagnostic the identifier the command line prints
     * @param message    what is wrong, for a person
     * @param cause      the failure behind it
     * @since 0.12
     */
    public WorkspaceException(DiagnosticId diagnostic, String message, Throwable cause) {
        super(message, cause);
        this.diagnostic = Objects.requireNonNull(diagnostic, "diagnostic");
    }

    /**
     * Returns the identifier of the refusal.
     *
     * @return {@code EXT-INIT-5004}, {@code EXT-INIT-5005} or {@code EXT-INIT-5006}
     * @since 0.12
     */
    public DiagnosticId diagnostic() {
        return diagnostic;
    }
}
