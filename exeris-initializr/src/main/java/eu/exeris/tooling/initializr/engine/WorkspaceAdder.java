package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.diagnostics.DiagnosticId;
import eu.exeris.tooling.initializr.engine.Workspace.WorkspaceService;
import eu.exeris.tooling.initializr.model.Broker;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ProjectTree;
import eu.exeris.tooling.initializr.model.ScaffoldFile;
import eu.exeris.tooling.initializr.model.ServiceAddition;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Adds one service to a workspace the initializr wrote (ADR-091 Amendment 8, obligation 7).
 *
 * <p>It creates the service's directory and, for the service that carries the frontend,
 * {@code frontend/}; it refuses when either exists. It may rewrite the root {@code pom.xml},
 * {@code docker-compose.yml}, {@code compose/databases.sql} and {@code exeris-workspace.json}, and no
 * other file that exists. A shared file is rewritten only when its bytes hash to the value the
 * descriptor records for it. Otherwise the file is left as it is and the lines to add to it are
 * returned.
 *
 * <p>The new files are written first and the descriptor last, so a write that fails leaves a
 * descriptor that still describes the workspace as it was. Adding a service gives the bytes a
 * request for all the services would have written.
 *
 * @since 0.12
 */
public final class WorkspaceAdder {

    private WorkspaceAdder() {
    }

    /**
     * What an addition wrote, and which shared files it left.
     *
     * @param created   the paths of the files created, relative to the workspace root
     * @param rewritten the paths of the shared files rewritten
     * @param left      the shared files left as they are, each with the lines to add to it
     * @since 0.12
     */
    public record Result(List<String> created, List<String> rewritten, List<LeftFile> left) {

        /** Copies the lists. */
        public Result {
            created = List.copyOf(created);
            rewritten = List.copyOf(rewritten);
            left = List.copyOf(left);
        }
    }

    /**
     * A shared file the addition did not rewrite because it differs from what the initializr last
     * wrote there.
     *
     * @param path        the path relative to the workspace root
     * @param linesToAdd the lines the file needs for the new service, ending in a line feed
     * @since 0.12
     */
    public record LeftFile(String path, String linesToAdd) {
    }

    /**
     * Adds a service to the workspace in a directory.
     *
     * @param directory the workspace root, which holds {@code exeris-workspace.json}
     * @param addition  the service
     * @return what was written and what was left
     * @throws WorkspaceException       with {@code EXT-INIT-5004} when the directory holds no readable
     *                                  descriptor of format 1, {@code EXT-INIT-5005} when the service
     *                                  collides with the workspace, {@code EXT-INIT-5006} when a peer
     *                                  does not exist
     * @throws TargetExistsException    when the service's directory, or {@code frontend/}, exists
     * @throws IllegalArgumentException when a value is invalid for the workspace, such as a package
     * @throws IOException              when a file cannot be written; the descriptor is written last
     * @since 0.12
     */
    public static Result add(Path directory, ServiceAddition addition) throws IOException {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(addition, "addition");
        Workspace workspace = read(directory);
        WorkspaceService service = service(workspace, addition);
        requireFreeTargets(directory, addition);

        Workspace added = workspace.withService(service);
        List<ScaffoldFile> created = new ArrayList<>(WorkspaceFiles.service(added, service, addition.name(),
                addition.entityName(), addition.integrationTests(), addition.durableSaga()));
        if (addition.frontend()) {
            created.addAll(WorkspaceFiles.frontend(added, service));
        }
        ProjectTree tree = new ProjectTree(created);

        Map<String, String> owned = new TreeMap<>(workspace.owned());
        Map<String, String> rewrite = new LinkedHashMap<>();
        List<LeftFile> left = new ArrayList<>();
        for (Map.Entry<String, String> shared : WorkspaceFiles.shared(added).entrySet()) {
            String path = shared.getKey();
            if (isUnchanged(directory.resolve(path), workspace.owned().get(path))) {
                rewrite.put(path, shared.getValue());
                owned.put(path, Workspace.sha256(shared.getValue()));
            } else {
                left.add(new LeftFile(path, linesToAdd(path, added, service)));
            }
        }

        ProjectWriter.writeDirectory(tree, directory, true);
        for (Map.Entry<String, String> file : rewrite.entrySet()) {
            Files.writeString(directory.resolve(file.getKey()), file.getValue(), StandardCharsets.UTF_8);
        }
        Files.writeString(directory.resolve(Workspace.DESCRIPTOR), added.withOwned(owned).toJson(),
                StandardCharsets.UTF_8);
        return new Result(tree.paths(), new ArrayList<>(rewrite.keySet()), left);
    }

