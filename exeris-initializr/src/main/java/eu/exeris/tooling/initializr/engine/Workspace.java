package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.Broker;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * What the initializr knows about a workspace it wrote, and the file {@code exeris-workspace.json}
 * that holds it. Every shared file the initializr writes or rewrites is a function of this value,
 * so adding a service renders the same bytes a request for all the services would.
 *
 * <p>Besides the fields of the descriptor ADR-091 names, the file holds the root's artifactId and
 * display name and the versions and images the shared files were written with. A shared file that
 * is rewritten therefore keeps what it named, and a newer initializr does not move a pinned image
 * or a version by adding a service.
 *
 * @param artifactId the root's artifactId
 * @param name       the root's display name
 * @param groupId    the groupId of the root and of every service
 * @param database   the database every service is written for
 * @param broker     the broker the compose file starts and every service is configured for; only
 *                   PostgreSQL has one, and a service added later keeps it
 * @param versions   the versions the root POM names
 * @param images     the images the compose file and the Dockerfiles name; the Kafka image is named
 *                   only when {@code broker} is {@link Broker#KAFKA}
 * @param services   the services, in the order they were added
 * @param owned      for each shared file the initializr may rewrite, the SHA-256 of the bytes it
 *                   last wrote there; sorted by path
 */
record Workspace(String artifactId, String name, String groupId, DatabaseType database, Broker broker,
                 ScaffoldVersions versions, Images images, List<WorkspaceService> services,
                 Map<String, String> owned) {

    /** The workspace descriptor's file name, at the workspace root. */
    static final String DESCRIPTOR = "exeris-workspace.json";

    /** The version of the descriptor's format. */
    static final int FORMAT = 1;

    /** The root POM, a shared file. */
    static final String POM = "pom.xml";

    /** The compose file, a shared file of a PostgreSQL workspace. */
    static final String COMPOSE = "docker-compose.yml";

    /** The database script, a shared file of a PostgreSQL workspace. */
    static final String DATABASES = "compose/databases.sql";

    /** The port of the service that carries the frontend: where the emitted dev proxy forwards. */
    static final int FRONTEND_PORT = 8443;

    /** The first port a service without the frontend is given. */
    static final int FIRST_PORT = 8080;

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final String ARTIFACT_ID_KEY = "artifactId";
    private static final String GROUP_ID_KEY = "groupId";
    private static final String IMAGES_KEY = "images";
    private static final String FORMAT_KEY = "format";
    private static final String DATABASE_KEY = "database";
    private static final String VERSIONS_KEY = "versions";
    private static final String SERVICES_KEY = "services";
    private static final String OWNED_KEY = "owned";
    private static final String CONSUMES_KEY = "consumes";
    private static final String FRONTEND_KEY = "frontend";
    private static final String PACKAGE_KEY = "package";
    private static final String NAME_KEY = "name";
    private static final String PORT_KEY = "port";
    private static final String ASSERTJ_KEY = "assertj";
    private static final String TOOLING_KEY = "tooling";
    private static final String POSTGRESQL_KEY = "postgresql";
    private static final String JUNIT_KEY = "junit";
    private static final String H2_KEY = "h2";
    private static final String NGINX_KEY = "nginx";
    private static final String FLYWAY_KEY = "flyway";
    private static final String POSTGRES_KEY = "postgres";
    private static final String JAVA_KEY = "java";
    private static final String NODE_KEY = "node";
    private static final String BROKER_KEY = "broker";
    private static final String KAFKA_KEY = "kafka";
    private static final Set<String> TOP_KEYS = Set.of(ARTIFACT_ID_KEY, DATABASE_KEY, FORMAT_KEY, GROUP_ID_KEY,
            IMAGES_KEY, NAME_KEY, OWNED_KEY, SERVICES_KEY, VERSIONS_KEY);
    private static final Set<String> SERVICE_KEYS = Set.of(ARTIFACT_ID_KEY, CONSUMES_KEY, DATABASE_KEY, FRONTEND_KEY,
            PACKAGE_KEY, PORT_KEY);
    private static final Set<String> VERSION_KEYS = Set.of(ASSERTJ_KEY, H2_KEY, JUNIT_KEY, POSTGRESQL_KEY, TOOLING_KEY);
    private static final Set<String> IMAGE_KEYS = Set.of(FLYWAY_KEY, JAVA_KEY, NGINX_KEY, NODE_KEY, POSTGRES_KEY);

    Workspace {
        Objects.requireNonNull(broker, BROKER_KEY);
        if (broker == Broker.KAFKA && (images.kafka() == null || database != DatabaseType.POSTGRESQL)) {
            throw new IllegalArgumentException("a Kafka workspace needs PostgreSQL and a Kafka image");
        }
        services = List.copyOf(services);
        owned = Collections.unmodifiableMap(new TreeMap<>(owned));
    }

    /** One service of the workspace, as the descriptor records it. */
    record WorkspaceService(String artifactId, String packageName, int port, List<String> consumes,
                            boolean frontend) {

        WorkspaceService {
            consumes = List.copyOf(consumes);
        }

        /** The service's database and role name. */
        String database() {
            return ProjectScaffoldRequest.databaseName(artifactId);
        }
    }

    boolean postgresql() {
        return database == DatabaseType.POSTGRESQL;
    }

    WorkspaceService service(String artifactId) {
        return services.stream().filter(s -> s.artifactId().equals(artifactId)).findFirst().orElse(null);
    }

    WorkspaceService frontendService() {
        return services.stream().filter(WorkspaceService::frontend).findFirst().orElse(null);
    }

    /** The broker as the compose file and the services name it, or {@code null} for none. */
    KafkaSpec kafka() {
        return KafkaSpec.of(broker, artifactId, images);
    }

    /** The services as the compose file and the database script list them: by artifactId. */
    List<ServiceSpec> composeServices() {
        return services.stream().sorted(Comparator.comparing(WorkspaceService::artifactId))
                .map(Workspace::spec).toList();
    }

    ServiceSpec frontendSpec() {
        WorkspaceService frontend = frontendService();
        return frontend == null ? null : spec(frontend);
    }

    static ServiceSpec spec(WorkspaceService service) {
        return new ServiceSpec(service.artifactId(), service.artifactId(), service.port());
    }

    Workspace withService(WorkspaceService service) {
        List<WorkspaceService> all = new ArrayList<>(services);
        all.add(service);
        return new Workspace(artifactId, name, groupId, database, broker, versions, images, all, owned);
    }

    Workspace withOwned(Map<String, String> hashes) {
        return new Workspace(artifactId, name, groupId, database, broker, versions, images, services, hashes);
    }

    /**
     * The port a new service is given: 8443 for the service that carries the frontend, which is where
     * the emitted dev proxy forwards, otherwise the lowest port from 8080 up that no service of the
     * workspace has, skipping 8443.
     */
    static int nextPort(List<WorkspaceService> existing, boolean frontend) {
        if (frontend) {
            return FRONTEND_PORT;
        }
        Set<Integer> taken = new HashSet<>();
        existing.forEach(service -> taken.add(service.port()));
        int port = FIRST_PORT;
        while (taken.contains(port) || port == FRONTEND_PORT) {
            port++;
        }
        return port;
    }

    static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The descriptor's bytes: sorted keys, LF line ends, nothing that depends on the time or machine. */
    String toJson() {
        Map<String, Object> top = new LinkedHashMap<>();
        top.put(FORMAT_KEY, FORMAT);
        top.put(ARTIFACT_ID_KEY, artifactId);
        top.put(NAME_KEY, name);
        top.put(GROUP_ID_KEY, groupId);
        top.put(DATABASE_KEY, database.cliValue());
        if (broker != Broker.NONE) {
            top.put(BROKER_KEY, broker.cliValue());
        }
        top.put(VERSIONS_KEY, Map.of(TOOLING_KEY, versions.tooling(), H2_KEY, versions.h2(),
                POSTGRESQL_KEY, versions.postgresql(), JUNIT_KEY, versions.junit(), ASSERTJ_KEY, versions.assertj()));
        Map<String, Object> pinned = new TreeMap<>(Map.of(POSTGRES_KEY, images.postgres(), FLYWAY_KEY, images.flyway(),
                JAVA_KEY, images.javaRuntime(), NODE_KEY, images.node(), NGINX_KEY, images.nginx()));
        if (broker == Broker.KAFKA) {
            pinned.put(KAFKA_KEY, images.kafka());
        }
        top.put(IMAGES_KEY, pinned);
        List<Object> written = new ArrayList<>();
        for (WorkspaceService service : services) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(ARTIFACT_ID_KEY, service.artifactId());
            entry.put(PACKAGE_KEY, service.packageName());
            entry.put(DATABASE_KEY, service.database());
            entry.put(PORT_KEY, service.port());
            entry.put(CONSUMES_KEY, service.consumes());
            entry.put(FRONTEND_KEY, service.frontend());
            written.add(entry);
        }
        top.put(SERVICES_KEY, written);
        top.put(OWNED_KEY, owned);
        return Json.write(top);
    }

    /**
     * Reads a descriptor.
     *
     * @throws IllegalArgumentException if the text is not JSON of the subset the reader accepts, or
     *                                  is JSON that is not a descriptor of format 1; the message
     *                                  says what is wrong
     */
    static Workspace fromJson(String text) {
        Object parsed = Json.parse(text);
        Map<String, Object> top = object("the descriptor", parsed);
        requireKeys("the descriptor", top, TOP_KEYS, Set.of(BROKER_KEY));
        if (!Objects.equals(top.get(FORMAT_KEY), FORMAT)) {
            throw new IllegalArgumentException("format is " + top.get(FORMAT_KEY) + ", and only format " + FORMAT
                    + " is read");
        }
        DatabaseType database = DatabaseType.fromCliValue(string(top, DATABASE_KEY)).orElseThrow(() ->
                new IllegalArgumentException("database is one of postgresql, h2: " + top.get(DATABASE_KEY)));
        Map<String, Object> versions = object(VERSIONS_KEY, top.get(VERSIONS_KEY));
        requireKeys(VERSIONS_KEY, versions, VERSION_KEYS);
        Broker broker = top.containsKey(BROKER_KEY) ? parseBroker(string(top, BROKER_KEY)) : Broker.NONE;
        Map<String, Object> images = object(IMAGES_KEY, top.get(IMAGES_KEY));
        Set<String> imageKeys = new HashSet<>(IMAGE_KEYS);
        if (broker == Broker.KAFKA) {
            imageKeys.add(KAFKA_KEY);
        }
        requireKeys(IMAGES_KEY, images, imageKeys);
        List<WorkspaceService> services = parseServices(list(SERVICES_KEY, top.get(SERVICES_KEY)));
        Map<String, String> owned = parseOwned(object(OWNED_KEY, top.get(OWNED_KEY)));
        ScaffoldVersions scaffold = new ScaffoldVersions(string(versions, TOOLING_KEY), string(versions, H2_KEY),
                string(versions, POSTGRESQL_KEY), string(versions, JUNIT_KEY), string(versions, ASSERTJ_KEY));
        Images pinned = new Images(string(images, POSTGRES_KEY), string(images, FLYWAY_KEY), string(images, JAVA_KEY),
                string(images, NODE_KEY), string(images, NGINX_KEY),
                broker == Broker.KAFKA ? string(images, KAFKA_KEY) : null);
        String artifactId = string(top, ARTIFACT_ID_KEY);
        String groupId = string(top, GROUP_ID_KEY);
        requireNamesValid(groupId, artifactId, services);
        return new Workspace(artifactId, string(top, NAME_KEY), groupId, database, broker, scaffold, pinned, services,
                owned);
    }

    /** Reads the services and checks them against each other. */
    private static List<WorkspaceService> parseServices(List<?> items) {
        List<WorkspaceService> services = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Set<Integer> ports = new HashSet<>();
        for (Object item : items) {
            WorkspaceService service = parseService(object("a service", item));
            if (!names.add(service.artifactId())) {
                throw new IllegalArgumentException("service listed twice: " + service.artifactId());
            }
            if (!ports.add(service.port())) {
                throw new IllegalArgumentException("port " + service.port() + " is given to more than one service");
            }
            services.add(service);
        }
        if (services.isEmpty()) {
            throw new IllegalArgumentException("the workspace has no service");
        }
        services.forEach(service -> requirePeersListed(service, names));
        if (services.stream().filter(WorkspaceService::frontend).count() > 1) {
            throw new IllegalArgumentException("more than one service carries the frontend");
        }
        return services;
    }

    private static WorkspaceService parseService(Map<String, Object> entry) {
        requireKeys("a service", entry, SERVICE_KEYS);
        String artifactId = string(entry, ARTIFACT_ID_KEY);
        ProjectScaffoldRequest.requireServiceName(artifactId);
        if (!string(entry, DATABASE_KEY).equals(ProjectScaffoldRequest.databaseName(artifactId))) {
            throw new IllegalArgumentException("service " + artifactId + " names the database "
                    + entry.get(DATABASE_KEY) + ", not " + ProjectScaffoldRequest.databaseName(artifactId));
        }
        List<String> consumes = new ArrayList<>();
        for (Object peer : list(CONSUMES_KEY, entry.get(CONSUMES_KEY))) {
            consumes.add(string(Map.of("peer", peer), "peer"));
        }
        return new WorkspaceService(artifactId, string(entry, PACKAGE_KEY), integer(entry, PORT_KEY), consumes,
                bool(entry, FRONTEND_KEY));
    }

    private static void requirePeersListed(WorkspaceService service, Set<String> names) {
        for (String peer : service.consumes()) {
            if (!names.contains(peer)) {
                throw new IllegalArgumentException("service " + service.artifactId() + " consumes " + peer
                        + ", which is no service of the workspace");
            }
        }
    }

    private static Map<String, String> parseOwned(Map<String, Object> hashes) {
        Map<String, String> owned = new TreeMap<>();
        hashes.forEach((path, hash) -> {
            if (!Set.of(POM, COMPOSE, DATABASES).contains(path)) {
                throw new IllegalArgumentException("owned names a file the initializr does not rewrite: " + path);
            }
            String value = string(Map.of("hash", hash), "hash");
            if (!SHA256.matcher(value).matches()) {
                throw new IllegalArgumentException("owned holds no SHA-256 for " + path);
            }
            owned.put(path, value);
        });
        return owned;
    }

    /** Checks the groupId, the root's artifactId and each service's package by the rules of a request. */
    private static void requireNamesValid(String groupId, String artifactId, List<WorkspaceService> services) {
        for (WorkspaceService service : services) {
            new ProjectScaffoldRequest(groupId, artifactId, service.packageName(), null, ProjectTopology.BACKEND_ONLY,
                    DatabaseType.H2, null);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(String what, Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(what + " is not an object");
        }
        return (Map<String, Object>) map;
    }

    private static List<?> list(String what, Object value) {
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException(what + " is not an array");
        }
        return list;
    }

    private static void requireKeys(String what, Map<String, Object> map, Set<String> keys) {
        requireKeys(what, map, keys, Set.of());
    }

    /** Requires every key of {@code keys}, accepts the ones of {@code optional}, and refuses any other. */
    private static void requireKeys(String what, Map<String, Object> map, Set<String> keys, Set<String> optional) {
        for (String key : keys) {
            if (!map.containsKey(key)) {
                throw new IllegalArgumentException(what + " has no '" + key + "'");
            }
        }
        for (String key : map.keySet()) {
            if (!keys.contains(key) && !optional.contains(key)) {
                throw new IllegalArgumentException(what + " has the unknown key '" + key + "'");
            }
        }
    }

    private static Broker parseBroker(String value) {
        Broker broker = Broker.fromCliValue(value).orElseThrow(() ->
                new IllegalArgumentException("broker is kafka: " + value));
        if (broker == Broker.NONE) {
            throw new IllegalArgumentException("broker is written only for a workspace that has one: " + value);
        }
        return broker;
    }

    private static String string(Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof String value) || value.isEmpty()) {
            throw new IllegalArgumentException("'" + key + "' is not a non-empty string");
        }
        return value;
    }

    private static int integer(Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof Integer value) || value < 1 || value > 65535) {
            throw new IllegalArgumentException("'" + key + "' is not a port");
        }
        return value;
    }

    private static boolean bool(Map<String, Object> map, String key) {
        if (!(map.get(key) instanceof Boolean value)) {
            throw new IllegalArgumentException("'" + key + "' is not true or false");
        }
        return value;
    }
}
