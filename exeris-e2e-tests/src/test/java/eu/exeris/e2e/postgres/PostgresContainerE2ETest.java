package eu.exeris.e2e.postgres;

import eu.exeris.e2e.containers.ContainersTarget;
import eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The image the emitted support class starts by default, started the way it starts it: pinned by
 * digest, as a substitute for {@code postgres}, signing in with the container's login. The login is
 * a superuser, which the support class needs to create the role and database of its run.
 *
 * <p>Runs in the {@code e2e-containers} profile, which needs a reachable Docker.
 */
@Tag("e2e")
@Tag("containers")
@DisplayName("The pinned PostgreSQL image starts under Testcontainers, and its login can create roles and databases")
class PostgresContainerE2ETest {

    @BeforeAll
    static void requireDocker() {
        ContainersTarget.require();
    }

    @Test
    @DisplayName("the container's login is a superuser that creates a NOBYPASSRLS role and a database it owns")
    void theLoginCreatesTheRunsRoleAndDatabase() throws SQLException {
        DockerImageName image = DockerImageName.parse(KernelIntegrationSupportGenerator.POSTGRES_IMAGE)
                .asCompatibleSubstituteFor("postgres");
        try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
            container.start();

            try (Connection admin = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
                    container.getPassword());
                 Statement statement = admin.createStatement()) {
                statement.execute("CREATE ROLE exeris_it_probe LOGIN NOSUPERUSER NOBYPASSRLS NOCREATEDB"
                        + " NOCREATEROLE PASSWORD 'probe'");
                statement.execute("CREATE DATABASE exeris_it_probe OWNER exeris_it_probe");
                try (ResultSet role = statement.executeQuery(
                        "SELECT rolsuper, rolbypassrls FROM pg_roles WHERE rolname = 'exeris_it_probe'")) {
                    assertThat(role.next()).isTrue();
                    assertThat(role.getBoolean(1)).isFalse();
                    assertThat(role.getBoolean(2)).isFalse();
                }
                try (ResultSet login = statement.executeQuery(
                        "SELECT rolsuper FROM pg_roles WHERE rolname = current_user")) {
                    assertThat(login.next()).isTrue();
                    assertThat(login.getBoolean(1)).as("the container's login is a superuser").isTrue();
                }
            }
        }
    }
}
