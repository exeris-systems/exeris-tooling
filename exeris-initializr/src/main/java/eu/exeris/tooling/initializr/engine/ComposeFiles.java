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

    /**
     * The compose file: {@code postgres}, {@code db-init}, then {@code migrate-<s>} and
     * {@code <s>} for each service, then {@code frontend} when a service carries one.
     *
     * @param projectName the project's artifactId, from which the compose project name derives
     * @param services    the services, in the order they are written
     * @param frontend    the service the frontend proxies to, or {@code null} for no frontend
     * @param images      the images the file names
     */
    static String compose(String projectName, List<ServiceSpec> services, ServiceSpec frontend, Images images) {
        StringBuilder written = new StringBuilder();
        for (ServiceSpec service : services) {
            written.append(serviceBlock(service, images));
        }
        String frontendService = frontend == null ? "" : frontendBlock(frontend);
        Map<String, Object> context = new HashMap<>();
        context.put("project", composeProject(projectName));
        context.put("postgresImage", images.postgres());
        context.put("services", written.toString());
        context.put("frontend", frontendService);
        return Templates.render("compose/docker-compose.yml", context);
    }

    /** The compose services of one backend: {@code migrate-<s>} and {@code <s>}, as they stand in the file. */
    static String serviceBlock(ServiceSpec service, Images images) {
        Map<String, Object> context = serviceContext(service);
        context.put("flywayImage", images.flyway());
        return Templates.render("compose/service.yml", context);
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
