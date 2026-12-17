package eu.exeris.tooling.initializr.model;

import javax.lang.model.SourceVersion;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * What a new project is: its Maven coordinates, its base package, its topology, its database and
 * the name of the one entity it starts with.
 *
 * <p>Every value is validated on construction, so a request that exists can be written: an invalid
 * value raises {@link IllegalArgumentException} with a message naming it. {@code packageName},
 * {@code name} and {@code entityName} may be passed as {@code null} and are then derived. A Windows
 * device name ({@code CON}, {@code PRN}, {@code AUX}, {@code NUL}, {@code COM1}-{@code COM9},
 * {@code LPT1}-{@code LPT9}, compared without regard to case) is refused as an entity name, as a
 * package segment, and as a groupId or artifactId, or as the part of one before its first dot, because
 * the file or directory it names cannot be extracted on Windows.
 *
 * @param groupId     the Maven groupId of the generated project
 * @param artifactId  the Maven artifactId of the generated project, at most {@value #MAX_ARTIFACT_ID_LENGTH}
 *                    characters, starting with a letter or a digit and not ending in a dot, which
 *                    Windows cannot extract as the archive's root directory; also its npm package
 *                    name, in lower case. For PostgreSQL it matches
 *                    {@code [a-z][a-z0-9]*(-[a-z0-9]+)*}, in every topology but a workspace, whose
 *                    artifactId names the root and whose services carry that rule
 * @param packageName the base package; the entity is written to {@code <packageName>.domain}, and
 *                    the generated {@code Application} to {@code <packageName>}, which the README
 *                    prints in a shell command, so it holds no {@code $}. {@code null} derives it
 *                    from {@code groupId} and {@code artifactId}. A workspace takes none: each
 *                    service derives its own from {@code groupId} and its own artifactId
 * @param name        the project's display name, used as the README title and the POM description;
 *                    one line of characters XML 1.0 allows, with no line separator and no bidirectional
 *                    override; {@code null} uses {@code artifactId}
 * @param topology    which application shape to write
 * @param database    which JDBC driver the backend declares and which connection its README
 *                    configures
 * @param entityName  the simple name of the starting {@code @ExerisDomain} entity, an upper-case
 *                    ASCII identifier that is none of {@link #RESERVED_ENTITY_NAMES} and no Windows
 *                    device name; {@code null} uses {@value #DEFAULT_ENTITY}
 * @param services    the artifactIds of the services a {@link ProjectTopology#WORKSPACE} writes, in
 *                    request order; empty for every other topology. Each is a valid
 *                    {@linkplain #requireServiceName(String) service name}, and no two share an
 *                    artifactId, a package or a Java peer segment
 * @param consumes    the services the service being added consumes; empty here, because a new
 *                    workspace has no service to consume yet ({@link ServiceAddition} carries them
 *                    for an added service)
 * @param frontendService the service of a workspace that carries the frontend, one of
 *                    {@code services}, or {@code null} for none; {@code null} for every other topology
 * @param integrationTests whether the written backend emits the generated integration tests: it sets
 *                    {@code exeris.integrationTests}, gives the build H2 at test scope, and pins the
 *                    integration-test tree to LF in {@code .gitattributes}
 * @param broker      the broker the project is configured for, or {@code null} for
 *                    {@link Broker#NONE}. A broker is a service of the compose file, so it needs
 *                    PostgreSQL, and it is refused with {@code integrationTests}: the generated
 *                    integration tests boot the application on the in-memory event provider, which the
 *                    Kafka binding outranks wherever it is on the classpath
 * @param durableSaga whether every service is written with the example saga that survives the death of
 *                    its process, in place of the plain example entity. Without an {@code entityName} the
 *                    entity is {@value #DEFAULT_DURABLE_ENTITY}. It needs PostgreSQL: the saga's progress
 *                    is kept there, and an H2 project cannot run the application. An entity that is
 *                    one of {@link #RESERVED_DURABLE_ENTITY_NAMES}, or that is named like a service's
 *                    application class, is refused
 * @since 0.10
 */
public record ProjectScaffoldRequest(String groupId, String artifactId, String packageName, String name,
                                     ProjectTopology topology, DatabaseType database, String entityName,
                                     List<String> services, List<String> consumes, String frontendService,
                                     boolean integrationTests, Broker broker, boolean durableSaga) {

    /**
     * The entity name used when none is given.
     *
     * @since 0.10
     */
    public static final String DEFAULT_ENTITY = "Item";

    /**
     * The entity name used when none is given and the example saga is written.
     *
     * @since 0.12
     */
    public static final String DEFAULT_DURABLE_ENTITY = "Order";

    /**
     * The simple names the example saga's sources refer to, which an entity of the same name would
     * shadow or redeclare in a source that imports it, in addition to
     * {@link #RESERVED_ENTITY_NAMES}. An entity may also not be named like the application class of
     * a service it is written for, which is {@linkplain #applicationClassName(String) derived from
     * the artifactId}.
     *
     * @since 0.12
     */
    public static final Set<String> RESERVED_DURABLE_ENTITY_NAMES = Collections.unmodifiableSet(
            new LinkedHashSet<>(List.of("Action", "Saga", "SagaStep", "Long", "Status", "Override", "System",
                    "List", "ArrayList", "Set", "FlowEngine", "FlowContext", "FlowOutcome", "HttpRouter",
                    "KernelProviders", "TransactionalExecutor", "Application", "RuntimeComponents",
                    "Components")));

    /**
     * The simple names the entity template refers to, which an entity of the same name would
     * shadow or redeclare: {@code UUID}, {@code Field} and {@code ExerisDomain} are imported by it,
     * and {@code String} types its generated fields.
     *
     * @since 0.12
     */
    public static final Set<String> RESERVED_ENTITY_NAMES =
            Collections.unmodifiableSet(new LinkedHashSet<>(List.of("UUID", "Field", "ExerisDomain", "String")));

    /**
     * The longest artifactId accepted; with the {@code -frontend} suffix the derived npm package name
     * stays within npm's limit of 214 characters.
     *
     * @since 0.12
     */
    public static final int MAX_ARTIFACT_ID_LENGTH = 100;

    /**
     * The database and role names PostgreSQL refuses or already holds: {@code public} and
     * {@code none} cannot name a role, and a new cluster already has the databases
     * {@code postgres}, {@code template0} and {@code template1}. A name that starts with
     * {@code pg_} is refused for a role as well.
     *
     * @since 0.12
     */
    public static final Set<String> RESERVED_DATABASE_NAMES = Collections.unmodifiableSet(
            new LinkedHashSet<>(List.of("public", "none", "postgres", "template0", "template1")));

    /**
     * The prefix of every database and role name PostgreSQL reserves.
     *
     * @since 0.12
     */
    public static final String RESERVED_DATABASE_PREFIX = "pg_";

    /**
     * The compose services a project's own service shares a name with, in a topology that writes
     * a compose file: the one-shot service that makes the databases, and the frontend. A PostgreSQL
     * artifactId is lower case, so an exact match is the match Compose makes.
     *
     * @since 0.12
     */
    public static final Set<String> RESERVED_COMPOSE_NAMES =
            Collections.unmodifiableSet(new LinkedHashSet<>(List.of("db-init", "frontend")));

    /**
     * The longest service artifactId a workspace accepts: PostgreSQL's identifier limit, which the
     * database and role name derived from it must stay within.
     *
     * @since 0.12
     */
    public static final int MAX_SERVICE_NAME_LENGTH = 63;

    /**
     * The compose service the broker takes. Only a project written with a broker refuses it as a
     * service name outside a workspace, where {@link #RESERVED_SERVICE_NAMES} always does.
     *
     * @since 0.12
     */
    public static final String RESERVED_BROKER_SERVICE = "kafka";

    /**
     * The names a workspace service may not take: the compose services {@code postgres},
     * {@code db-init} and {@code frontend}, and {@code kafka}, which the broker's service uses.
     *
     * @since 0.12
     */
    public static final Set<String> RESERVED_SERVICE_NAMES = Collections.unmodifiableSet(
            new LinkedHashSet<>(List.of("postgres", "db-init", "frontend", RESERVED_BROKER_SERVICE)));

    /**
     * The prefix of the compose service that applies a service's migrations, which no service
     * name starts with.
     *
     * @since 0.12
     */
    public static final String RESERVED_SERVICE_PREFIX = "migrate-";

    private static final String ARTIFACT_ID = "artifactId";
    private static final Pattern WINDOWS_DEVICE = Pattern.compile("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])");
    private static final Pattern MAVEN_ID = Pattern.compile("[A-Za-z0-9_.-]+");
    private static final Pattern ENTITY = Pattern.compile("[A-Z][A-Za-z0-9]*");
    private static final Pattern POSTGRES_ARTIFACT_ID = Pattern.compile("[a-z][a-z0-9]*+(?:-[a-z0-9]++)*+");
    private static final Pattern NOT_PACKAGE_CHAR = Pattern.compile("[^a-z0-9_]");
    private static final Pattern NOT_DATABASE_CHAR = Pattern.compile("[^a-z0-9]+");

    /**
     * Creates a request for one service that does not ask for the generated integration tests.
     *
     * @param groupId     the Maven groupId
     * @param artifactId  the Maven artifactId
     * @param packageName the base package, or {@code null} to derive it
     * @param name        the display name, or {@code null} to use the artifactId
     * @param topology    which application shape to write
     * @param database    which database the backend is written for
     * @param entityName  the starting entity's name, or {@code null} for {@value #DEFAULT_ENTITY}
     * @throws NullPointerException     if {@code groupId}, {@code artifactId}, {@code topology} or
     *                                  {@code database} is {@code null}
     * @throws IllegalArgumentException if a value is not valid for its use
     * @since 0.10
     */
    public ProjectScaffoldRequest(String groupId, String artifactId, String packageName, String name,
                                  ProjectTopology topology, DatabaseType database, String entityName) {
        this(groupId, artifactId, packageName, name, topology, database, entityName, List.of(), List.of(), null,
                false);
    }

    /**
     * Creates a request that is configured for no broker.
     *
     * @param groupId          the Maven groupId
     * @param artifactId       the Maven artifactId
     * @param packageName      the base package, or {@code null} to derive it
     * @param name             the display name, or {@code null} to use the artifactId
     * @param topology         which application shape to write
     * @param database         which database the backend is written for
     * @param entityName       the starting entity's name, or {@code null} for {@value #DEFAULT_ENTITY}
     * @param services         the services of a workspace
     * @param consumes         the peers of a service being added
     * @param frontendService  the service that carries the frontend, or {@code null}
     * @param integrationTests whether to emit the generated integration tests
     * @throws NullPointerException     if {@code groupId}, {@code artifactId}, {@code topology} or
     *                                  {@code database} is {@code null}
     * @throws IllegalArgumentException if a value is not valid for its use
     * @since 0.12
     */
    public ProjectScaffoldRequest(String groupId, String artifactId, String packageName, String name,
                                  ProjectTopology topology, DatabaseType database, String entityName,
                                  List<String> services, List<String> consumes, String frontendService,
                                  boolean integrationTests) {
        this(groupId, artifactId, packageName, name, topology, database, entityName, services, consumes,
                frontendService, integrationTests, Broker.NONE);
    }

    /**
     * Creates a request that does not ask for the example saga.
     *
     * @param groupId          the Maven groupId
     * @param artifactId       the Maven artifactId
     * @param packageName      the base package, or {@code null} to derive it
     * @param name             the display name, or {@code null} to use the artifactId
     * @param topology         which application shape to write
     * @param database         which database the backend is written for
     * @param entityName       the starting entity's name, or {@code null} for {@value #DEFAULT_ENTITY}
     * @param services         the services of a workspace
     * @param consumes         the peers of a service being added
     * @param frontendService  the service that carries the frontend, or {@code null}
     * @param integrationTests whether to emit the generated integration tests
     * @param broker           the broker, or {@code null} for none
     * @throws NullPointerException     if {@code groupId}, {@code artifactId}, {@code topology} or
     *                                  {@code database} is {@code null}
     * @throws IllegalArgumentException if a value is not valid for its use
     * @since 0.12
     */
    public ProjectScaffoldRequest(String groupId, String artifactId, String packageName, String name,
                                  ProjectTopology topology, DatabaseType database, String entityName,
                                  List<String> services, List<String> consumes, String frontendService,
                                  boolean integrationTests, Broker broker) {
        this(groupId, artifactId, packageName, name, topology, database, entityName, services, consumes,
                frontendService, integrationTests, broker, false);
    }

    /**
     * Validates every value and derives the ones passed as {@code null}.
     *
     * @throws NullPointerException     if {@code groupId}, {@code artifactId}, {@code topology} or
     *                                  {@code database} is {@code null}
     * @throws IllegalArgumentException if a value is not valid for its use; the message names it
     */
    public ProjectScaffoldRequest {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(artifactId, ARTIFACT_ID);
        Objects.requireNonNull(topology, "topology");
        Objects.requireNonNull(database, "database");
        requireMavenId("groupId", groupId);
        requireArtifactId(artifactId);

        boolean workspace = topology == ProjectTopology.WORKSPACE;
        if (workspace && packageName != null) {
            throw new IllegalArgumentException("package is not accepted by a workspace, whose services each derive "
                    + "their own from the groupId and their artifactId: " + packageName);
        }
        if (packageName == null) {
            packageName = derivePackage(groupId, artifactId);
        }
        if (!workspace) {
            requirePackage(packageName);
        }
        name = requireName(name, artifactId);
        entityName = requireEntity(entityName, durableSaga);
        broker = requireBroker(broker, database, integrationTests);
        requireDurableSaga(durableSaga, database);

        services = copyOf("services", services);
        consumes = copyOf("consumes", consumes);
        if (workspace) {
            requireWorkspace(groupId, artifactId, services, consumes, frontendService);
        } else {
            if (!services.isEmpty() || !consumes.isEmpty() || frontendService != null) {
                throw new IllegalArgumentException(
                        "services, consumes and a frontend service belong to a workspace, not to the "
                                + topology.cliValue() + " topology");
            }
            requireComposeNames(artifactId, database, broker);
        }
        if (durableSaga) {
            List<String> applications = workspace ? services : List.of(artifactId);
            for (String application : applications) {
                requireNotApplicationClass(entityName, application);
            }
        }
    }

    /** Checks that a project of one service does not take a name its database or compose file reserves. */
    private static void requireComposeNames(String artifactId, DatabaseType database, Broker broker) {
        if (database == DatabaseType.POSTGRESQL) {
            requireDatabaseName(artifactId);
        }
        if (broker == Broker.KAFKA && RESERVED_BROKER_SERVICE.equals(artifactId)) {
            throw new IllegalArgumentException("artifactId is the name of the broker's service in the compose "
                    + "file the project is written with: " + artifactId);
        }
    }

    private static void requireArtifactId(String artifactId) {
        requireMavenId(ARTIFACT_ID, artifactId);
        if (!Character.isLetterOrDigit(artifactId.charAt(0))) {
            throw new IllegalArgumentException("artifactId must start with a letter or a digit: " + artifactId);
        }
        if (artifactId.endsWith(".")) {
            throw new IllegalArgumentException("artifactId must not end in a dot: " + artifactId);
        }
        if (artifactId.length() > MAX_ARTIFACT_ID_LENGTH) {
            throw new IllegalArgumentException(
                    "artifactId may hold at most " + MAX_ARTIFACT_ID_LENGTH + " characters: " + artifactId.length());
        }
    }

    /** Checks that a broker has a compose file to run in and does not meet the integration tests. */
    private static Broker requireBroker(Broker broker, DatabaseType database, boolean integrationTests) {
        if (broker == null || broker == Broker.NONE) {
            return Broker.NONE;
        }
        if (database != DatabaseType.POSTGRESQL) {
            throw new IllegalArgumentException("a broker is a service of the compose file, which only a "
                    + "PostgreSQL project is written with: --broker=" + broker.cliValue() + " with --database="
                    + database.cliValue());
        }
        if (integrationTests) {
            throw new IllegalArgumentException("the generated integration tests boot the application on the "
                    + "in-memory event provider, which the " + broker.cliValue() + " binding outranks wherever it "
                    + "is on the classpath: --broker=" + broker.cliValue() + " with --integration-tests");
        }
        return broker;
    }

    /** Checks that the example saga has a PostgreSQL database to keep its progress in. */
    static void requireDurableSaga(boolean durableSaga, DatabaseType database) {
        if (durableSaga && database != DatabaseType.POSTGRESQL) {
            throw new IllegalArgumentException("the example saga keeps its progress in PostgreSQL, and a project "
                    + "on another database cannot run the application: --durable-saga with --database="
                    + database.cliValue());
        }
    }

    /**
     * Checks that an entity does not take the name of the application class the example saga writes
     * for a service, which its source declares and imports the entity beside.
     */
    static void requireNotApplicationClass(String entityName, String artifactId) {
        if (entityName.equals(applicationClassName(artifactId))) {
            throw new IllegalArgumentException("entity must not be the name of the application class the example "
                    + "saga writes for the service " + artifactId + ": " + entityName);
        }
    }

    private static List<String> copyOf(String what, List<String> values) {
        if (values == null) {
            return List.of();
        }
        for (String value : values) {
            Objects.requireNonNull(value, what);
        }
        return List.copyOf(values);
    }

    /** Checks a package name; the message names what is wrong with it. */
    static void requirePackage(String packageName) {
        if (!SourceVersion.isName(packageName, SourceVersion.latestSupported())) {
            throw new IllegalArgumentException("package is not a Java package name: " + packageName);
        }
        if (packageName.indexOf('$') >= 0) {
            throw new IllegalArgumentException(
                    "package must not hold '$', which a shell expands in the README's run command: " + packageName);
        }
        if ("java".equals(packageName) || packageName.startsWith("java.")) {
            throw new IllegalArgumentException(
                    "package must not start with the segment 'java', which the JVM reserves: " + packageName);
        }
        for (String segment : packageName.split("\\.")) {
            if (WINDOWS_DEVICE.matcher(segment).matches()) {
                throw new IllegalArgumentException(
                        "package must not hold the Windows device name '" + segment + "' as a segment: " + packageName);
            }
        }
    }

    /** Checks a display name, or returns the artifactId for {@code null}. */
    static String requireName(String name, String artifactId) {
        String checked = name == null ? artifactId : name;
        if (checked.isBlank() || checked.codePoints().anyMatch(ProjectScaffoldRequest::isRefusedInName)) {
            throw new IllegalArgumentException(
                    "name must be one non-blank line of characters XML 1.0 allows, with no line separator or "
                            + "bidirectional override: " + checked);
        }
        return checked;
    }

    /** Checks an entity name, or returns {@link #DEFAULT_ENTITY} for {@code null}. */
    static String requireEntity(String entityName) {
        return requireEntity(entityName, false);
    }

    /**
     * Checks an entity name for a service written with or without the example saga, or returns the
     * default of that kind for {@code null}.
     */
    static String requireEntity(String entityName, boolean durableSaga) {
        String defaultEntity = durableSaga ? DEFAULT_DURABLE_ENTITY : DEFAULT_ENTITY;
        String checked = entityName == null ? defaultEntity : entityName;
        if (!ENTITY.matcher(checked).matches()
                || SourceVersion.isKeyword(checked, SourceVersion.latestSupported())) {
            throw new IllegalArgumentException(
                    "entity must be an ASCII Java type name that starts with an upper-case letter: " + checked);
        }
        if (RESERVED_ENTITY_NAMES.contains(checked)) {
            throw new IllegalArgumentException(
                    "entity must not be a name the entity template uses " + RESERVED_ENTITY_NAMES + ": " + checked);
        }
        if (durableSaga && RESERVED_DURABLE_ENTITY_NAMES.contains(checked)) {
            throw new IllegalArgumentException("entity must not be a name the example saga uses "
                    + RESERVED_DURABLE_ENTITY_NAMES + ": " + checked);
        }
        if (WINDOWS_DEVICE.matcher(checked).matches()) {
            throw new IllegalArgumentException("entity must not be a Windows device name: " + checked);
        }
        return checked;
    }

    /**
     * The simple name of the class that starts a service written with the example saga: the
     * artifactId's hyphen-separated runs, each with its first letter upper-cased, followed by
     * {@code Application}. {@code order-svc} gives {@code OrderSvcApplication}.
     *
     * @param artifactId a service's artifactId, which matches {@code [a-z][a-z0-9]*(-[a-z0-9]+)*}
     * @return the class's simple name
     * @since 0.12
     */
    public static String applicationClassName(String artifactId) {
        StringBuilder name = new StringBuilder();
        for (String run : artifactId.split("-")) {
            if (!run.isEmpty()) {
                name.append(Character.toUpperCase(run.charAt(0))).append(run, 1, run.length());
            }
        }
        return name.append("Application").toString();
    }

    private static void requireWorkspace(String groupId, String artifactId, List<String> services,
                                         List<String> consumes, String frontendService) {
        if (services.isEmpty()) {
            throw new IllegalArgumentException("a workspace needs at least one service: --services=<a>[,<b>...]");
        }
        if (!consumes.isEmpty()) {
            throw new IllegalArgumentException("a new workspace has no service to consume; --consumes names "
                    + "services of a workspace that exists and is given with --add-to: " + consumes);
        }
        for (String service : services) {
            requireServiceName(service);
            if (service.equals(artifactId)) {
                throw new IllegalArgumentException("a service has the artifactId of the workspace root, whose "
                        + "coordinates it would share: " + service);
            }
            requireDatabaseNameFree(service);
            requirePackage(derivePackage(groupId, service));
        }
        requireDistinct(services, service -> service, ARTIFACT_ID);
        requireDistinct(services, service -> derivePackage(groupId, service), "package");
        requireDistinct(services, ProjectScaffoldRequest::javaPeerSegment, "Java peer segment");
        if (frontendService != null && !services.contains(frontendService)) {
            throw new IllegalArgumentException("the frontend service is not one of the services " + services + ": "
                    + frontendService);
        }
    }

    private static void requireDistinct(List<String> services, UnaryOperator<String> key, String what) {
        Map<String, String> seen = new HashMap<>();
        for (String service : services) {
            String other = seen.putIfAbsent(key.apply(service), service);
            if (other != null) {
                throw new IllegalArgumentException("services '" + other + "' and '" + service + "' have the same "
                        + what + " '" + key.apply(service) + "'");
            }
        }
    }

    /**
     * Checks the artifactId of a workspace service: it matches {@code [a-z][a-z0-9]*(-[a-z0-9]+)*}, has
     * at most {@value #MAX_SERVICE_NAME_LENGTH} characters, is none of {@link #RESERVED_SERVICE_NAMES},
     * does not start with {@value #RESERVED_SERVICE_PREFIX}, and gives a {@linkplain #javaPeerSegment
     * Java peer segment} that is a Java name. Everything else a service needs derives from the name,
     * and the pattern keeps each derivation injective.
     *
     * @param artifactId the service's artifactId
     * @throws IllegalArgumentException if the name breaks a rule; the message names the rule
     * @since 0.12
     */
    public static void requireServiceName(String artifactId) {
        Objects.requireNonNull(artifactId, ARTIFACT_ID);
        if (!POSTGRES_ARTIFACT_ID.matcher(artifactId).matches()) {
            throw new IllegalArgumentException("a service name must match [a-z][a-z0-9]*(-[a-z0-9]+)*: lower-case "
                    + "letters and digits in hyphen-separated runs, starting with a letter: " + artifactId);
        }
        if (artifactId.length() > MAX_SERVICE_NAME_LENGTH) {
            throw new IllegalArgumentException("a service name may hold at most " + MAX_SERVICE_NAME_LENGTH
                    + " characters, PostgreSQL's identifier limit: " + artifactId);
        }
        if (RESERVED_SERVICE_NAMES.contains(artifactId)) {
            throw new IllegalArgumentException("a service name must not be one of " + RESERVED_SERVICE_NAMES
                    + ", the names of services the compose file holds or reserves: " + artifactId);
        }
        if (artifactId.startsWith(RESERVED_SERVICE_PREFIX)) {
            throw new IllegalArgumentException("a service name must not start with '" + RESERVED_SERVICE_PREFIX
                    + "', which names the services that apply migrations: " + artifactId);
        }
        if (!SourceVersion.isName(javaPeerSegment(artifactId), SourceVersion.latestSupported())) {
            throw new IllegalArgumentException("a service name must give a Java peer segment that is not a keyword "
                    + "or a literal: '" + javaPeerSegment(artifactId) + "' from " + artifactId);
        }
    }

    /**
     * The segment of the package a consumer's generated peer types go under for a peer of this name:
     * the name lower-cased with {@link Locale#ROOT} and its hyphens removed (ADR-048 Amendment 3).
     *
     * @param artifactId a service's artifactId
     * @return the segment
     * @since 0.12
     */
    public static String javaPeerSegment(String artifactId) {
        return artifactId.toLowerCase(Locale.ROOT).replace("-", "");
    }

    /** Checks that the database and role name an artifactId gives is not one PostgreSQL reserves. */
    static void requireDatabaseNameFree(String artifactId) {
        String database = databaseName(artifactId);
        if (RESERVED_DATABASE_NAMES.contains(database) || database.startsWith(RESERVED_DATABASE_PREFIX)) {
            throw new IllegalArgumentException("artifactId gives the PostgreSQL database and role name '" + database
                    + "', which PostgreSQL reserves (" + RESERVED_DATABASE_NAMES + " and every name starting with "
                    + RESERVED_DATABASE_PREFIX + "): " + artifactId);
        }
    }

    /**
     * Derives the database and role name of a service from its artifactId: lower case, every run of
     * characters outside {@code [a-z0-9]} turned into one {@code _}, no leading or trailing
     * {@code _}, and an {@code app_} prefix when the name does not start with a letter.
     *
     * @param artifactId a Maven artifactId
     * @return the database name, a lower-case identifier of letters, digits and {@code _}
     * @since 0.12
     */
    public static String databaseName(String artifactId) {
        String name = NOT_DATABASE_CHAR.matcher(artifactId.toLowerCase(Locale.ROOT)).replaceAll("_");
        name = stripUnderscores(name);
        return name.isEmpty() || !Character.isLetter(name.charAt(0)) ? "app_" + name : name;
    }

    private static String stripUnderscores(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && text.charAt(start) == '_') {
            start++;
        }
        while (end > start && text.charAt(end - 1) == '_') {
            end--;
        }
        return text.substring(start, end);
    }

    private static void requireDatabaseName(String artifactId) {
        if (!POSTGRES_ARTIFACT_ID.matcher(artifactId).matches()) {
            throw new IllegalArgumentException("artifactId must match [a-z][a-z0-9]*(-[a-z0-9]+)*"
                    + " for PostgreSQL: lower-case letters and digits in hyphen-separated runs, starting with a "
                    + "letter, because the compose file names its services and images after it and Docker "
                    + "accepts only a lower-case image name: " + artifactId);
        }
        requireDatabaseNameFree(artifactId);
        if (RESERVED_COMPOSE_NAMES.contains(artifactId)) {
            throw new IllegalArgumentException("artifactId is the name of a service of the compose file the project "
                    + "is written with " + RESERVED_COMPOSE_NAMES + ": " + artifactId);
        }
    }

    /**
     * Derives a base package from Maven coordinates: the groupId's segments followed by the
     * artifactId's, each lower-cased with every character outside {@code [a-z0-9_]} removed.
     *
     * <p>A segment that would start with a digit gets a leading {@code _}, and a segment that is a
     * Java keyword a trailing one. {@code com.example} and {@code order-service} give
     * {@code com.example.order.service}.
     *
     * @param groupId    a Maven groupId
     * @param artifactId a Maven artifactId
     * @return the derived package name, not validated
     * @since 0.10
     */
    public static String derivePackage(String groupId, String artifactId) {
        List<String> segments = new ArrayList<>();
        for (String raw : (groupId + "." + artifactId).split("[.\\-]")) {
            String segment = NOT_PACKAGE_CHAR.matcher(raw.toLowerCase(Locale.ROOT)).replaceAll("");
            if (segment.isEmpty()) {
                continue;
            }
            if (Character.isDigit(segment.charAt(0))) {
                segment = "_" + segment;
            }
            if (SourceVersion.isKeyword(segment, SourceVersion.latestSupported())) {
                segment = segment + "_";
            }
            segments.add(segment);
        }
        return String.join(".", segments);
    }

    private static boolean isRefusedInName(int c) {
        boolean xmlChar = c == 0x9 || c == 0xA || c == 0xD || (c >= 0x20 && c <= 0xD7FF)
                || (c >= 0xE000 && c <= 0xFFFD) || (c >= 0x10000 && c <= 0x10FFFF);
        boolean separator = c == 0x2028 || c == 0x2029 || c == 0x85;
        boolean bidi = (c >= 0x202A && c <= 0x202E) || (c >= 0x2066 && c <= 0x2069);
        return !xmlChar || Character.isISOControl(c) || separator || bidi;
    }

    private static void requireMavenId(String what, String value) {
        if (!MAVEN_ID.matcher(value).matches()) {
            throw new IllegalArgumentException(what + " may hold only letters, digits, '_', '.' and '-': " + value);
        }
        if (value.chars().allMatch(c -> c == '.')) {
            throw new IllegalArgumentException(what + " must hold more than dots, which name a directory: " + value);
        }
        int dot = value.indexOf('.');
        if (WINDOWS_DEVICE.matcher(dot < 0 ? value : value.substring(0, dot)).matches()) {
            throw new IllegalArgumentException(what + " must not start with a Windows device name: " + value);
        }
    }
}
