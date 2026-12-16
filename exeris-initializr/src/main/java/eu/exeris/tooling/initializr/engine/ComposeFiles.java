package eu.exeris.tooling.initializr.engine;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Renders the files that run a project on PostgreSQL in containers: the compose file, the script
 * that makes each service's database and role, and the Dockerfiles.
 *
 * <p>Each file is rendered for a list of services, in the order given, so the output is a function
 * of the list. A one-service project is a list of one.
 */
final class ComposeFiles {

    private static final Pattern NOT_PROJECT_CHAR = Pattern.compile("[^a-z0-9_-]+");

    private ComposeFiles() {
    }

    /** The compose file of a project with no broker. */
    static String compose(String projectName, List<ServiceSpec> services, ServiceSpec frontend, Images images) {
        return compose(projectName, services, frontend, images, null);
    }

    /**
     * The compose file: {@code postgres}, {@code db-init}, then {@code migrate-<s>} and
     * {@code <s>} for each service, then {@code frontend} when a service carries one. A project with
     * a broker has {@code kafka} after {@code db-init}, and each service waits for it.
     *
     * @param projectName the project's artifactId, from which the compose project name derives
     * @param services    the services, in the order they are written
     * @param frontend    the service the frontend proxies to, or {@code null} for no frontend
     * @param images      the images the file names
     * @param kafka       the broker, or {@code null} for none
     */
    static String compose(String projectName, List<ServiceSpec> services, ServiceSpec frontend, Images images,
                          KafkaSpec kafka) {
        StringBuilder written = new StringBuilder();
        for (ServiceSpec service : services) {
            written.append(serviceBlock(service, images, kafka));
        }
        String frontendService = frontend == null ? "" : frontendBlock(frontend);
        Map<String, Object> context = new HashMap<>();
        context.put("project", composeProject(projectName));
        context.put("postgresImage", images.postgres());
        context.put("broker", kafka == null ? "" : Templates.render("compose/kafka.yml",
                Map.of("kafkaImage", kafka.image())));
        context.put("services", written.toString());
        context.put("frontend", frontendService);
        context.put("brokerVolume", kafka == null ? "" : Templates.render("compose/kafka-volume.yml", Map.of()));
        return Templates.render("compose/docker-compose.yml", context);
    }

    /**
     * The compose services of one backend: {@code migrate-<s>} and {@code <s>}, as they stand in the
     * file. With a broker, {@code <s>} waits for {@code kafka} and is configured to consume in the
     * consumer group named after it.
     */
    static String serviceBlock(ServiceSpec service, Images images, KafkaSpec kafka) {
        Map<String, Object> context = serviceContext(service);
        context.put("flywayImage", images.flyway());
        context.put("kafka", kafka != null);
        context.put("kafkaTopicPrefix", kafka == null ? "" : kafka.topicPrefix());
        return Templates.render("compose/service.yml", context);
    }

    /** The consumer properties file of one service, written beside its POM. */
    static String kafkaConsumerProperties(ServiceSpec service) {
        return Templates.render("kafka/consumer.properties", Map.of("service", service.artifactId()));
    }

    /** The compose service {@code frontend}, which proxies to the given service. */
    static String frontendBlock(ServiceSpec target) {
        return Templates.render("compose/frontend.yml", serviceContext(target));
    }

    /** The statements of {@code compose/databases.sql} that make one service's role and database. */
    static String databaseStatements(ServiceSpec service) {
        return Templates.render("compose/database.sql", serviceContext(service));
    }

    /** The script {@code db-init} runs: a role and a database for each service. */
    static String databases(List<ServiceSpec> services) {
        StringBuilder written = new StringBuilder();
        for (ServiceSpec service : services) {
            written.append(databaseStatements(service));
        }
        return Templates.render("compose/databases.sql", Map.of("databases", written.toString()));
    }

    static String backendDockerfile(ServiceSpec service, Images images) {
        Map<String, Object> context = serviceContext(service);
        context.put("javaImage", images.javaRuntime());
        return Templates.render("docker/backend.Dockerfile", context);
    }

    static String backendDockerignore(ServiceSpec service) {
        return Templates.render("docker/backend.dockerignore", serviceContext(service));
    }

    static String frontendDockerfile(Images images) {
        return Templates.render("docker/frontend.Dockerfile",
                Map.of("nodeImage", images.node(), "nginxImage", images.nginx()));
    }

    static String nginxConf(ServiceSpec target) {
        return Templates.render("docker/nginx.conf", serviceContext(target));
    }

    static String frontendDockerignore() {
        return Templates.render("docker/frontend.dockerignore", Map.of());
    }

    /**
     * The name Compose gives the project: lower case, with every run of characters outside
     * {@code [a-z0-9_-]} turned into {@code -}, and starting with a letter or a digit.
     */
    static String composeProject(String artifactId) {
        String name = NOT_PROJECT_CHAR.matcher(artifactId.toLowerCase(Locale.ROOT)).replaceAll("-");
        int start = 0;
        while (start < name.length() && !Character.isLetterOrDigit(name.charAt(start))) {
            start++;
        }
        name = name.substring(start);
        return name.isEmpty() ? "app" : name;
    }

    private static Map<String, Object> serviceContext(ServiceSpec service) {
        Map<String, Object> context = new HashMap<>();
        context.put("service", service.artifactId());
        context.put("database", service.database());
        context.put("directory", service.prefix());
        context.put("buildContext", service.buildContext());
        context.put("port", service.port());
        return context;
    }
}
