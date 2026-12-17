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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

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

/** What a project written with the example saga adds, and that a project without it is unchanged. */
class DurableSagaTest {

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");
    private static final Images IMAGES = Images.bundled();
    private static final String SOURCES = "src/main/java/com/example/order/service/";
    private static final List<String> NONE = List.of();

    private static ProjectTree single(ProjectTopology topology, DatabaseType database, boolean durable,
                                      String entity) {
        return ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "order-service", null, null,
                topology, database, entity, NONE, NONE, null, false, Broker.NONE, durable), VERSIONS, IMAGES);
    }

    private static ProjectTree workspace(boolean durable, String entity, String... services) {
        return ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, entity, List.of(services), NONE,
                List.of(services).contains("order-svc") ? "order-svc" : null,
                false, Broker.NONE, durable), VERSIONS, IMAGES);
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
    @DisplayName("a backend-only project gets the entity with its saga, the two classes, the script and the manifest's class")
    void backendOnly() {
        ProjectTree tree = single(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, true, null);
        assertThat(tree.paths()).contains(SOURCES + "domain/Order.java", SOURCES + "OrderFulfilment.java",
                SOURCES + "OrderServiceApplication.java", "durable-demo.sh", "docker-compose.yml")
                .doesNotContain(SOURCES + "domain/Item.java");
        assertThat(tree.find("durable-demo.sh").orElseThrow().executable()).isTrue();
        assertThat(text(tree, SOURCES + "domain/Order.java")).contains("@Saga(name = \"OrderFulfilment\"",
                "module = \"orders\", path = \"/orders\", versioned = true",
                "service = \"order-service\", command = \"Reserve\", compensation = \"release\"");
        assertThat(text(tree, SOURCES + "OrderFulfilment.java")).contains(
                "package com.example.order.service;", "public class OrderFulfilment extends OrderFulfilmentFlow");
        assertThat(text(tree, SOURCES + "OrderServiceApplication.java")).contains(
                "public class OrderServiceApplication extends Application",
                "protected OrderFulfilmentFlow createOrderFulfilmentFlow()",
                "new OrderFulfilment(KernelProviders.flowEngine(), orderRepository())",
                "(OrderFulfilment) orderFulfilmentFlow()");
        assertThat(text(tree, "pom.xml")).contains(
                "<exeris.mainClass>com.example.order.service.OrderServiceApplication</exeris.mainClass>");
        String script = text(tree, "durable-demo.sh");
        assertThat(script).startsWith("#!/bin/sh\n").contains("url=http://localhost:8080/orders",
                "docker compose kill -s KILL order-service", "docker compose start order-service");
        assertThat(text(tree, "README.md")).contains("### The saga that outlives its process", "sh durable-demo.sh",
                "`OrderServiceApplication`", "`com.example.order.service.OrderServiceApplication`")
                .doesNotContain("order.service.Application`", "The frontend's detail page");
    }

    @Test
    @DisplayName("an e2e project keeps the sources in backend/ and the script beside the compose file")
    void e2e() {
        ProjectTree tree = single(ProjectTopology.E2E, DatabaseType.POSTGRESQL, true, "Parcel");
        assertThat(tree.paths()).contains("backend/" + SOURCES + "domain/Parcel.java",
                "backend/" + SOURCES + "ParcelFulfilment.java", "backend/" + SOURCES + "OrderServiceApplication.java",
                "durable-demo.sh");
        assertThat(text(tree, "durable-demo.sh")).contains("url=http://localhost:8443/parcels");
        assertThat(text(tree, "backend/pom.xml")).contains("OrderServiceApplication</exeris.mainClass>");
        assertThat(text(tree, "README.md")).contains("The frontend's detail page has a button for each of the last "
                + "three.", "`POST /parcels/{id}/saga`");
    }

    @Test
    @DisplayName("a workspace gives every service its own script, and names its application class in its README")
    void workspaceServices() {
        ProjectTree tree = workspace(true, null, "catalog", "order-svc");
        for (String service : List.of("catalog", "order-svc")) {
            String base = "src/main/java/com/example/" + service.replace("-", "/") + "/";
            assertThat(tree.paths()).contains(service + "/durable-demo.sh", service + "/" + base + "domain/Order.java",
                    service + "/" + base + "OrderFulfilment.java");
            assertThat(tree.find(service + "/durable-demo.sh").orElseThrow().executable()).isTrue();
        }
        assertThat(text(tree, "catalog/durable-demo.sh")).contains("docker compose kill -s KILL catalog",
                "localhost:8080/orders");
        assertThat(text(tree, "order-svc/durable-demo.sh")).contains("docker compose kill -s KILL order-svc");
        assertThat(text(tree, "catalog/pom.xml")).contains(
                "com.example.catalog.CatalogApplication</exeris.mainClass>", "<id>seed-metadata</id>");
        assertThat(text(tree, "order-svc/pom.xml")).contains(
                "com.example.order.svc.OrderSvcApplication</exeris.mainClass>");
        assertThat(text(tree, "order-svc/README.md")).contains("sh order-svc/durable-demo.sh",
                "`com.example.order.svc.OrderSvcApplication`", "The frontend's detail page");
        assertThat(text(tree, "catalog/README.md")).doesNotContain("The frontend's detail page");
    }

    @Test
    @DisplayName("a service added with the option is the service the request for all of them writes")
    void addedServiceEqualsWrittenService(@TempDir Path tmp) throws IOException {
        ProjectWriter.writeDirectory(workspace(false, null, "catalog"), tmp.resolve("added"), false);
        WorkspaceAdder.add(tmp.resolve("added"),
                new ServiceAddition("orders", null, null, "Parcel", List.of(), false, false, true));
        ProjectWriter.writeDirectory(ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop", null,
                null, ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, "Parcel", List.of("catalog", "orders"), NONE, null,
                false, Broker.NONE, true), VERSIONS, IMAGES), tmp.resolve("one"), false);
        Map<String, String> added = bytes(tmp.resolve("added"));
        Map<String, String> one = bytes(tmp.resolve("one"));
        for (String path : one.keySet()) {
            if (path.startsWith("orders/")) {
                assertThat(added).as(path).containsEntry(path, one.get(path));
            }
        }
        assertThat(added).containsKeys("orders/durable-demo.sh", "orders/src/main/java/com/example/orders/"
                + "OrdersApplication.java");
        assertThat(added.get("catalog/pom.xml")).doesNotContain("durable");
        assertThat(added.get("exeris-workspace.json")).doesNotContain("durable");
        assertThat(Files.isExecutable(tmp.resolve("added/orders/durable-demo.sh"))).isTrue();
        assertThat(added.get("docker-compose.yml")).contains("EXERIS_FLOW_PERSISTENCEENABLED: \"true\"");
    }

    @Test
    @DisplayName("a workspace on H2 refuses a service added with the example saga, and writes nothing")
    void addRefusesH2(@TempDir Path tmp) throws IOException {
        ProjectWriter.writeDirectory(ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop", null,
                null, ProjectTopology.WORKSPACE, DatabaseType.H2, null, List.of("catalog"), NONE, null, false),
                VERSIONS, IMAGES), tmp, false);
        ServiceAddition addition = new ServiceAddition("orders", null, null, null, NONE, false, false, true);
        assertThatThrownBy(() -> WorkspaceAdder.add(tmp, addition)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--durable-saga with the workspace's database, h2");
        assertThat(tmp.resolve("orders")).doesNotExist();
    }

    @Test
    @DisplayName("every PostgreSQL project turns saga persistence on in the compose file and the README, with or without the option")
    void persistenceIsOnForEveryPostgresqlProject() {
        for (boolean durable : new boolean[] {false, true}) {
            for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
                ProjectTree tree = single(topology, DatabaseType.POSTGRESQL, durable, null);
                assertThat(text(tree, "docker-compose.yml")).contains(
                        "      EXERIS_PERSISTENCE_RUNMIGRATIONS: \"true\"\n      EXERIS_FLOW_PERSISTENCEENABLED: \"true\"\n");
                assertThat(text(tree, "README.md")).contains("| `exeris.flow.persistenceEnabled` | `true` |",
                        "-Dexeris.flow.persistenceEnabled=true");
            }
            ProjectTree tree = workspace(durable, null, "catalog", "order-svc");
            assertThat(text(tree, "docker-compose.yml").split("EXERIS_FLOW_PERSISTENCEENABLED: \"true\"", -1))
                    .hasSize(3);
            assertThat(text(tree, "catalog/README.md")).contains("| `exeris.flow.persistenceEnabled` | `true` |",
                    "-Dexeris.flow.persistenceEnabled=true");
        }
        ProjectTree h2 = single(ProjectTopology.BACKEND_ONLY, DatabaseType.H2, false, null);
        assertThat(text(h2, "README.md")).doesNotContain("persistenceEnabled");
    }

    @Test
    @DisplayName("without the option no file, line or README text is about the example saga")
    void withoutTheOption() {
        for (ProjectTree tree : List.of(single(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, false, null),
                single(ProjectTopology.E2E, DatabaseType.POSTGRESQL, false, null),
                workspace(false, null, "catalog", "order-svc"))) {
            assertThat(tree.paths()).noneMatch(path -> path.contains("durable") || path.contains("Fulfilment"));
            assertThat(text(tree, "README.md") + (tree.find("catalog/README.md").isPresent()
                    ? text(tree, "catalog/README.md") : "")).doesNotContain("durable", "saga that outlives");
            String pom = tree.paths().contains("catalog/pom.xml") ? "catalog/pom.xml"
                    : tree.paths().contains("backend/pom.xml") ? "backend/pom.xml" : "pom.xml";
            assertThat(text(tree, pom)).contains(".Application</exeris.mainClass>");
        }
    }

    @Test
    @DisplayName("the plain sources, POM and compose file are the same with the option, but for the entity, the main class and the new files")
    void everythingElseIsTheSame() {
        ProjectTree plain = single(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, false, "Order");
        ProjectTree durable = single(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, true, null);
        List<String> added = durable.paths().stream().filter(path -> !plain.paths().contains(path)).toList();
        assertThat(added).containsExactlyInAnyOrder(SOURCES + "OrderFulfilment.java",
                SOURCES + "OrderServiceApplication.java", "durable-demo.sh");
        for (String path : plain.paths()) {
            if (path.equals("pom.xml") || path.equals("README.md") || path.endsWith("domain/Order.java")) {
                continue;
            }
            assertThat(text(durable, path)).as(path).isEqualTo(text(plain, path));
        }
        String pom = text(durable, "pom.xml");
        assertThat(pom).contains("<id>seed-metadata</id>", "<name>exeris.codegen.skip</name>",
                "<maven.compiler.failOnError>false</maven.compiler.failOnError>");
        assertThat(text(plain, "pom.xml")).doesNotContain("seed-metadata", "failOnError");
        assertThat(pom.replaceAll("(?s)\n\n    <profiles>.*</profiles>", ""))
                .isEqualTo(text(plain, "pom.xml").replace(".Application</exeris", ".OrderServiceApplication</exeris"));
    }

    @Test
    @DisplayName("the Kafka section tells a durable project to extend its own Components, and a plain one is unchanged")
    void kafkaSection() {
        ProjectTree kafka = ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "order-service", null,
                null, ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null, NONE, NONE, null, false,
                Broker.KAFKA, true), VERSIONS, IMAGES);
        assertThat(text(kafka, "README.md")).contains("is also written with `--durable-saga`",
                "`OrderServiceApplication` is the subclass of");
        ProjectTree plain = ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "order-service", null,
                null, ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null, NONE, NONE, null, false,
                Broker.KAFKA), VERSIONS, IMAGES);
        assertThat(text(plain, "README.md")).doesNotContain("durable-saga");
    }

    @Test
    @DisplayName("the output is a function of the request: the same request twice gives the same bytes")
    void deterministic() {
        ProjectTree first = single(ProjectTopology.E2E, DatabaseType.POSTGRESQL, true, null);
        ProjectTree second = single(ProjectTopology.E2E, DatabaseType.POSTGRESQL, true, null);
        assertThat(first.paths()).isEqualTo(second.paths());
        for (String path : first.paths()) {
            assertThat(text(first, path)).as(path).isEqualTo(text(second, path));
        }
    }

    @ParameterizedTest(name = "{0} gives {1}")
    @CsvSource({"demo, DemoApplication", "order-svc, OrderSvcApplication", "a1-b2-c, A1B2CApplication",
        "x, XApplication", "order-2, Order2Application"})
    @DisplayName("the application class is the artifactId's runs in Pascal case followed by Application")
    void applicationClassName(String artifactId, String expected) {
        assertThat(ProjectScaffoldRequest.applicationClassName(artifactId)).isEqualTo(expected);
    }

    @Test
    @DisplayName("the entity of the example is Order unless named, and the older constructors write no example")
    void defaultsAndOlderConstructors() {
        assertThat(new ProjectScaffoldRequest("com.example", "shop", null, null, ProjectTopology.BACKEND_ONLY,
                DatabaseType.POSTGRESQL, null, NONE, NONE, null, false, Broker.NONE, true).entityName())
                .isEqualTo("Order");
        assertThat(new ProjectScaffoldRequest("com.example", "shop", null, null, ProjectTopology.BACKEND_ONLY,
                DatabaseType.POSTGRESQL, "Parcel", NONE, NONE, null, false, Broker.NONE, true).entityName())
                .isEqualTo("Parcel");
        ProjectScaffoldRequest seven = new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null);
        ProjectScaffoldRequest eleven = new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null, NONE, NONE, null, false);
        ProjectScaffoldRequest twelve = new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null, NONE, NONE, null, false, Broker.NONE);
        assertThat(List.of(seven, eleven, twelve)).allSatisfy(request -> {
            assertThat(request.durableSaga()).isFalse();
            assertThat(request.entityName()).isEqualTo("Item");
        });
        assertThat(new ServiceAddition("b", null, null, null, NONE, false, false).durableSaga()).isFalse();
        assertThat(new ServiceAddition("b", null, null, null, NONE, false, false, true).entityName())
                .isEqualTo("Order");
    }

    @Test
    @DisplayName("the example needs PostgreSQL, in every topology")
    void refusesH2() {
        for (ProjectTopology topology : ProjectTopology.values()) {
            List<String> services = topology == ProjectTopology.WORKSPACE ? List.of("a") : NONE;
            assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null, topology,
                    DatabaseType.H2, null, services, NONE, null, false, Broker.NONE, true))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("--durable-saga with --database=h2");
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"Action", "Saga", "SagaStep", "Long", "Status", "Override", "System", "List", "ArrayList",
        "Set", "FlowEngine", "FlowContext", "FlowOutcome", "HttpRouter", "KernelProviders", "TransactionalExecutor",
        "Application", "RuntimeComponents", "Components", "UUID", "Field", "ExerisDomain", "String"})
    @DisplayName("an entity named like a type the example's sources use is refused with the option, and the "
            + "names the plain entity does not use are accepted without it")
    void refusesNamesTheSourcesUse(String entity) {
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, entity, NONE, NONE, null, false, Broker.NONE,
                true)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(entity);
        if (!ProjectScaffoldRequest.RESERVED_ENTITY_NAMES.contains(entity)) {
            assertThat(new ProjectScaffoldRequest("com.example", "shop", null, null, ProjectTopology.BACKEND_ONLY,
                    DatabaseType.POSTGRESQL, entity, NONE, NONE, null, false).entityName()).isEqualTo(entity);
        }
    }

    @Test
    @DisplayName("an entity named like a service's application class is refused with the option, naming the service")
    void refusesTheApplicationClassName() {
        List<String> services = List.of("orders", "catalog");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "order-svc", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, "OrderSvcApplication", NONE, NONE, null, false,
                Broker.NONE, true)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("service order-svc: OrderSvcApplication");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null,
                ProjectTopology.WORKSPACE, DatabaseType.POSTGRESQL, "CatalogApplication", services,
                NONE, null, false, Broker.NONE, true)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("service catalog: CatalogApplication");
        assertThatThrownBy(() -> new ServiceAddition("catalog", null, null, "CatalogApplication", NONE, false, false,
                true)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("service catalog");
        assertThat(new ProjectScaffoldRequest("com.example", "shop", null, null, ProjectTopology.BACKEND_ONLY,
                DatabaseType.POSTGRESQL, "OrderSvcApplication", NONE, NONE, null, false).entityName())
                .isEqualTo("OrderSvcApplication");
    }
}
