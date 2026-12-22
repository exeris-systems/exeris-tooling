package eu.exeris.tooling.codegen.java.support;

import eu.exeris.sdk.sourcemodel.ast.BlobMetadata;
import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.sdk.sourcemodel.ast.RelationshipMetadata;
import eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@DisplayName("ServerOwnedFields")
class ServerOwnedFieldsTest {

    @Test
    @DisplayName("an entity with no system role: only the key is server-owned")
    void plainEntity() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("version", "Long").build()))
                .build();

        assertThat(ServerOwnedFields.notInUpdateBody(metadata)).containsExactly("id");
        assertThat(ServerOwnedFields.keptOnUpdate(metadata)).containsExactly("id");
    }

    @Test
    @DisplayName("every role on: the body carries the version only; the update writes updatedAt itself")
    void everyRole() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .dataScope(DataScope.TENANT).audited(true).softDelete(true).versioned(true)
                .build();

        assertThat(ServerOwnedFields.notInUpdateBody(metadata)).containsExactly(
                "createdAt", "createdBy", "deleted", "deletedAt", "deletedBy", "id", "tenantId",
                "updatedAt", "updatedBy");
        assertThat(ServerOwnedFields.keptOnUpdate(metadata)).containsExactly(
                "createdAt", "createdBy", "deleted", "deletedAt", "deletedBy", "id", "tenantId", "updatedBy");
    }

    @Test
    @DisplayName("declared names: a renamed version stays in the body, a renamed update stamp is server-set")
    void declaredNames() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .audited(true).versioned(true)
                .systemFields(SystemFieldsMetadata.builder()
                        .primaryKeyField("orderNo").versionField("rev").updatedAtField("touchedAt").build())
                .build();

        assertThat(ServerOwnedFields.notInUpdateBody(metadata))
                .contains("orderNo", "touchedAt").doesNotContain("rev", "id");
        assertThat(ServerOwnedFields.keptOnUpdate(metadata)).doesNotContain("touchedAt", "rev");
    }

    @Test
    @DisplayName("a UNIVERSE shared scope is in the body and is written (ADR-090 §3)")
    void sharedScope() {
        DomainMetadata metadata = DomainMetadata.builder("Species", "com.example.domain")
                .dataScope(DataScope.UNIVERSE)
                .systemFields(SystemFieldsMetadata.builder().sharedScopeField("worldId").build())
                .fields(List.of(FieldMetadata.builder("worldId", "java.util.UUID").build()))
                .build();

        assertThat(ServerOwnedFields.notInUpdateBody(metadata)).contains("tenantId").doesNotContain("worldId");
        assertThat(ServerOwnedFields.keptOnUpdate(metadata)).contains("tenantId").doesNotContain("worldId");
    }

    @Test
    @DisplayName("a read-only field is not in the body and is kept by the request update only (ADR-090 Amendment 2)")
    void readOnlyField() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("title", "String").build(),
                        FieldMetadata.builder("status", "String").readOnly(true).build()))
                .build();

        assertThat(ServerOwnedFields.fixedOnRequestUpdate(metadata)).containsExactly("status");
        assertThat(ServerOwnedFields.notInUpdateBody(metadata)).containsExactly("id", "status");
        assertThat(ServerOwnedFields.keptOnRequestUpdate(metadata)).containsExactly("id", "status");
        assertThat(ServerOwnedFields.keptOnUpdate(metadata)).containsExactly("id");
    }

    @Test
    @DisplayName("a read-only field in a system role keeps that role's rule: the version and the shared scope stay")
    void readOnlySystemRoleKeepsItsRole() {
        DomainMetadata metadata = DomainMetadata.builder("Species", "com.example.domain")
                .dataScope(DataScope.UNIVERSE).versioned(true)
                .systemFields(SystemFieldsMetadata.builder().sharedScopeField("worldId").build())
                .fields(List.of(FieldMetadata.builder("worldId", "java.util.UUID").readOnly(true).build(),
                        FieldMetadata.builder("version", "Long").readOnly(true).build()))
                .build();

        assertThat(ServerOwnedFields.notInUpdateBody(metadata)).contains("id", "tenantId")
                .doesNotContain("worldId", "version");
        assertThat(ServerOwnedFields.keptOnUpdate(metadata)).contains("id", "tenantId")
                .doesNotContain("worldId", "version");
        assertThat(ServerOwnedFields.fixedOnRequestUpdate(metadata)).isEmpty();
    }

    @Test
    @DisplayName("an inUpdate = false field is not in the body and is kept by the request update only (ADR-090 Amendment 3)")
    void notInUpdateField() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("title", "String").build(),
                        FieldMetadata.builder("code", "String").inUpdate(false).build()))
                .build();

        assertThat(ServerOwnedFields.fixedOnRequestUpdate(metadata)).containsExactly("code");
        assertThat(ServerOwnedFields.notInUpdateBody(metadata)).containsExactly("code", "id");
        assertThat(ServerOwnedFields.keptOnRequestUpdate(metadata)).containsExactly("code", "id");
        assertThat(ServerOwnedFields.keptOnUpdate(metadata)).containsExactly("id");
        assertThat(ServerOwnedFields.notInCreateBody(metadata)).containsExactly("id");
    }

    @Test
    @DisplayName("the create body leaves out the key, the owner, the shared scope, read-only and inCreate = false fields")
    void notInCreateBody() {
        DomainMetadata metadata = DomainMetadata.builder("Species", "com.example.domain")
                .dataScope(DataScope.UNIVERSE)
                .systemFields(SystemFieldsMetadata.builder().sharedScopeField("worldId").build())
                .fields(List.of(FieldMetadata.builder("title", "String").build(),
                        FieldMetadata.builder("worldId", "java.util.UUID").build(),
                        FieldMetadata.builder("status", "String").readOnly(true).build(),
                        FieldMetadata.builder("note", "String").inCreate(false).build()))
                .build();

        assertThat(ServerOwnedFields.notInCreateBody(metadata))
                .containsExactly("id", "note", "status", "tenantId", "worldId");
        assertThat(ServerOwnedFields.notInUpdateBody(metadata)).doesNotContain("note", "worldId");
    }

    @Test
    @DisplayName("the create body leaves out the audit, version and soft-delete fields, by default name or declared")
    void notInCreateBodySystemRoles() {
        DomainMetadata byDefault = DomainMetadata.builder("Tx", "com.example.domain")
                .audited(true).versioned(true).softDelete(true)
                .fields(List.of(FieldMetadata.builder("title", "String").build(),
                        FieldMetadata.builder("createdBy", "String").build(),
                        FieldMetadata.builder("deletedAt", "java.time.Instant").build()))
                .build();
        assertThat(ServerOwnedFields.notInCreateBody(byDefault)).containsExactly("createdAt", "createdBy",
                "deleted", "deletedAt", "deletedBy", "id", "updatedAt", "updatedBy", "version");

        DomainMetadata renamed = DomainMetadata.builder("Tx", "com.example.domain")
                .audited(true).versioned(true)
                .systemFields(SystemFieldsMetadata.builder().createdAtField("born").versionField("rev").build())
                .fields(List.of(FieldMetadata.builder("title", "String").build()))
                .build();
        assertThat(ServerOwnedFields.notInCreateBody(renamed)).contains("born", "rev", "updatedAt")
                .doesNotContain("createdAt", "version", "title");

        DomainMetadata plain = DomainMetadata.builder("Tx", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("createdAt", "String").build())).build();
        assertThat(ServerOwnedFields.notInCreateBody(plain)).containsExactly("id");
    }

    @Test
    @DisplayName("a field a systemFields block names for a role whose flag is off is an ordinary field: "
            + "in both bodies, written by every update")
    void systemRoleWithItsFlagOffIsAnOrdinaryField() {
        SystemFieldsMetadata roles = SystemFieldsMetadata.builder()
                .versionField("version").createdAtField("createdAt").tenantIdField("tenantId")
                .softDeleteField("deleted").build();
        List<FieldMetadata> fields = List.of(FieldMetadata.builder("name", "String").build(),
                FieldMetadata.builder("version", "Long").build(),
                FieldMetadata.builder("createdAt", "java.time.Instant").build(),
                FieldMetadata.builder("tenantId", "java.util.UUID").build(),
                FieldMetadata.builder("deleted", "boolean").build());
        DomainMetadata off = DomainMetadata.builder("Customer", "com.example.domain")
                .systemFields(roles).fields(fields).build();

        assertThat(ServerOwnedFields.notInCreateBody(off)).containsExactly("id");
        assertThat(ServerOwnedFields.notInUpdateBody(off)).containsExactly("id");
        assertThat(ServerOwnedFields.keptOnUpdate(off)).containsExactly("id");
        assertThat(ServerOwnedFields.keptOnRequestUpdate(off)).containsExactly("id");
        assertThat(ServerOwnedFields.resetOnCreate(off)).isEmpty();

        DomainMetadata on = DomainMetadata.builder("Customer", "com.example.domain")
                .audited(true).versioned(true).softDelete(true).dataScope(DataScope.TENANT)
                .systemFields(roles).fields(fields).build();

        assertThat(ServerOwnedFields.notInCreateBody(on)).containsExactly("createdAt", "createdBy", "deleted",
                "deletedAt", "deletedBy", "id", "tenantId", "updatedAt", "updatedBy", "version");
        assertThat(ServerOwnedFields.notInUpdateBody(on)).doesNotContain("name", "version")
                .contains("createdAt", "tenantId", "deleted");
        assertThat(ServerOwnedFields.keptOnUpdate(on)).contains("createdAt", "tenantId", "deleted")
                .doesNotContain("updatedAt", "version", "name");
    }

    @Test
    @DisplayName("the create handler resets the audit stamps, the version and the soft-delete fields it decoded")
    void resetOnCreate() {
        DomainMetadata metadata = DomainMetadata.builder("Tx", "com.example.domain")
                .audited(true).versioned(true).softDelete(true)
                .fields(List.of(FieldMetadata.builder("createdBy", "String").build(),
                        FieldMetadata.builder("deletedBy", "String").build()))
                .build();

        assertThat(ServerOwnedFields.resetOnCreate(metadata)).extracting(
                ServerOwnedFields.Reset::field, ServerOwnedFields.Reset::literal).containsExactly(
                tuple("createdAt", "null"), tuple("updatedAt", "null"), tuple("createdBy", "null"),
                tuple("deleted", "false"), tuple("deletedBy", "null"), tuple("version", "0L"));
        assertThat(ServerOwnedFields.resetOnCreate(DomainMetadata.builder("Tx", "com.example.domain").build()))
                .isEmpty();
        assertThat(ServerOwnedFields.resetOnCreate(DomainMetadata.builder("Tx", "com.example.domain")
                .versioned(true).fields(List.of(FieldMetadata.builder("version", "int").build())).build()))
                .extracting(ServerOwnedFields.Reset::literal).containsExactly("0");
    }

    @Test
    @DisplayName("the create handler gives a read-only or inCreate = false domain column its initial value; "
            + "a system role, a @Blob field and an inverse collection are not listed")
    void initialOnCreate() {
        DomainMetadata metadata = DomainMetadata.builder("Tx", "com.example.domain").versioned(true)
                .fields(List.of(FieldMetadata.builder("title", "String").build(),
                        FieldMetadata.builder("status", "String").readOnly(true).build(),
                        FieldMetadata.builder("note", "String").inCreate(false).build(),
                        FieldMetadata.builder("version", "Long").readOnly(true).build(),
                        FieldMetadata.builder("scan", "eu.exeris.kernel.spi.storage.blob.BlobRef").readOnly(true)
                                .blob(new BlobMetadata(null, List.of())).build(),
                        FieldMetadata.builder("lines", "java.util.List<com.example.domain.TxLine>").readOnly(true)
                                .build()))
                .relationships(List.of(RelationshipMetadata.builder("lines", "TxLine")
                        .type(RelationshipMetadata.RelationType.ONE_TO_MANY).mappedBy("txId").build()))
                .build();

        assertThat(ServerOwnedFields.initialOnCreate(metadata)).extracting(FieldMetadata::name)
                .containsExactly("status", "note");
        assertThat(ServerOwnedFields.initialOnCreate(DomainMetadata.builder("Tx", "com.example.domain").build()))
                .isEmpty();
    }

    @Test
    @DisplayName("the server sets a required read-only reference field before the insert; a primitive, an "
            + "optional field and a system role are not listed")
    void setByServerOnCreate() {
        DomainMetadata metadata = DomainMetadata.builder("Tx", "com.example.domain").audited(true)
                .fields(List.of(FieldMetadata.builder("providerTxId", "String").required(true).readOnly(true).build(),
                        FieldMetadata.builder("attempts", "int").required(true).readOnly(true).build(),
                        FieldMetadata.builder("note", "String").readOnly(true).build(),
                        FieldMetadata.builder("createdBy", "String").required(true).readOnly(true).build(),
                        FieldMetadata.builder("title", "String").required(true).build()))
                .build();

        assertThat(ServerOwnedFields.setByServerOnCreate(metadata)).extracting(FieldMetadata::name)
                .containsExactly("providerTxId");
    }

    @Test
    @DisplayName("the version field: the declared name, else version")
    void versionField() {
        assertThat(ServerOwnedFields.versionField(DomainMetadata.builder("Order", "com.example.domain").build()))
                .isEqualTo("version");
        assertThat(ServerOwnedFields.versionField(DomainMetadata.builder("Order", "com.example.domain")
                .systemFields(SystemFieldsMetadata.builder().versionField("rev").build()).build()))
                .isEqualTo("rev");
    }

    @Test
    @DisplayName("a version is 32-bit only when the entity declares its version field as int or Integer")
    void integerVersionIsOnlyADeclaredOne() {
        assertThat(ServerOwnedFields.hasIntegerVersion(versionOf("Integer"))).isTrue();
        assertThat(ServerOwnedFields.hasIntegerVersion(versionOf("int"))).isTrue();
        assertThat(ServerOwnedFields.hasIntegerVersion(versionOf("java.lang.Integer"))).isTrue();
        assertThat(ServerOwnedFields.hasIntegerVersion(versionOf("Long"))).isFalse();
        assertThat(ServerOwnedFields.hasIntegerVersion(versionOf("String"))).isFalse();
        assertThat(ServerOwnedFields.hasIntegerVersion(DomainMetadata.builder("Order", "com.example.domain")
                .versioned(true).build())).isFalse();
        assertThat(ServerOwnedFields.hasIntegerVersion(DomainMetadata.builder("Order", "com.example.domain")
                .versioned(true)
                .systemFields(SystemFieldsMetadata.builder().versionField("rev").build())
                .fields(List.of(FieldMetadata.builder("rev", "Integer").build())).build())).isTrue();
    }

    private static DomainMetadata versionOf(String type) {
        return DomainMetadata.builder("Order", "com.example.domain").versioned(true)
                .fields(List.of(FieldMetadata.builder("version", type).build())).build();
    }
}
