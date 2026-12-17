package eu.exeris.tooling.initializr.cli;

import eu.exeris.tooling.initializr.model.Broker;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ServiceAddition;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parsed command-line arguments of {@link InitializrCliMain}.
 *
 * <p>Every argument is one of the switches below, a value switch written {@code --switch=value}.
 * An unknown switch, a positional argument, a switch given twice, a value switch without its value,
 * a flag with one, and a value the request does not accept are argument errors, so a run never
 * goes ahead with an option silently dropped.
 *
 * <pre>
 * --topology=backend-only|e2e|workspace      default backend-only
 * --group-id=&lt;groupId&gt;                        default com.example
 * --artifact-id=&lt;artifactId&gt;                  default demo
 * --package=&lt;package&gt;                         default derived from the groupId and the artifactId
 * --name=&lt;text&gt;                               default the artifactId
 * --database=postgresql|h2                    default postgresql
 * --broker=kafka|none                         default none; kafka needs postgresql
 * --entity=&lt;TypeName&gt;                         default Item, or Order with --durable-saga
 * --services=&lt;a&gt;[,&lt;b&gt;...]                    the services of a workspace
 * --frontend=&lt;service&gt;                        the service that carries the workspace's frontend
 * --consumes=&lt;p&gt;[,&lt;q&gt;...]                    the services the service being added consumes
 * --add-to=&lt;dir&gt;                              add the service --artifact-id names to the workspace in dir
 * --output-dir=&lt;dir&gt;                          default ./&lt;artifactId&gt;
 * --zip=&lt;file&gt;                                write a ZIP archive instead of a directory
 * --integration-tests                         emit the generated integration tests in the backend
 * --durable-saga                              write an example saga that survives its process
 * --force                                     write into a non-empty directory or over an archive
 * --version                                   print the version and exit
 * --help                                      print the usage and exit
 * </pre>
 *
 * <p>{@code --add-to} adds one service to a workspace that exists. It requires {@code --artifact-id}
 * and takes {@code --package}, {@code --name}, {@code --entity}, {@code --consumes},
 * {@code --frontend} (which names that service), {@code --integration-tests} and
 * {@code --durable-saga}; the group, the
 * database and the broker are the workspace's, so every other switch is refused with it.
 *
 * @param action    what the run does
 * @param request   the project to write; {@code null} unless {@code action} is
 *                  {@link Action#GENERATE} and {@code addTo} is {@code null}
 * @param addition  the service to add to the workspace in {@code addTo}; {@code null} unless
 *                  {@code addTo} is set
 * @param addTo     the workspace root {@code --add-to} names, or {@code null}
 * @param outputDir the directory to write the project into; {@code null} when {@code zip} is set,
 *                  when {@code addTo} is set, or when {@code action} is not {@link Action#GENERATE}
 * @param zip       the archive to write instead of a directory, or {@code null}
 * @param force     whether to write into a non-empty directory or over an existing archive
 * @since 0.10
 */
public record InitializrArgs(Action action, ProjectScaffoldRequest request, ServiceAddition addition, Path addTo,
                             Path outputDir, Path zip, boolean force) {

    private static final String TOPOLOGY = "--topology";
    private static final String GROUP_ID = "--group-id";
    private static final String ARTIFACT_ID = "--artifact-id";
    private static final String PACKAGE = "--package";
    private static final String NAME = "--name";
    private static final String DATABASE = "--database";
    private static final String BROKER = "--broker";
    private static final String ENTITY = "--entity";
    private static final String OUTPUT_DIR = "--output-dir";
    private static final String ZIP_FLAG = "--zip";
    private static final String SERVICES = "--services";
    private static final String FRONTEND = "--frontend";
    private static final String CONSUMES = "--consumes";
    private static final String ADD_TO = "--add-to";
    private static final String INTEGRATION_TESTS_FLAG = "--integration-tests";
    private static final String DURABLE_SAGA_FLAG = "--durable-saga";
    private static final String FORCE_FLAG = "--force";
    private static final String VERSION = "--version";
    private static final String HELP = "--help";

    private static final Set<String> VALUE_SWITCHES =
            Set.of(TOPOLOGY, GROUP_ID, ARTIFACT_ID, PACKAGE, NAME, DATABASE, BROKER, ENTITY, SERVICES, FRONTEND,
                    CONSUMES, ADD_TO, OUTPUT_DIR, ZIP_FLAG);
    private static final List<String> REFUSED_WITH_ADD_TO = List.of(TOPOLOGY, GROUP_ID, DATABASE, BROKER, SERVICES,
            OUTPUT_DIR, ZIP_FLAG, FORCE_FLAG);
    private static final Set<String> FLAGS =
            Set.of(INTEGRATION_TESTS_FLAG, DURABLE_SAGA_FLAG, FORCE_FLAG, VERSION, HELP);

    /**
     * What a run of the command line does.
     *
     * @since 0.10
     */
    public enum Action {
        /** Writes the project the request describes. */
        GENERATE,
        /** Prints the initializr's version. */
        VERSION,
        /** Prints the usage text. */
        HELP
    }

    /**
     * Parses the command line.
     *
     * @param args the arguments, as passed to {@code main}
     * @return the parsed arguments
     * @throws IllegalArgumentException with a message naming the offending argument when an
     *                                  argument is not one of the switches, is given twice or
     *                                  without its value, or holds a value the request does not
     *                                  accept; the command line turns it into exit status 2
     * @since 0.10
     */
    public static InitializrArgs parse(String[] args) {
        Map<String, String> values = new HashMap<>();
        for (String arg : args) {
            record(values, arg);
        }
        if (values.containsKey(HELP)) {
            return new InitializrArgs(Action.HELP, null, null, null, null, null, false);
        }
        if (values.containsKey(VERSION)) {
            return new InitializrArgs(Action.VERSION, null, null, null, null, null, false);
        }
        if (values.containsKey(OUTPUT_DIR) && values.containsKey(ZIP_FLAG)) {
            throw new IllegalArgumentException(OUTPUT_DIR + " and " + ZIP_FLAG + " are alternatives; pass one");
        }

        if (values.containsKey(ADD_TO)) {
            return addition(values);
        }

        ProjectScaffoldRequest request = new ProjectScaffoldRequest(
                values.getOrDefault(GROUP_ID, "com.example"),
                values.getOrDefault(ARTIFACT_ID, "demo"),
                values.get(PACKAGE),
                values.get(NAME),
                topology(values),
                database(values),
                values.get(ENTITY),
                list(values, SERVICES),
                list(values, CONSUMES),
                values.get(FRONTEND),
                values.containsKey(INTEGRATION_TESTS_FLAG),
                broker(values),
                values.containsKey(DURABLE_SAGA_FLAG));
        Path zip = values.containsKey(ZIP_FLAG) ? Path.of(values.get(ZIP_FLAG)) : null;
        Path outputDir = zip != null ? null : Path.of(values.getOrDefault(OUTPUT_DIR, request.artifactId()));
        return new InitializrArgs(Action.GENERATE, request, null, null, outputDir, zip,
                values.containsKey(FORCE_FLAG));
    }

    private static InitializrArgs addition(Map<String, String> values) {
        for (String refused : REFUSED_WITH_ADD_TO) {
            if (values.containsKey(refused)) {
                throw new IllegalArgumentException(refused + " is not accepted with " + ADD_TO
                        + ": the group, the database and the broker are the workspace's, and the service is written "
                        + "in place");
            }
        }
        String artifactId = values.get(ARTIFACT_ID);
        if (artifactId == null) {
            throw new IllegalArgumentException(ADD_TO + " needs " + ARTIFACT_ID + ", the service to add");
        }
        String frontend = values.get(FRONTEND);
        if (frontend != null && !frontend.equals(artifactId)) {
            throw new IllegalArgumentException(FRONTEND + " names the service being added, " + artifactId
                    + ", with " + ADD_TO + ": " + frontend);
        }
        ServiceAddition addition = new ServiceAddition(artifactId, values.get(PACKAGE), values.get(NAME),
                values.get(ENTITY), list(values, CONSUMES), frontend != null,
                values.containsKey(INTEGRATION_TESTS_FLAG), values.containsKey(DURABLE_SAGA_FLAG));
        return new InitializrArgs(Action.GENERATE, null, addition, Path.of(values.get(ADD_TO)), null, null, false);
    }

    /** The comma-separated names of a switch, in the order given; empty when the switch is absent. */
    private static List<String> list(Map<String, String> values, String switchName) {
        String given = values.get(switchName);
        if (given == null) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (String name : given.split(",", -1)) {
            if (name.isBlank()) {
                throw new IllegalArgumentException(switchName + " is a comma-separated list of names, with none "
                        + "empty: " + given);
            }
            names.add(name.trim());
        }
        return names;
    }

    private static void record(Map<String, String> values, String arg) {
        int eq = arg.indexOf('=');
        String name = eq < 0 ? arg : arg.substring(0, eq);
        String value = eq < 0 ? null : arg.substring(eq + 1);
        requireKnownShape(arg, name, value);
        if (values.putIfAbsent(name, value == null ? "" : value) != null) {
            throw new IllegalArgumentException(name + " is given more than once");
        }
    }

    private static void requireKnownShape(String arg, String name, String value) {
        if (VALUE_SWITCHES.contains(name)) {
            if (value == null || value.isEmpty()) {
                throw new IllegalArgumentException(name + " takes a value: " + name + "=<value>");
            }
        } else if (FLAGS.contains(name)) {
            if (value != null) {
                throw new IllegalArgumentException(name + " takes no value");
            }
        } else {
            throw new IllegalArgumentException(arg.startsWith("--")
                    ? "Unknown switch: " + name
                    : "Unexpected argument: " + arg + " (every argument is a --switch)");
        }
    }

    private static ProjectTopology topology(Map<String, String> values) {
        String given = values.get(TOPOLOGY);
        if (given == null) {
            return ProjectTopology.BACKEND_ONLY;
        }
        return ProjectTopology.fromCliValue(given).orElseThrow(() ->
                new IllegalArgumentException(TOPOLOGY + " is one of backend-only, e2e, workspace: " + given));
    }

    private static Broker broker(Map<String, String> values) {
        String given = values.get(BROKER);
        if (given == null) {
            return Broker.NONE;
        }
        return Broker.fromCliValue(given).orElseThrow(() ->
                new IllegalArgumentException(BROKER + " is one of kafka, none: " + given));
    }

    private static DatabaseType database(Map<String, String> values) {
        String given = values.get(DATABASE);
        if (given == null) {
            return DatabaseType.POSTGRESQL;
        }
        return DatabaseType.fromCliValue(given).orElseThrow(() ->
                new IllegalArgumentException(DATABASE + " is one of postgresql, h2: " + given));
    }
}
