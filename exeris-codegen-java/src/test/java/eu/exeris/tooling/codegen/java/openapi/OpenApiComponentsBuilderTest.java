package eu.exeris.tooling.codegen.java.openapi;

import eu.exeris.sdk.sourcemodel.ast.ActionMetadata;
import eu.exeris.sdk.sourcemodel.ast.ActionParamMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.media.Schema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("OpenApiComponentsBuilder")
class OpenApiComponentsBuilderTest {

    @Test
    @DisplayName("Builds entity / CreateDto / UpdateDto / Page schemas, and no security scheme with no access declared")
    void buildsFourSchemas() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .description("Customer order entity")
                .fields(List.of(
                        FieldMetadata.builder("orderNumber", "String").required(true).build(),
                        FieldMetadata.builder("amount", "BigDecimal").build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        assertThat(components.getSchemas())
                .containsOnlyKeys("Order", "OrderCreateDto", "OrderUpdateDto", "OrderPage");
        // ADR-079: no route of an entity that declares no access demands an identity, so the spec
        // describes no authentication.
        assertThat(components.getSecuritySchemes()).isNull();
    }

    @Test
    @DisplayName("a list field and a list action parameter are arrays whose items carry the element's type and format")
    void listsAreArraysWithItems() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(
                        FieldMetadata.builder("tags", "java.util.List<java.lang.String>").build(),
                        FieldMetadata.builder("refs", "java.util.List<java.util.UUID>").build(),
                        FieldMetadata.builder("counts", "java.util.Set<java.lang.Long>").build(),
                        FieldMetadata.builder("grid", "java.util.List<java.util.List<java.lang.Integer>>").build(),
                        FieldMetadata.builder("raw", "java.util.List").build()))
                .actions(List.of(ActionMetadata.builder("tag")
                        .addParam(ActionParamMetadata.builder("labels", "java.util.List<java.time.Instant>").build())
                        .build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        Map<String, Schema> order = components.getSchemas().get("Order").getProperties();
        assertThat(order.get("tags").getType()).isEqualTo("array");
        assertThat(order.get("tags").getFormat()).isNull();
        assertThat(order.get("tags").getItems().getType()).isEqualTo("string");
        assertThat(order.get("refs").getItems().getType()).isEqualTo("string");
        assertThat(order.get("refs").getItems().getFormat()).isEqualTo("uuid");
        assertThat(order.get("counts").getItems().getType()).isEqualTo("integer");
        assertThat(order.get("counts").getItems().getFormat()).isEqualTo("int64");
        assertThat(order.get("grid").getItems().getType()).isEqualTo("array");
        assertThat(order.get("grid").getItems().getItems().getFormat()).isEqualTo("int32");
        assertThat(order.get("raw").getType()).isEqualTo("array");
        assertThat(order.get("raw").getItems()).isNull();
        Schema<?> labels = (Schema<?>) components.getSchemas().get("OrderTagRequest").getProperties().get("labels");
        assertThat(labels.getType()).isEqualTo("array");
        assertThat(labels.getItems().getType()).isEqualTo("string");
        assertThat(labels.getItems().getFormat()).isEqualTo("date-time");
    }

    @Test
    @DisplayName("the owner is readOnly on the entity and absent from both DTOs")
    void ownerIsReadOnlyAndNotInTheDtos() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .dataScope(eu.exeris.sdk.sourcemodel.ast.DataScope.TENANT)
                .fields(List.of(
                        FieldMetadata.builder("orderNumber", "String").required(true).build(),
                        FieldMetadata.builder("tenantId", "java.util.UUID").build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        Schema<?> tenant = (Schema<?>) components.getSchemas().get("Order").getProperties().get("tenantId");
        assertThat(tenant.getReadOnly()).isTrue();
        Schema<?> number = (Schema<?>) components.getSchemas().get("Order").getProperties().get("orderNumber");
        assertThat(number.getReadOnly()).isNull();
        assertThat(components.getSchemas().get("OrderCreateDto").getProperties())
                .containsKey("orderNumber").doesNotContainKey("tenantId");
        assertThat(components.getSchemas().get("OrderUpdateDto").getProperties())
                .containsKey("orderNumber").doesNotContainKey("tenantId");
    }

    @Test
    @DisplayName("a renamed owner and a UNIVERSE shared-scope key are both readOnly and absent from the create body")
    void renamedOwnerAndSharedScopeAreReadOnly() {
        DomainMetadata meta = DomainMetadata.builder("Species", "com.example.domain")
                .dataScope(eu.exeris.sdk.sourcemodel.ast.DataScope.UNIVERSE)
                .systemFields(new eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata("id", "createdAt",
                        "createdBy", "updatedAt", "updatedBy", "organizationId", "version", null, null,
                        null, "worldId"))
                .fields(List.of(
                        FieldMetadata.builder("name", "String").build(),
                        FieldMetadata.builder("organizationId", "java.util.UUID").build(),
                        FieldMetadata.builder("worldId", "java.util.UUID").build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        for (String owned : List.of("organizationId", "worldId")) {
            Schema<?> field = (Schema<?>) components.getSchemas().get("Species").getProperties().get(owned);
            assertThat(field.getReadOnly()).as(owned).isTrue();
            assertThat(components.getSchemas().get("SpeciesCreateDto").getProperties()).doesNotContainKey(owned);
        }
        // The update never writes the owner, and writes the shared scope from the body (ADR-090 §3).
        assertThat(components.getSchemas().get("SpeciesUpdateDto").getProperties())
                .containsOnlyKeys("name", "worldId");
    }

    @Test
    @DisplayName("a versioned entity's update body carries the version even when no field declares it")
    void updateDtoCarriesAnUndeclaredVersion() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .versioned(true)
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        Map<String, Schema> update = components.getSchemas().get("OrderUpdateDto").getProperties();
        assertThat(update).containsOnlyKeys("orderNumber", "version");
        assertThat(update.get("version").getType()).isEqualTo("integer");
        assertThat(update.get("version").getFormat()).isEqualTo("int64");
        assertThat(components.getSchemas().get("OrderUpdateDto").getRequired()).isNullOrEmpty();
    }

    @Test
    @DisplayName("an undeclared version is carried under the name the systemFields block gives it")
    void updateDtoCarriesARenamedUndeclaredVersion() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .versioned(true)
                .systemFields(eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata.builder().versionField("rev").build())
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        assertThat(OpenApiComponentsBuilder.buildComponents(meta).getSchemas().get("OrderUpdateDto").getProperties())
                .containsOnlyKeys("orderNumber", "rev");
    }

    @Test
    @DisplayName("a declared version stays in the update body even when it is marked read-only")
    void updateDtoKeepsAReadOnlyVersion() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .versioned(true)
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build(),
                        FieldMetadata.builder("version", "Long").readOnly(true).build()))
                .build();