    private static Workspace read(Path directory) {
        Path descriptor = directory.resolve(Workspace.DESCRIPTOR);
        if (!Files.isRegularFile(descriptor)) {
            throw new WorkspaceException(DiagnosticId.INITIALIZR_WORKSPACE_UNREADABLE,
                    directory + " holds no " + Workspace.DESCRIPTOR + ", so it is not a workspace the initializr "
                            + "wrote; a backend-only or e2e project is not a workspace");
        }
        try {
            return Workspace.fromJson(Files.readString(descriptor, StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException e) {
            throw new WorkspaceException(DiagnosticId.INITIALIZR_WORKSPACE_UNREADABLE,
                    descriptor + " cannot be read as a workspace descriptor of format " + Workspace.FORMAT + ": " + e,
                    e);
        }
    }

    private static WorkspaceService service(Workspace workspace, ServiceAddition addition) {
        String artifactId = addition.artifactId();
        ProjectScaffoldRequest probe = new ProjectScaffoldRequest(workspace.groupId(), artifactId,
                addition.packageName(), addition.name(), ProjectTopology.BACKEND_ONLY, DatabaseType.H2,
                addition.entityName());
        String packageName = probe.packageName();
        if (artifactId.equals(workspace.artifactId())) {
            throw conflict("the artifactId is the workspace root's, whose coordinates it would share: " + artifactId);
        }
        for (WorkspaceService existing : workspace.services()) {
            if (existing.artifactId().equals(artifactId)) {
                throw conflict("the workspace has the service " + artifactId);
            }
            if (existing.packageName().equals(packageName)) {
                throw conflict("the package " + packageName + " is the one of the service " + existing.artifactId());
            }
            if (ProjectScaffoldRequest.javaPeerSegment(existing.artifactId())
                    .equals(ProjectScaffoldRequest.javaPeerSegment(artifactId))) {
                throw conflict("the Java peer segment '" + ProjectScaffoldRequest.javaPeerSegment(artifactId)
                        + "' is the one of the service " + existing.artifactId());
            }
        }
        requireRunnableOptions(workspace, addition);
        if (addition.frontend() && workspace.frontendService() != null) {
            throw conflict("the workspace has one frontend, carried by the service "
                    + workspace.frontendService().artifactId() + ", and the emitted dev proxy has one target");
        }
        List<String> unknown = addition.consumes().stream()
                .filter(peer -> peer.equals(artifactId) || workspace.service(peer) == null).toList();
        if (!unknown.isEmpty()) {
            throw new WorkspaceException(DiagnosticId.INITIALIZR_PEER_UNKNOWN, "--consumes names "
                    + String.join(", ", unknown) + ", which the workspace does not have or is the service being "
                    + "added; the workspace has " + workspace.services().stream()
                    .map(WorkspaceService::artifactId).collect(Collectors.joining(", ")));
        }
        return new WorkspaceService(artifactId, packageName,
                Workspace.nextPort(workspace.services(), addition.frontend()), addition.consumes(),
                addition.frontend());
    }

    /** Checks that the workspace's broker and database can run what the service is written with. */
    private static void requireRunnableOptions(Workspace workspace, ServiceAddition addition) {
        if (addition.integrationTests() && workspace.broker() == Broker.KAFKA) {
            throw new IllegalArgumentException("the generated integration tests boot the application on the "
                    + "in-memory event provider, which the Kafka binding of this workspace outranks wherever it is "
                    + "on the classpath: --integration-tests with the workspace's broker, kafka");
        }
        if (addition.durableSaga() && workspace.database() != DatabaseType.POSTGRESQL) {
            throw new IllegalArgumentException("the example saga keeps its progress in PostgreSQL, and the "
                    + "workspace is on " + workspace.database().cliValue() + ", where the application cannot run: "
                    + "--durable-saga with the workspace's database, " + workspace.database().cliValue());
        }
    }

    private static WorkspaceException conflict(String message) {
        return new WorkspaceException(DiagnosticId.INITIALIZR_SERVICE_CONFLICT, message);
    }

    private static void requireFreeTargets(Path directory, ServiceAddition addition) {
        Path service = directory.resolve(addition.artifactId());
        if (Files.exists(service)) {
            throw new TargetExistsException(service, "exists");
        }
        Path frontend = directory.resolve("frontend");
        if (addition.frontend() && Files.exists(frontend)) {
            throw new TargetExistsException(frontend, "exists");
        }
    }

    private static boolean isUnchanged(Path file, String recordedHash) {
        if (recordedHash == null || !Files.isRegularFile(file)) {
            return false;
        }
        try {
            return Workspace.sha256(Files.readAllBytes(file)).equals(recordedHash);
        } catch (IOException _) {
            return false;
        }
    }

    private static String linesToAdd(String path, Workspace workspace, WorkspaceService service) {
        return switch (path) {
            case Workspace.POM -> WorkspaceFiles.module(service.artifactId());
            case Workspace.COMPOSE -> ComposeFiles.serviceBlock(Workspace.spec(service), workspace.images(),
                    workspace.kafka())
                    + (service.frontend() ? ComposeFiles.frontendBlock(Workspace.spec(service)) : "");
            case Workspace.DATABASES -> ComposeFiles.databaseStatements(Workspace.spec(service));
            default -> throw new IllegalStateException("not a shared file: " + path);
        };
    }
}
