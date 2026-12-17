package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.engine.Workspace.WorkspaceService;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ScaffoldFile;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Renders the files of a workspace from its {@link Workspace}: the root's, one service's, and the
 * frontend's. The files the initializr may rewrite when it adds a service are the
 * {@linkplain #shared(Workspace) shared} ones, and each is a function of the workspace alone.
 */
final class WorkspaceFiles {

    private static final String ARTIFACT_ID = "artifactId";
    private static final String NAME_XML = "nameXml";
    private static final String TOOLING_VERSION = "toolingVersion";
    private static final String PEERS = "peers";
    private static final String DOCKERFILE = "Dockerfile";
    private static final String DOCKERIGNORE = ".dockerignore";
    private static final String FRONTEND = "frontend/";

    private WorkspaceFiles() {
    }

    /**
     * The shared files and their text, in the order they are written: the root POM, and for
     * PostgreSQL the compose file and the database script.
     */
    static Map<String, String> shared(Workspace workspace) {
        Map<String, String> files = new LinkedHashMap<>();
        files.put(Workspace.POM, rootPom(workspace));
        if (workspace.postgresql()) {
            files.put(Workspace.COMPOSE, ComposeFiles.compose(workspace.artifactId(), workspace.composeServices(),
                    workspace.frontendSpec(), workspace.images(), workspace.kafka()));
            files.put(Workspace.DATABASES, ComposeFiles.databases(workspace.composeServices()));
        }
        return files;
    }

    /** The files of the root that no later run rewrites. */
    static List<ScaffoldFile> root(Workspace workspace) {
        Map<String, Object> context = new HashMap<>();
        context.put(NAME_XML, Names.xml(workspace.name()));
        context.put(TOOLING_VERSION, workspace.versions().tooling());
        context.put("postgresql", workspace.postgresql());
        context.put("kafka", workspace.kafka() != null);
        return List.of(
                ScaffoldFile.text(".gitignore", Templates.render("gitignore", Map.of())),
                ScaffoldFile.text(".gitattributes", Templates.render("gitattributes/workspace", Map.of())),
                ScaffoldFile.text("README.md", Templates.render("readme/workspace.md", context)),
                ScaffoldFile.script("first-build.sh", Templates.render("backend/first-build.sh", Map.of())));
    }

    /**
     * The files of one service: its POM, README and entity, and for PostgreSQL its Dockerfile. With the
     * example saga the entity is the one that declares it, and the service also has the two classes
     * that carry its steps and the script that demonstrates it.
     */
    static List<ScaffoldFile> service(Workspace workspace, WorkspaceService service, String name,
                                      String entityName, boolean integrationTests, boolean durableSaga) {
        String directory = service.artifactId() + "/";
        DatabaseType database = workspace.database();
        Map<String, Object> context = new HashMap<>();
        context.put("groupId", workspace.groupId());
        context.put("rootArtifactId", workspace.artifactId());
        context.put(ARTIFACT_ID, service.artifactId());
        context.put(NAME_XML, Names.xml(name));
        context.put("packageName", service.packageName());
        context.put("entityName", entityName);
        context.put("entityModule", Names.plural(Names.kebab(entityName)));
        context.put(TOOLING_VERSION, workspace.versions().tooling());
        context.put("driverGroupId", database.driverGroupId());
        context.put("driverArtifactId", database.driverArtifactId());
        context.put("databaseLabel", database == DatabaseType.H2 ? "H2" : "PostgreSQL");
        context.put("databaseName", service.database());
        context.put("jdbcUrl", database.jdbcUrl(service.database()));
        context.put("httpPort", service.port());
        context.put("postgresql", workspace.postgresql());
        context.put("integrationTests", integrationTests);
        context.put("integrationTestsH2", integrationTests && database == DatabaseType.POSTGRESQL);
        context.put("frontend", service.frontend());
        KafkaSpec kafka = workspace.kafka();
        String consumerFile = directory + KafkaSpec.CONSUMER_PROPERTIES;
        context.put("kafka", kafka != null);
        String applicationClass = DurableSaga.applicationClass(durableSaga, service.artifactId());
        context.put("applicationClass", applicationClass);
        context.put("durableSaga", durableSaga);
        context.put("durableSection", durableSaga ? DurableSaga.section(service.packageName(), service.artifactId(),
                entityName, directory + DurableSaga.SCRIPT, service.frontend()) : "");
        context.put("eventsSection", kafka == null ? "" : Templates.render("readme/kafka.md", Map.of(
                "scope", "workspace", ARTIFACT_ID, service.artifactId(), "topicPrefix", kafka.topicPrefix(),
                "pomFile", directory + "pom.xml", "treeFile", consumerFile, "hostFile", consumerFile,
                "durable", durableSaga, "applicationClass", applicationClass)));
        context.put("hasPeers", !service.consumes().isEmpty());
        context.put("peerPlugin", peerPlugin(service.consumes()));
        context.put(PEERS, peerRows(workspace, service));

        String domain = "src/main/java/" + service.packageName().replace('.', '/') + "/domain/";
        List<ScaffoldFile> files = new ArrayList<>();
        files.add(ScaffoldFile.text(directory + "pom.xml", Templates.render("workspace/service-pom.xml", context)));
        files.add(ScaffoldFile.text(directory + "README.md", Templates.render("readme/workspace-service.md", context)));
        if (durableSaga) {
            files.addAll(DurableSaga.sources(directory + "src/main/java/" + service.packageName().replace('.', '/')
                    + "/", service.packageName(), service.artifactId(), entityName));
            files.add(DurableSaga.demoScript(directory + DurableSaga.SCRIPT, service.artifactId(), entityName,
                    service.port()));
        } else {
            files.add(ScaffoldFile.text(directory + domain + entityName + ".java",
                    Templates.render("backend/Entity.java", context)));
        }
        if (workspace.postgresql()) {
            ServiceSpec spec = Workspace.spec(service);
            files.add(ScaffoldFile.text(directory + DOCKERFILE,
                    ComposeFiles.backendDockerfile(spec, workspace.images())));
            files.add(ScaffoldFile.text(directory + DOCKERIGNORE, ComposeFiles.backendDockerignore(spec)));
            if (workspace.kafka() != null) {
                files.add(ScaffoldFile.text(directory + KafkaSpec.CONSUMER_PROPERTIES,
                        ComposeFiles.kafkaConsumerProperties(spec)));
            }
        }
        return files;
    }

    /**
     * The files of {@code frontend/} for the service that carries it: the npm project that runs the
     * TypeScript generator on the service's metadata, the peers' contract directories when the
     * service consumes any, and for PostgreSQL the image that serves the application.
     */
    static List<ScaffoldFile> frontend(Workspace workspace, WorkspaceService service) {
        Map<String, Object> context = new HashMap<>();
        context.put("npmName", Names.npmName(workspace.artifactId()));
        context.put(TOOLING_VERSION, workspace.versions().tooling());
        context.put("metadataService", service.artifactId());
        List<ScaffoldFile> files = new ArrayList<>();
        files.add(ScaffoldFile.text(FRONTEND + "package.json", Templates.render("frontend/package.json", context)));
        if (!service.consumes().isEmpty()) {
            files.add(ScaffoldFile.text(FRONTEND + "exeris-codegen.json", codegenConfig(service.consumes())));
        }
        if (workspace.postgresql()) {
            ServiceSpec spec = Workspace.spec(service);
            files.add(ScaffoldFile.text(FRONTEND + DOCKERFILE, ComposeFiles.frontendDockerfile(workspace.images())));
            files.add(ScaffoldFile.text(FRONTEND + "nginx.conf", ComposeFiles.nginxConf(spec)));
            files.add(ScaffoldFile.text(FRONTEND + DOCKERIGNORE, ComposeFiles.frontendDockerignore()));
        }
        return files;
    }

    private static String rootPom(Workspace workspace) {
        DatabaseType database = workspace.database();
        StringBuilder modules = new StringBuilder();
        for (WorkspaceService service : workspace.services()) {
            modules.append(module(service.artifactId()));
        }
        Map<String, Object> context = new HashMap<>();
        context.put(TOOLING_VERSION, workspace.versions().tooling());
        context.put("groupId", workspace.groupId());
        context.put(ARTIFACT_ID, workspace.artifactId());
        context.put(NAME_XML, Names.xml(workspace.name()));
        context.put("modules", modules.toString());
        context.put("driverGroupId", database.driverGroupId());
        context.put("driverArtifactId", database.driverArtifactId());
        context.put("driverVersion",
                database == DatabaseType.H2 ? workspace.versions().h2() : workspace.versions().postgresql());
        context.put("junitVersion", workspace.versions().junit());
        context.put("assertjVersion", workspace.versions().assertj());
        return Templates.render("workspace/pom.xml", context);
    }

    /** The {@code <module>} line of a service, as it stands in the root POM. */
    static String module(String artifactId) {
        return Templates.render("workspace/module.xml", Map.of("service", artifactId));
    }

    /** The plugin block that declares the peers, in name order; empty for no peers. */
    private static String peerPlugin(List<String> consumes) {
        if (consumes.isEmpty()) {
            return "";
        }
        StringBuilder peers = new StringBuilder();
        StringBuilder dependencies = new StringBuilder();
        for (String peer : new TreeSet<>(consumes)) {
            peers.append(Templates.render("workspace/peer.xml", Map.of("peer", peer)));
            dependencies.append(Templates.render("workspace/peer-dependency.xml", Map.of("peer", peer)));
        }
        return Templates.render("workspace/peer-plugin.xml",
                Map.of(PEERS, peers.toString(), "dependencies", dependencies.toString()));
    }

    private static String peerRows(Workspace workspace, WorkspaceService service) {
        StringBuilder rows = new StringBuilder();
        for (String peer : new TreeSet<>(service.consumes())) {
            rows.append(Templates.render("readme/workspace-peer.md",
                    Map.of("peer", peer, "port", workspace.service(peer).port())));
        }
        return rows.toString();
    }

    private static String codegenConfig(List<String> consumes) {
        List<Object> peers = new ArrayList<>();
        for (String peer : new TreeSet<>(consumes)) {
            peers.add(Map.of("name", peer, "path", "../" + peer + "/target/classes"));
        }
        return Json.write(Map.of(PEERS, peers));
    }
}