        Map<String, Schema> update = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("OrderUpdateDto").getProperties();
        assertThat(update).containsOnlyKeys("orderNumber", "version");
    }

    @Test
    @DisplayName("the entity schema lists a versioned entity's undeclared version, readOnly, under its role name")
    void entitySchemaListsAnUndeclaredVersion() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .versioned(true)
                .systemFields(eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata.builder().versionField("rev").build())
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        Map<String, Schema> entity = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("Order").getProperties();

        assertThat(entity).containsKey("rev").doesNotContainKey("version");
        assertThat(entity.get("rev").getType()).isEqualTo("integer");
        assertThat(entity.get("rev").getFormat()).isEqualTo("int64");
        assertThat(entity.get("rev").getReadOnly()).isTrue();
    }

    @Test
    @DisplayName("a declared version keeps its own schema on the entity, and an unversioned entity has none")
    void entitySchemaKeepsADeclaredVersionAndAddsNoOther() {
        DomainMetadata declared = DomainMetadata.builder("Order", "com.example.domain")
                .versioned(true)
                .fields(List.of(FieldMetadata.builder("version", "Long").description("Row version").build()))
                .build();
        DomainMetadata unversioned = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        Schema<?> version = (Schema<?>) OpenApiComponentsBuilder.buildComponents(declared)
                .getSchemas().get("Order").getProperties().get("version");
        assertThat(version.getDescription()).isEqualTo("Row version");
        assertThat(OpenApiComponentsBuilder.buildComponents(unversioned).getSchemas().get("Order").getProperties())
                .doesNotContainKey("version");
    }

    @Test
    @DisplayName("an inCreate = false field is out of the create body and an inUpdate = false field out of the update body")
    void lifecycleFlagsShapeTheBodies() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build(),
                        FieldMetadata.builder("slug", "String").inCreate(false).build(),
                        FieldMetadata.builder("code", "String").inUpdate(false).build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        assertThat(components.getSchemas().get("Order").getProperties()).containsKeys("slug", "code");
        assertThat(components.getSchemas().get("OrderCreateDto").getProperties())
                .containsOnlyKeys("orderNumber", "code");
        assertThat(components.getSchemas().get("OrderUpdateDto").getProperties())
                .containsOnlyKeys("orderNumber", "slug");
    }

    @Test
    @DisplayName("an action request schema describes its members and requires those the handler refuses when missing")
    void actionRequestSchemaCarriesDescriptionAndRequired() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .actions(List.of(ActionMetadata.builder("approve").params(List.of(
                        ActionParamMetadata.builder("reason", "java.lang.String").required(true)
                                .description("Why it is approved").build(),
                        ActionParamMetadata.builder("note", "java.lang.String").required(false).build(),
                        ActionParamMetadata.builder("terms", "java.lang.String").required(true)
                                .defaultValue("net").build(),
                        ActionParamMetadata.builder("copies", "int").required(true).build())).build()))
                .build();

        Schema<?> request = OpenApiComponentsBuilder.buildComponents(meta).getSchemas().get("OrderApproveRequest");

        assertThat(request.getRequired()).containsExactly("reason");
        assertThat(request.getProperties().get("reason").getDescription()).isEqualTo("Why it is approved");
        assertThat(request.getProperties().get("note").getDescription()).isNull();
    }

    @Test
    @DisplayName("an action request schema with no required member has no required list")
    void actionRequestSchemaWithoutRequiredMembers() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .actions(List.of(ActionMetadata.builder("approve").params(List.of(
                        ActionParamMetadata.builder("note", "java.lang.String").required(false).build())).build()))
                .build();

        assertThat(OpenApiComponentsBuilder.buildComponents(meta).getSchemas().get("OrderApproveRequest").getRequired())
                .isNull();
    }

    @Test
    @DisplayName("an unversioned entity's update body has no version")
    void updateDtoOfAnUnversionedEntityHasNoVersion() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        assertThat(OpenApiComponentsBuilder.buildComponents(meta).getSchemas().get("OrderUpdateDto").getProperties())
                .containsOnlyKeys("orderNumber");
    }

    @Test
    @DisplayName("a read-only domain field is in neither body, and stays on the entity schema")
    void readOnlyFieldIsInNeitherBody() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build(),
                        FieldMetadata.builder("status", "String").readOnly(true).build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        assertThat(components.getSchemas().get("Order").getProperties()).containsKey("status");
        Map<String, Schema> entity = components.getSchemas().get("Order").getProperties();
        assertThat(entity.get("status").getReadOnly()).isTrue();
        assertThat(entity.get("orderNumber").getReadOnly()).isNotEqualTo(true);
        assertThat(components.getSchemas().get("OrderCreateDto").getProperties()).containsOnlyKeys("orderNumber");
        assertThat(components.getSchemas().get("OrderUpdateDto").getProperties()).containsOnlyKeys("orderNumber");
    }

    @Test
    @DisplayName("the update body leaves out the audit and soft-delete fields and keeps the version")
    void updateDtoLeavesOutTheFieldsTheUpdateKeeps() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .audited(true).softDelete(true).versioned(true)
                .fields(List.of(
                        FieldMetadata.builder("orderNumber", "String").required(true).build(),
                        FieldMetadata.builder("createdAt", "java.time.Instant").build(),
                        FieldMetadata.builder("createdBy", "String").build(),
                        FieldMetadata.builder("updatedAt", "java.time.Instant").build(),
                        FieldMetadata.builder("updatedBy", "String").build(),
                        FieldMetadata.builder("deleted", "boolean").build(),
                        FieldMetadata.builder("deletedAt", "java.time.Instant").build(),
                        FieldMetadata.builder("deletedBy", "String").build(),
                        FieldMetadata.builder("version", "Long").build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        assertThat(components.getSchemas().get("OrderUpdateDto").getProperties())
                .containsOnlyKeys("orderNumber", "version");
    }

    @Test
    @DisplayName("a global entity's tenantId-named field is an ordinary, writable field")
    void globalTenantIdFieldIsUntouched() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("tenantId", "java.util.UUID").build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        Schema<?> tenant = (Schema<?>) components.getSchemas().get("Order").getProperties().get("tenantId");
        assertThat(tenant.getReadOnly()).isNull();
        assertThat(components.getSchemas().get("OrderCreateDto").getProperties()).containsKey("tenantId");
    }

    @Test
    @DisplayName("Entity schema: empty Builder-default description is kept verbatim (no \"<Entity> entity\" fallback fires)")
    void entitySchemaDescriptionKeptEmpty() {
        // Contrast with OpenApiTagsBuilder, which guards description on
        // both null AND isBlank(). OpenApiComponentsBuilder.buildEntitySchema
        // only checks != null, and DomainMetadata.Builder defaults
        // description to "" (not null), so the empty string is kept
        // verbatim and the "<Entity> entity" fallback never fires here.
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain").build();

        Schema<?> entitySchema = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("Order");

        assertThat(entitySchema.getDescription()).isEmpty();
    }

    @Test
    @DisplayName("An audited entity's schema lists its read-only createdAt / updatedAt stamps under their role names")
    void entitySchemaContainsAuditFields() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain").audited(true).build();

        Schema<?> entitySchema = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("Order");

        assertThat(entitySchema.getProperties()).containsKeys("id", "createdAt", "updatedAt");
        Schema<?> id = (Schema<?>) entitySchema.getProperties().get("id");
        assertThat(id.getType()).isEqualTo("string");
        assertThat(id.getFormat()).isEqualTo("uuid");
        Schema<?> createdAt = (Schema<?>) entitySchema.getProperties().get("createdAt");
        assertThat(createdAt.getFormat()).isEqualTo("date-time");
        assertThat(createdAt.getReadOnly()).isTrue();
        assertThat(((Schema<?>) entitySchema.getProperties().get("updatedAt")).getReadOnly()).isTrue();

        DomainMetadata renamed = DomainMetadata.builder("Order", "com.example.domain").audited(true)
                .systemFields(eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata.builder()
                        .createdAtField("born").build())
                .build();
        assertThat(OpenApiComponentsBuilder.buildComponents(renamed).getSchemas().get("Order").getProperties())
                .containsKeys("born", "updatedAt").doesNotContainKey("createdAt");
    }

    @Test
    @DisplayName("An entity that is not audited lists no createdAt / updatedAt unless it declares them")
    void entitySchemaWithoutAuditStamps() {
        DomainMetadata plain = DomainMetadata.builder("Order", "com.example.domain").build();
        assertThat(OpenApiComponentsBuilder.buildComponents(plain).getSchemas().get("Order").getProperties())
                .containsOnlyKeys("id");

        DomainMetadata declared = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("createdAt", "java.time.Instant").build())).build();
        assertThat(OpenApiComponentsBuilder.buildComponents(declared).getSchemas().get("Order").getProperties())
                .containsOnlyKeys("id", "createdAt");
    }

    @Test
    @DisplayName("Field with @Field.dataType=url gets OpenAPI format: uri; other dataType facets do not (L1)")
    void dataTypeUrlMapsToFormatUri() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(
                        FieldMetadata.builder("homepage", "String").dataType("url").build(),
                        FieldMetadata.builder("amount", "BigDecimal").dataType("currency").build()))
                .build();

        Schema<?> entitySchema = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("Order");

        // url -> the standard OpenAPI "uri" format (the wire-contract parity hint).
        Schema<?> homepage = (Schema<?>) entitySchema.getProperties().get("homepage");
        assertThat(homepage.getFormat()).isEqualTo("uri");
        // A non-url dataType (currency — an FE-only facet) leaves the format untouched.
        Schema<?> amount = (Schema<?>) entitySchema.getProperties().get("amount");
        assertThat(amount.getFormat()).isNotEqualTo("uri");
    }

    @Test
    @DisplayName("CreateDto: excludes readOnly and \"id\" fields; collects required ones in required[]")
    void createDtoExcludesReadOnlyAndId() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(
                        FieldMetadata.builder("id", "UUID").build(),
                        FieldMetadata.builder("orderNumber", "String").required(true).build(),
                        FieldMetadata.builder("audit", "String").readOnly(true).build(),
                        FieldMetadata.builder("amount", "BigDecimal").build()))
                .build();

        Schema<?> createDto = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("OrderCreateDto");

        assertThat(createDto.getProperties()).containsKeys("orderNumber", "amount");
        assertThat(createDto.getProperties()).doesNotContainKeys("id", "audit");
        assertThat(createDto.getRequired()).containsExactly("orderNumber");
    }

    @Test
    @DisplayName("CreateDto: required[] omitted when no field is flagged required")
    void createDtoOmitsRequiredArrayWhenEmpty() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        Schema<?> createDto = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("OrderCreateDto");

        assertThat(createDto.getRequired()).isNullOrEmpty();
    }

    @Test
    @DisplayName("UpdateDto: same shape as CreateDto but without a required[] list")
    void updateDtoMatchesCreateDtoWithoutRequired() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(
                        FieldMetadata.builder("id", "UUID").build(),
                        FieldMetadata.builder("orderNumber", "String").required(true).build(),
                        FieldMetadata.builder("audit", "String").readOnly(true).build()))
                .build();

        Schema<?> updateDto = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("OrderUpdateDto");

        assertThat(updateDto.getProperties()).containsKey("orderNumber");
        assertThat(updateDto.getProperties()).doesNotContainKeys("id", "audit");
        assertThat(updateDto.getRequired()).isNullOrEmpty();
    }

    @Test
    @DisplayName("Field schema: optional metadata (description / lengths / range / pattern) propagates when set")
    void fieldSchemaCarriesOptionalMetadata() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .fields(List.of(
                        FieldMetadata.builder("orderNumber", "String")
                                .description("Business identifier")
                                .minLength(3).maxLength(20)
                                .pattern("^ORD-\\d+$").build(),
                        FieldMetadata.builder("quantity", "int")
                                .min(1L).max(1000L).build()))
                .build();

        Schema<?> entitySchema = OpenApiComponentsBuilder.buildComponents(meta)
                .getSchemas().get("Order");

        Schema<?> orderNumber = (Schema<?>) entitySchema.getProperties().get("orderNumber");
        assertThat(orderNumber.getDescription()).isEqualTo("Business identifier");
        assertThat(orderNumber.getMinLength()).isEqualTo(3);
        assertThat(orderNumber.getMaxLength()).isEqualTo(20);
        assertThat(orderNumber.getPattern()).isEqualTo("^ORD-\\d+$");

        Schema<?> quantity = (Schema<?>) entitySchema.getProperties().get("quantity");
        assertThat(quantity.getMinimum()).isEqualTo(java.math.BigDecimal.valueOf(1L));
        assertThat(quantity.getMaximum()).isEqualTo(java.math.BigDecimal.valueOf(1000L));
    }

    @Test
    @DisplayName("ADR-104: a renamed key is the entity's identifier property and is absent from both DTOs")
    void renamedKeyIsTheIdentifierProperty() {
        DomainMetadata meta = DomainMetadata.builder("Invoice", "com.example.domain")
                .systemFields(eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata.builder()
                        .primaryKeyField("invoiceNo").build())
                .fields(List.of(
                        FieldMetadata.simple("invoiceNo", "java.util.UUID"),
                        FieldMetadata.builder("customer", "String").required(true).build()))
                .build();

        Components components = OpenApiComponentsBuilder.buildComponents(meta);

        Map<String, Schema> entity = components.getSchemas().get("Invoice").getProperties();
        assertThat(entity.keySet()).startsWith("invoiceNo").doesNotContain("id");
        assertThat(entity.get("invoiceNo").getFormat()).isEqualTo("uuid");
        assertThat(components.getSchemas().get("InvoiceCreateDto").getProperties())
                .containsKey("customer").doesNotContainKey("invoiceNo");
        assertThat(components.getSchemas().get("InvoiceUpdateDto").getProperties())
                .containsKey("customer").doesNotContainKey("invoiceNo");
    }

    @Test
    @DisplayName("An API saga adds the SagaStart schema, with both ids required")
    void apiSagaAddsTheSagaStartSchema() {
        DomainMetadata meta = DomainMetadata.builder("Order", "com.example.domain")
                .sagaMetadata(eu.exeris.sdk.sourcemodel.ast.SagaMetadata.builder("OrderFulfilment")
                        .trigger(new eu.exeris.sdk.sourcemodel.ast.SagaMetadata.SagaTrigger(
                                eu.exeris.sdk.sourcemodel.ast.SagaMetadata.TriggerType.API, null, null, null, null))
                        .build())
                .build();

        io.swagger.v3.oas.models.media.Schema<?> start =
                OpenApiComponentsBuilder.buildComponents(meta).getSchemas().get("OrderSagaStart");

        assertThat(start).isNotNull();
        assertThat(start.getRequired()).containsExactlyInAnyOrder("instanceId", "correlationId");
        assertThat(start.getProperties().keySet()).containsExactly("instanceId", "correlationId");
        assertThat(OpenApiComponentsBuilder.buildComponents(DomainMetadata.builder("Order", "com.example.domain")
                .build()).getSchemas()).doesNotContainKey("OrderSagaStart");
    }
}
