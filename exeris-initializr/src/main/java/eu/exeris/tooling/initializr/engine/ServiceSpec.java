package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;

/**
 * One backend service of a project: the name its compose service, directory and database derive
 * from, the directory its Maven project is written under, and the HTTP port it serves.
 *
 * <p>The compose file, the database script, the Dockerfiles and the migration services are written
 * for a list of these, so a project of several services is the same templates over a longer list.
 *
 * @param artifactId the service's Maven artifactId, which is also its compose service
 * @param directory  the directory of its Maven project relative to the project root, with no
 *                   trailing slash, or empty when the project root is the Maven project
 * @param port       the port its HTTP server listens on, inside the container and on the host
 */
record ServiceSpec(String artifactId, String directory, int port) {

    /** The database and role name of the service. */
    String database() {
        return ProjectScaffoldRequest.databaseName(artifactId);
    }

    /** The service's directory as a path prefix: empty, or ending in a slash. */
    String prefix() {
        return directory.isEmpty() ? "" : directory + "/";
    }

    /** The docker build context of the service, relative to the compose file. */
    String buildContext() {
        return directory.isEmpty() ? "." : "./" + directory;
    }
}
