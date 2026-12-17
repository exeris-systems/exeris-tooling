package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.Broker;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ProjectTree;
import eu.exeris.tooling.initializr.model.ScaffoldFile;
import eu.exeris.tooling.initializr.model.ServiceAddition;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What a project written with the Kafka broker adds, and that a project without it is unchanged. */
class BrokerTest {

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");
    private static final Images IMAGES = Images.bundled();

    private static ProjectTree single(ProjectTopology topology, Broker broker) {
        return ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "order-service", null, null,
                topology, DatabaseType.POSTGRESQL, "OrderLine", List.of(), List.of(), null, false, broker),
                VERSIONS, IMAGES);
    }

    private static ProjectTree workspace(Broker broker, String... services) {
        return ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "Shop.Suite", null, null,
                ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, null, List.of(services), List.of(), null, false,
                broker), VERSIONS, IMAGES);
    }

    private static String text(ProjectTree tree, String path) {
        return tree.find(path).map(ScaffoldFile::contentAsString)
                .orElseThrow(() -> new AssertionError("no " + path + " in " + tree.paths()));
    }

    private static Map<String, String> bytes(Path root) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                files.put(root.relativize(file).toString(), Files.readString(file, StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    @Test
    @DisplayName("a request that names no broker writes no file, line or descriptor member about one")
    void noBrokerWritesNothingAboutOne() {
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            for (ProjectTree none : List.of(single(topology, Broker.NONE), ProjectGenerator.generate(
                    new ProjectScaffoldRequest("com.example", "order-service", null, null, topology,
                            DatabaseType.POSTGRESQL, "OrderLine"), VERSIONS, IMAGES))) {
                assertThat(none.paths()).noneMatch(path -> path.contains("kafka"));
                assertThat(text(none, "docker-compose.yml")).doesNotContain("kafka", "Kafka");
                assertThat(text(none, "README.md")).doesNotContain("kafka", "Kafka");
            }
        }
        ProjectTree plain = workspace(Broker.NONE, "a", "b");
        assertThat(plain.paths()).noneMatch(path -> path.contains("kafka"));
        assertThat(text(plain, "docker-compose.yml")).doesNotContain("kafka", "Kafka");
        assertThat(text(plain, "exeris-workspace.json")).doesNotContain("broker", "kafka");
    }

    @Test
    @DisplayName("the entity and every other file but the POM, the README and the compose file are the same with the broker")
    void sourcesAreTheSame() {
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            ProjectTree plain = single(topology, Broker.NONE);
            ProjectTree kafka = single(topology, Broker.KAFKA);
            List<String> added = kafka.paths().stream().filter(path -> !plain.paths().contains(path)).toList();
            assertThat(added).hasSize(1).allMatch(path -> path.endsWith("kafka-consumer.properties"));
            for (String path : plain.paths()) {
                if (path.endsWith("pom.xml") && !path.startsWith("frontend/") || path.endsWith("README.md")
                        || path.equals("docker-compose.yml")) {
                    continue;
                }
                assertThat(text(kafka, path)).as(topology + " " + path).isEqualTo(text(plain, path));
            }
        }
    }

    @Test
    @DisplayName("a backend-only project gets the binding, the consumer file, the broker and the consumer settings")
    void backendOnly() {
        ProjectTree tree = single(ProjectTopology.BACKEND_ONLY, Broker.KAFKA);
        assertThat(text(tree, "pom.xml")).contains("<artifactId>exeris-kernel-community-kafka</artifactId>",
                "<version>${exeris.kernel.version}</version>", "<scope>runtime</scope>");
        assertThat(text(tree, "kafka-consumer.properties")).contains("enable.auto.commit=false")
                .doesNotContain("auto.offset.reset");
        String compose = text(tree, "docker-compose.yml");
        assertThat(compose).contains("  kafka:\n    image: " + IMAGES.kafka() + "\n")
                .contains("KAFKA_AUTO_CREATE_TOPICS_ENABLE: \"true\"", "KAFKA_NUM_PARTITIONS: \"1\"")
                .contains("      kafka:\n        condition: service_healthy\n")
                .contains("EXERIS_EVENTS_KAFKA_BOOTSTRAP_SERVERS: \"kafka:19092\"")
                .contains("EXERIS_EVENTS_KAFKA_GROUP_ID: \"order-service\"")
                .contains("EXERIS_EVENTS_KAFKA_TOPIC_PREFIX: \"order-service.\"")
                .contains("EXERIS_EVENTS_KAFKA_CONSUMER_PROPERTIES_FILE: \"/etc/exeris/kafka-consumer.properties\"")
                .contains("- \"./kafka-consumer.properties:/etc/exeris/kafka-consumer.properties:ro\"")
                .endsWith("volumes:\n  pgdata:\n  kafkadata:\n");
        assertThat(compose.indexOf("  kafka:")).isGreaterThan(compose.indexOf("  db-init:"))
                .isLessThan(compose.indexOf("  \"migrate-order-service\":"));
        assertThat(text(tree, "README.md")).contains("### Events through Kafka", "`--broker=kafka`",
                "`events.kafka.group-id` | `order-service`", "`events.kafka.topic-prefix` | `order-service.`",
                "-Dexeris.events.kafka.consumer-properties-file=kafka-consumer.properties",
                "protected EventPayloadCodecRegistry eventPayloadCodecRegistry()", "exeris-kernel-community", "The broker creates the topics", "| `kafka` | Apache Kafka");
    }

    @Test
    @DisplayName("an e2e project mounts the consumer file of its backend directory")
    void e2e() {
        ProjectTree tree = single(ProjectTopology.E2E, Broker.KAFKA);
        assertThat(tree.paths()).contains("backend/kafka-consumer.properties");
        assertThat(text(tree, "docker-compose.yml"))
                .contains("- \"./backend/kafka-consumer.properties:/etc/exeris/kafka-consumer.properties:ro\"");
        assertThat(text(tree, "README.md")).contains("mounts `backend/kafka-consumer.properties`")
                .contains("-Dexeris.events.kafka.consumer-properties-file=kafka-consumer.properties");
    }

    @Test
    @DisplayName("every service of a workspace has its own group id and the workspace's one topic prefix")
    void workspaceServices() {
        ProjectTree tree = workspace(Broker.KAFKA, "catalog", "order-svc");
        String compose = text(tree, "docker-compose.yml");
        assertThat(compose).contains("EXERIS_EVENTS_KAFKA_GROUP_ID: \"catalog\"",
                "EXERIS_EVENTS_KAFKA_GROUP_ID: \"order-svc\"");
        assertThat(compose.split("EXERIS_EVENTS_KAFKA_TOPIC_PREFIX: \"shop-suite\\.\"", -1)).hasSize(3);
        assertThat(tree.paths()).contains("catalog/kafka-consumer.properties", "order-svc/kafka-consumer.properties");
        assertThat(text(tree, "catalog/pom.xml")).contains("exeris-kernel-community-kafka");
        assertThat(text(tree, "order-svc/README.md")).contains("`events.kafka.group-id` | `order-svc`",
                "-Dexeris.events.kafka.consumer-properties-file=order-svc/kafka-consumer.properties");
        assertThat(text(tree, "README.md")).contains("--broker=kafka");
        assertThat(text(tree, "exeris-workspace.json")).contains("\"broker\": \"kafka\"", "\"kafka\": \"apache/kafka");
    }

    @Test
    @DisplayName("a service added later keeps the workspace's broker, and the result is what writing every service gives")
    void addKeepsTheBroker(@TempDir Path tmp) throws IOException {
        ProjectWriter.writeDirectory(workspace(Broker.KAFKA, "catalog"), tmp.resolve("added"), false);
        WorkspaceAdder.add(tmp.resolve("added"), new ServiceAddition("orders", null, null, null, List.of("catalog"),
                false, false));
        ProjectWriter.writeDirectory(workspace(Broker.KAFKA, "catalog", "orders"), tmp.resolve("all"), false);
        Map<String, String> added = bytes(tmp.resolve("added"));
        Map<String, String> all = bytes(tmp.resolve("all"));
        assertThat(added.keySet()).isEqualTo(all.keySet());
        for (String path : all.keySet()) {
            if (path.equals("orders/pom.xml") || path.equals("orders/README.md")
                    || path.equals("exeris-workspace.json")) {
                continue;
            }
            assertThat(added).as(path).containsEntry(path, all.get(path));
        }
        assertThat(added.get("orders/kafka-consumer.properties")).contains("enable.auto.commit=false");
        assertThat(added.get("exeris-workspace.json")).contains("\"broker\": \"kafka\"");
        assertThat(added.get("docker-compose.yml")).contains("EXERIS_EVENTS_KAFKA_GROUP_ID: \"orders\"")
                .contains("EXERIS_EVENTS_KAFKA_TOPIC_PREFIX: \"shop-suite.\"");
    }

    @Test
    @DisplayName("an edited compose file is left, and the service lines to add carry the consumer settings")
    void editedComposeCarriesTheSettings(@TempDir Path tmp) throws IOException {
        ProjectWriter.writeDirectory(workspace(Broker.KAFKA, "catalog"), tmp, false);
        Files.writeString(tmp.resolve("docker-compose.yml"),
                Files.readString(tmp.resolve("docker-compose.yml")) + "# mine\n");
        WorkspaceAdder.Result result = WorkspaceAdder.add(tmp,
                new ServiceAddition("orders", null, null, null, List.of(), false, false));
        assertThat(result.left()).filteredOn(left -> left.path().equals("docker-compose.yml")).singleElement()
                .satisfies(left -> assertThat(left.linesToAdd())
                        .contains("EXERIS_EVENTS_KAFKA_GROUP_ID: \"orders\"", "service_healthy"));
    }

    @Test
    @DisplayName("a workspace with a broker refuses the integration tests of a service added to it")
    void addRefusesIntegrationTests(@TempDir Path tmp) throws IOException {
        ProjectWriter.writeDirectory(workspace(Broker.KAFKA, "catalog"), tmp, false);
        ServiceAddition addition = new ServiceAddition("orders", null, null, null, List.of(), false, true);
        assertThatThrownBy(() -> WorkspaceAdder.add(tmp, addition))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("integration tests");
        assertThat(tmp.resolve("orders")).doesNotExist();
    }

    @Test
    @DisplayName("the descriptor of a workspace with a broker round-trips, and one without keeps no broker key")
    void descriptorRoundTrip() {
        String json = text(workspace(Broker.KAFKA, "a", "b"), "exeris-workspace.json");
        Workspace read = Workspace.fromJson(json);
        assertThat(read.broker()).isEqualTo(Broker.KAFKA);
        assertThat(read.images().kafka()).isEqualTo(IMAGES.kafka());
        assertThat(read.toJson()).isEqualTo(json);
        assertThat(Workspace.fromJson(text(workspace(Broker.NONE, "a"), "exeris-workspace.json")).broker())
                .isEqualTo(Broker.NONE);
    }

    @Test
    @DisplayName("a descriptor that names a broker without its image, an unknown broker, or an image with no broker is refused")
    void descriptorRefusals() {
        String json = text(workspace(Broker.KAFKA, "a"), "exeris-workspace.json");
        String noImage = json.replaceAll("\\n    \"kafka\": \"[^\"]*\",", "");
        assertThat(noImage).doesNotContain("apache/kafka");
        assertThatThrownBy(() -> Workspace.fromJson(noImage)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no 'kafka'");
        String unknownBroker = json.replace("\"broker\": \"kafka\"", "\"broker\": \"rabbit\"");
        assertThatThrownBy(() -> Workspace.fromJson(unknownBroker))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("broker is kafka");
        String imageWithoutBroker = json.replace("\"broker\": \"kafka\",\n  ", "");
        assertThatThrownBy(() -> Workspace.fromJson(imageWithoutBroker))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unknown key 'kafka'");
        String namedNone = json.replace("\"broker\": \"kafka\"", "\"broker\": \"none\"");
        assertThatThrownBy(() -> Workspace.fromJson(namedNone))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a broker needs PostgreSQL, refuses the integration tests, and takes the compose name kafka")
    void refusals() {
        List<String> none = List.of();
        List<String> services = List.of("a");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.H2, null, none, none, null, false, Broker.KAFKA))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("PostgreSQL");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.WORKSPACE, DatabaseType.H2, null, services, none, null, false, Broker.KAFKA))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("PostgreSQL");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, null, services, none, null, true,
                Broker.KAFKA)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--integration-tests");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "kafka", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null, none, none, null, false,
                Broker.KAFKA)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("broker's service");
        assertThat(new ProjectScaffoldRequest("com.example", "kafka", null, null, ProjectTopology.BACKEND_ONLY,
                DatabaseType.POSTGRESQL, null).broker()).isEqualTo(Broker.NONE);
    }

    @Test
    @DisplayName("images that name no Kafka image cannot write a broker")
    void imagesNeedKafka() {
        Images none = new Images(IMAGES.postgres(), IMAGES.flyway(), IMAGES.javaRuntime(), IMAGES.node(),
                IMAGES.nginx());
        assertThat(none.kafka()).isNull();
        ProjectScaffoldRequest request = new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null, List.of(), List.of(), null, false,
                Broker.KAFKA);
        assertThatThrownBy(() -> ProjectGenerator.generate(request, VERSIONS, none))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Kafka image");
    }

    @Test
    @DisplayName("the output is a function of the request: the same request twice gives the same bytes")
    void deterministic() {
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            ProjectTree first = single(topology, Broker.KAFKA);
            ProjectTree second = single(topology, Broker.KAFKA);
            assertThat(first.paths()).isEqualTo(second.paths());
            first.paths().forEach(path -> assertThat(text(first, path)).isEqualTo(text(second, path)));
        }
    }
}
