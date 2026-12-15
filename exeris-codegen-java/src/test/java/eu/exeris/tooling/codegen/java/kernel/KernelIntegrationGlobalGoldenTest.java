package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.ActionMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.sdk.sourcemodel.ast.RelationshipMetadata;
import eu.exeris.sdk.sourcemodel.ast.RouteAccess;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The files under {@code golden/integration-global} are the integration-test tree of a build whose
 * entities are all {@code GLOBAL}, byte for byte (ADR-058 Amendment 2).
 */
@DisplayName("Generated integration tests of a GLOBAL build: the tree is fixed byte for byte")
class KernelIntegrationGlobalGoldenTest {

    private static final String BASE = "com.shop";
    private static final String DOMAIN = "com.shop.domain";

    private static final DomainMetadata AUTHOR = DomainMetadata.builder("Author", DOMAIN).path("/authors")
            .fields(List.of(FieldMetadata.builder("name", "String").required(true).build())).build();
    private static final DomainMetadata BOOK = DomainMetadata.builder("Book", DOMAIN).path("/books")
            .fields(List.of(FieldMetadata.builder("title", "String").required(true).minLength(2).maxLength(40).build(),
                    FieldMetadata.builder("authorId", "UUID").required(true).build()))
            .relationships(List.of(RelationshipMetadata.builder("authorId", "Author")
                    .type(RelationshipMetadata.RelationType.MANY_TO_ONE).build()))
            .build();
    private static final DomainMetadata NOTE = DomainMetadata.builder("Note", DOMAIN).path("/notes")
            .permissions(List.of("note:read", "note:write"))
            .fields(List.of(FieldMetadata.builder("body", "String").build()))
            .actions(List.of(ActionMetadata.builder("archive").permissions(List.of("note:archive")).build()))
            .build();
    private static final DomainMetadata DRAFT = DomainMetadata.builder("Draft", DOMAIN).path("/drafts")
            .routeAccess(RouteAccess.AUTHENTICATED).build();
    private static final DomainMetadata NOTICE = DomainMetadata.builder("Notice", DOMAIN).path("/notices")
            .routeAccess(RouteAccess.PUBLIC).build();
    private static final DomainMetadata LEDGER = DomainMetadata.builder("Ledger", DOMAIN).path("/ledgers")
            .versioned(true)
            .fields(List.of(FieldMetadata.builder("name", "String").build(),
                    FieldMetadata.builder("version", "Integer").build())).build();

    private static final List<DomainMetadata> PLAIN = List.of(AUTHOR, BOOK, LEDGER);
    private static final List<DomainMetadata> SECURED = List.of(AUTHOR, BOOK, NOTE, DRAFT, NOTICE, LEDGER);

    @Test
    @DisplayName("the support classes of a build with no identity demand are the ones the H2 channel always wrote")
    void supportWithoutSecurity() {
        List<GeneratedFile> files = new KernelIntegrationSupportGenerator().generateAll(PLAIN, BASE);

        assertThat(files).extracting(GeneratedFile::className)
                .containsExactly("ApplicationUnderTest", "IntegrationHttp");
        assertThat(files.get(0).content()).isEqualTo(golden("plain-ApplicationUnderTest"));
        assertThat(files.get(1).content()).isEqualTo(golden("plain-IntegrationHttp"));
    }

    @Test
    @DisplayName("the support classes of a build whose routes demand an identity are the ones the H2 channel always wrote")
    void supportWithSecurity() {
        List<GeneratedFile> files = new KernelIntegrationSupportGenerator().generateAll(SECURED, BASE);

        assertThat(files).extracting(GeneratedFile::className)
                .containsExactly("ApplicationUnderTest", "IntegrationHttp", "IntegrationTokens");
        assertThat(files.get(0).content()).isEqualTo(golden("secured-ApplicationUnderTest"));
        assertThat(files.get(1).content()).isEqualTo(golden("secured-IntegrationHttp"));
        assertThat(files.get(2).content()).isEqualTo(golden("secured-IntegrationTokens"));
    }

    @Test
    @DisplayName("the CRUD and route-policy tests are the ones the H2 channel always wrote")
    void tests() {
        for (DomainMetadata entity : SECURED) {
            assertThat(new KernelCrudIntegrationTestGenerator().generate(entity, BASE, SECURED).content())
                    .as(entity.entityName()).isEqualTo(golden("crud-" + entity.entityName() + "CrudIT"));
        }
        assertThat(new KernelRoutePolicyIntegrationTestGenerator().generate(SECURED, BASE).content())
                .isEqualTo(golden("routepolicy-GeneratedRoutePolicyIT"));
        assertThat(new KernelTenantIsolationIntegrationTestGenerator().generate(AUTHOR, BASE, SECURED)).isNull();
        assertThat(new KernelRowLevelSecurityIntegrationTestGenerator().generate(SECURED, BASE)).isNull();
    }

    private static String golden(String name) {
        try (InputStream in = KernelIntegrationGlobalGoldenTest.class
                .getResourceAsStream("/golden/integration-global/" + name + ".golden")) {
            assertThat(in).as("golden file %s", name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
