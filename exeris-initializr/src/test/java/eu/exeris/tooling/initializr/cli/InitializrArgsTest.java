package eu.exeris.tooling.initializr.cli;

import eu.exeris.tooling.initializr.model.Broker;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InitializrArgsTest {

    @Test
    @DisplayName("with no argument, writes a backend-only PostgreSQL project com.example:demo into ./demo")
    void defaults() {
        InitializrArgs args = InitializrArgs.parse(new String[0]);
        assertThat(args.action()).isEqualTo(InitializrArgs.Action.GENERATE);
        assertThat(args.request().topology()).isEqualTo(ProjectTopology.BACKEND_ONLY);
        assertThat(args.request().database()).isEqualTo(DatabaseType.POSTGRESQL);
        assertThat(args.request().groupId()).isEqualTo("com.example");
        assertThat(args.request().artifactId()).isEqualTo("demo");
        assertThat(args.request().packageName()).isEqualTo("com.example.demo");
        assertThat(args.outputDir()).isEqualTo(Path.of("demo"));
        assertThat(args.zip()).isNull();
        assertThat(args.force()).isFalse();
    }

    @Test
    @DisplayName("reads every value switch and flag")
    void everySwitch() {
        InitializrArgs args = InitializrArgs.parse(new String[] {
            "--topology=e2e", "--group-id=org.acme", "--artifact-id=shop", "--package=org.acme.shop.app",
            "--name=The Shop", "--database=h2", "--entity=Order", "--output-dir=out/shop", "--integration-tests",
            "--force"});
        assertThat(args.request().topology()).isEqualTo(ProjectTopology.E2E);
        assertThat(args.request().groupId()).isEqualTo("org.acme");
        assertThat(args.request().artifactId()).isEqualTo("shop");
        assertThat(args.request().packageName()).isEqualTo("org.acme.shop.app");
        assertThat(args.request().name()).isEqualTo("The Shop");
        assertThat(args.request().database()).isEqualTo(DatabaseType.H2);
        assertThat(args.request().entityName()).isEqualTo("Order");
        assertThat(args.outputDir()).isEqualTo(Path.of("out/shop"));
        assertThat(args.request().integrationTests()).isTrue();
        assertThat(args.force()).isTrue();
    }

    @Test
    @DisplayName("--integration-tests is off unless given, and takes no value")
    void integrationTestsFlag() {
        assertThat(InitializrArgs.parse(new String[0]).request().integrationTests()).isFalse();
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {"--integration-tests=true"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--integration-tests takes no value");
    }

    @Test
    @DisplayName("--zip writes an archive instead of a directory")
    void zip() {
        InitializrArgs args = InitializrArgs.parse(new String[] {"--zip=demo.zip"});
        assertThat(args.zip()).isEqualTo(Path.of("demo.zip"));
        assertThat(args.outputDir()).isNull();
    }

    @Test
    @DisplayName("--help and --version take precedence over generation, --help first")
    void helpAndVersion() {
        assertThat(InitializrArgs.parse(new String[] {"--version"}).action()).isEqualTo(InitializrArgs.Action.VERSION);
        assertThat(InitializrArgs.parse(new String[] {"--version", "--help"}).action())
                .isEqualTo(InitializrArgs.Action.HELP);
        assertThat(InitializrArgs.parse(new String[] {"--artifact-id=x", "--help"}).request()).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "--capabilities=audit-trail          | Unknown switch: --capabilities",
        "-h                                  | Unexpected argument: -h",
        "demo                                | Unexpected argument: demo",
        "--artifact-id                       | --artifact-id takes a value",
        "--artifact-id=                      | --artifact-id takes a value",
        "--force=true                        | --force takes no value",
        "--topology=E2E                      | --topology is one of backend-only, e2e, workspace: E2E",
        "--topology=frontend-only            | --topology is one of backend-only, e2e, workspace: frontend-only",
        "--database=mysql                    | --database is one of postgresql, h2: mysql",
        "--entity=item                       | entity must be",
        "--package=com.example.class         | package is not a Java package name",
        "--group-id=com example              | groupId may hold only",
        "--artifact-id=.                     | artifactId must hold more than dots",
        "--artifact-id=..                    | artifactId must hold more than dots",
        "--artifact-id=a/b                   | artifactId may hold only",
        "--artifact-id=..\\x                  | artifactId may hold only"
    })
    @DisplayName("refuses an argument it cannot use, naming it")
    void refuses(String arg, String message) {
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {arg}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);
    }

    @Test
    @DisplayName("refuses a switch given twice, and --output-dir with --zip")
    void refusesCombinations() {
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {"--force", "--force"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("more than once");
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {"--output-dir=a", "--zip=b.zip"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("alternatives");
    }

    @Test
    @DisplayName("--topology=workspace reads --services and --frontend, and defaults the root to ./demo")
    void workspace() {
        InitializrArgs args = InitializrArgs.parse(new String[] {"--topology=workspace", "--services=a,order-svc",
            "--frontend=a", "--artifact-id=suite", "--entity=Order"});
        assertThat(args.addTo()).isNull();
        assertThat(args.addition()).isNull();
        assertThat(args.request().topology()).isEqualTo(ProjectTopology.WORKSPACE);
        assertThat(args.request().services()).containsExactly("a", "order-svc");
        assertThat(args.request().frontendService()).isEqualTo("a");
        assertThat(args.outputDir()).isEqualTo(Path.of("suite"));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "--topology=workspace                                   | at least one service",
        "--topology=workspace --services=a,,b                   | none empty",
        "--topology=workspace --services=a,a                    | same artifactId 'a'",
        "--topology=workspace --services=Shop                   | must match",
        "--topology=workspace --services=kafka                  | must not be one of",
        "--topology=workspace --services=a --package=x.y        | package is not accepted",
        "--topology=workspace --services=a --frontend=b         | not one of the services",
        "--topology=workspace --services=a --consumes=a         | no service to consume",
        "--services=a                                           | belong to a workspace",
        "--topology=e2e --frontend=a                            | belong to a workspace",
        "--consumes=a                                           | belong to a workspace",
        "--add-to=ws                                            | needs --artifact-id",
        "--add-to=ws --artifact-id=b --topology=workspace       | --topology is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --group-id=x.y             | --group-id is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --database=h2              | --database is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --broker=kafka             | --broker is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --services=c               | --services is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --output-dir=out           | --output-dir is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --zip=out.zip              | --zip is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --force                    | --force is not accepted with --add-to",
        "--add-to=ws --artifact-id=b --frontend=c               | names the service being added",
        "--add-to=ws --artifact-id=B                            | must match",
        "--add-to=ws --artifact-id=b --consumes=a,,c            | none empty",
        "--add-to=ws --artifact-id=b --consumes=a,a             | consumed once",
        "--add-to=ws --artifact-id=b --entity=item              | entity must be"
    })
    @DisplayName("refuses a workspace request or a run of --add-to that breaks a rule, naming it")
    void refusesWorkspaceOrAddition(String arguments, String message) {
        assertRefused(arguments, message);
    }

    @Test
    @DisplayName("--add-to reads the service, its peers and its frontend, and no request")
    void addTo() {
        InitializrArgs args = InitializrArgs.parse(new String[] {"--add-to=ws", "--artifact-id=storefront",
            "--consumes=catalog,orders", "--frontend=storefront", "--package=org.acme.store", "--name=Store",
            "--entity=Basket", "--integration-tests"});
        assertThat(args.request()).isNull();
        assertThat(args.addTo()).isEqualTo(Path.of("ws"));
        assertThat(args.outputDir()).isNull();
        assertThat(args.addition().artifactId()).isEqualTo("storefront");
        assertThat(args.addition().consumes()).containsExactly("catalog", "orders");
        assertThat(args.addition().frontend()).isTrue();
        assertThat(args.addition().packageName()).isEqualTo("org.acme.store");
        assertThat(args.addition().name()).isEqualTo("Store");
        assertThat(args.addition().entityName()).isEqualTo("Basket");
        assertThat(args.addition().integrationTests()).isTrue();
        assertThat(InitializrArgs.parse(new String[] {"--add-to=ws", "--artifact-id=b"}).addition().frontend())
                .isFalse();
    }

    @Test
    @DisplayName("--broker names the broker, defaults to none, and refuses a value that names none")
    void broker() {
        assertThat(InitializrArgs.parse(new String[0]).request().broker()).isEqualTo(Broker.NONE);
        assertThat(InitializrArgs.parse(new String[] {"--broker=none"}).request().broker()).isEqualTo(Broker.NONE);
        assertThat(InitializrArgs.parse(new String[] {"--broker=kafka"}).request().broker())
                .isEqualTo(Broker.KAFKA);
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {"--broker=rabbit"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--broker is one of kafka, none");
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {"--broker"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--broker takes a value");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "--broker=kafka --database=h2                       | a PostgreSQL project",
        "--broker=kafka --integration-tests                 | --integration-tests",
        "--broker=kafka --artifact-id=kafka                 | the broker's service",
        "--broker=kafka --topology=e2e --database=h2        | a PostgreSQL project"
    })
    @DisplayName("refuses a broker that makes no sense with another option, naming both")
    void refusesBroker(String arguments, String message) {
        assertRefused(arguments, message);
    }

    private static void assertRefused(String arguments, String message) {
        String[] args = arguments.split(" +");
        assertThatThrownBy(() -> InitializrArgs.parse(args))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);
    }

    @Test
    @DisplayName("--durable-saga is a flag, off by default, and the entity then defaults to Order")
    void durableSaga() {
        assertThat(InitializrArgs.parse(new String[0]).request().durableSaga()).isFalse();
        assertThat(InitializrArgs.parse(new String[0]).request().entityName()).isEqualTo("Item");
        assertThat(InitializrArgs.parse(new String[] {"--durable-saga"}).request().durableSaga()).isTrue();
        assertThat(InitializrArgs.parse(new String[] {"--durable-saga"}).request().entityName()).isEqualTo("Order");
        assertThat(InitializrArgs.parse(new String[] {"--durable-saga", "--entity=Parcel"}).request().entityName())
                .isEqualTo("Parcel");
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {"--durable-saga=yes"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--durable-saga takes no value");
        assertThatThrownBy(() -> InitializrArgs.parse(new String[] {"--durable-saga", "--durable-saga"}))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("given more than once");
    }

    @Test
    @DisplayName("--durable-saga is accepted with --add-to, and names the added service's entity")
    void durableSagaAdd() {
        InitializrArgs args = InitializrArgs.parse(new String[] {"--add-to=ws", "--artifact-id=b", "--durable-saga"});
        assertThat(args.addition().durableSaga()).isTrue();
        assertThat(args.addition().entityName()).isEqualTo("Order");
        assertThat(InitializrArgs.parse(new String[] {"--add-to=ws", "--artifact-id=b"}).addition().durableSaga())
                .isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        "--durable-saga --database=h2                       | --durable-saga with --database=h2",
        "--durable-saga --topology=e2e --database=h2        | --durable-saga with --database=h2",
        "--durable-saga --entity=Status                     | a name the example saga uses",
        "--durable-saga --entity=Saga                       | a name the example saga uses",
        "--durable-saga --entity=DemoApplication            | the application class",
        "--durable-saga --artifact-id=order-svc --entity=OrderSvcApplication | the application class",
        "--durable-saga --topology=workspace --services=a,order --entity=OrderApplication | the service order"
    })
    @DisplayName("refuses the example saga on H2 and an entity named like a type the example uses")
    void refusesDurableSaga(String arguments, String message) {
        assertRefused(arguments, message);
    }
}
