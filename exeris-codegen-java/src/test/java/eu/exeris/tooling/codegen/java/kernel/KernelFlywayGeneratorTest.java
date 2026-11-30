package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.sdk.sourcemodel.ast.RelationshipMetadata;
import eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Golden-snapshot tests for the SQL emission. Pins byte-equivalent output for
 * the two fixtures used in the Phase 5 (text-block refactor) review:
 * full-feature (tenantScoped + audited + softDelete + versioned + searchable/
 * unique mix) and minimal (no flags, single field). The generator emits a
 * {@code .sql} file, so there is no compile-time signal a future refactor
 * can lean on — the snapshot is the regression gate.
 */
@DisplayName("KernelFlywayGenerator SQL Snapshot")
class KernelFlywayGeneratorTest {

    private final KernelFlywayGenerator generator = new KernelFlywayGenerator();

    @Test
    @DisplayName("Full-feature fixture: tenant FK + audit + soft-delete + version + searchable/unique indexes + RLS")
    void fullFeatureFixture() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .path("/orders")
                .module("sales")
                .description("Order entity")
                .tenantScoped(true)
                .audited(true)
                .softDelete(true)
                .versioned(true)
                .fields(List.of(
                        FieldMetadata.builder("orderNumber", "String").required(true).unique(true).searchable(true).build(),
                        FieldMetadata.builder("customerName", "String").required(true).searchable(true).build(),
                        FieldMetadata.builder("amount", "BigDecimal").required(true).build(),
                        FieldMetadata.builder("placedAt", "Instant").build(),
                        FieldMetadata.builder("active", "Boolean").build(),
                        FieldMetadata.builder("quantity", "int").build()))
                .build();

        GeneratedFile file = generator.generate(metadata);

        assertThat(file.artifactType()).isEqualTo(ArtifactType.CONFIGURATION);
        assertThat(file.extension()).isEqualTo("sql");
        assertThat(file.packageName()).isEqualTo("db/migration");
        // Deterministic version (no wall-clock): tier 2 (tenant-scoped) + stable
        // FQN hash. Exact filename is pinned — a regression on the scheme shows here.
        assertThat(file.className()).isEqualTo("V2483095__create_orders");
        assertThat(file.content()).isEqualTo("""
                -- Flyway migration: Create Order table
                -- Generated from @ExerisDomain: eu.exeris.app.domain.Order

                CREATE TABLE IF NOT EXISTS orders (
                    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    tenant_id UUID NOT NULL,
                    order_number VARCHAR(255) NOT NULL UNIQUE,
                    customer_name VARCHAR(255) NOT NULL,
                    amount DECIMAL(19,4) NOT NULL,
                    placed_at TIMESTAMPTZ,
                    active BOOLEAN,
                    quantity INTEGER,
                    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
                    created_by VARCHAR(255),
                    updated_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP,
                    updated_by VARCHAR(255),
                    deleted BOOLEAN DEFAULT FALSE,
                    deleted_at TIMESTAMPTZ,
                    deleted_by VARCHAR(255),
                    version BIGINT DEFAULT 0
                );

                CREATE INDEX IF NOT EXISTS idx_orders_tenant ON orders(tenant_id);
                CREATE INDEX IF NOT EXISTS idx_orders_order_number ON orders(order_number);
                CREATE INDEX IF NOT EXISTS idx_orders_customer_name ON orders(customer_name);

                -- Row Level Security for tenant isolation.
                -- FORCE: PostgreSQL exempts a table's owner from its own policies without it.
                ALTER TABLE orders ENABLE ROW LEVEL SECURITY;
                ALTER TABLE orders FORCE ROW LEVEL SECURITY;

                -- Session key set by the kernel's RlsConnectionInterceptor.
                -- NULLIF: a RESET connection reports '' rather than NULL, and ''::uuid raises.
                CREATE POLICY orders_tenant_policy ON orders
                    USING (tenant_id = NULLIF(current_setting('exeris.tenant_id', true), '')::uuid)
                    WITH CHECK (tenant_id = NULLIF(current_setting('exeris.tenant_id', true), '')::uuid);
                """);
    }

    @Test
    @DisplayName("Minimal fixture: no flags, single field, no indexes, no RLS")
    void minimalFixture() {
        DomainMetadata metadata = DomainMetadata.builder("Tag", "eu.exeris.app.domain")
                .description("Tag entity")
                .fields(List.of(
                        FieldMetadata.builder("label", "String").build()))
                .build();

        GeneratedFile file = generator.generate(metadata);

        // Tier 1 (not tenant-scoped) → sorts before any tenant-scoped table.
        assertThat(file.className()).isEqualTo("V1024931__create_tags");
        // Trailing whitespace: the StringBuilder baseline emits `);\n\n` after
        // CREATE TABLE plus a `\n` from the (empty) indexes block — three
        // newlines after the closing `);`. Preserve that.
        assertThat(file.content()).isEqualTo("""
                -- Flyway migration: Create Tag table
                -- Generated from @ExerisDomain: eu.exeris.app.domain.Tag

                CREATE TABLE IF NOT EXISTS tags (
                    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
                    label VARCHAR(255)
                );


                """);
    }

    @Test
    @DisplayName("ADR-059: dataScope = TENANT without tenantScoped still emits the tenant column, index and RLS")
    void dataScopeTenantAloneIsFullyPartitioned() {
        DomainMetadata metadata = DomainMetadata.builder("Invoice", "eu.exeris.app.domain")
                .dataScope(DataScope.TENANT)   // and deliberately NOT tenantScoped(true)
                .fields(List.of(
                        FieldMetadata.builder("number", "String").build()))
                .build();

        GeneratedFile file = generator.generate(metadata);

        // The regression this slice exists to prevent: while the generator read
        // the raw `tenantScoped` boolean, this entity emitted an unpartitioned
        // table — no tenant column, no index, no policy — for an author who had
        // declared TENANT in the canonical way. Silent, and only visible in prod.
        assertThat(file.content())
                .contains("tenant_id UUID NOT NULL")
                .doesNotContain("REFERENCES tenants(id)")
                .contains("ENABLE ROW LEVEL SECURITY")
                .contains("FORCE ROW LEVEL SECURITY");
        // Tier 2 in the migration version, so it sorts after the tenants table.
        assertThat(file.className()).startsWith("V2");
    }

    @Test
    @DisplayName("ADR-059: UNIVERSE without the shared-scope carrier fails closed to the tenant-partitioned shape")
    void dataScopeUniverseFailsClosed() {
        DomainMetadata metadata = DomainMetadata.builder("CatalogItem", "eu.exeris.app.domain")
                .dataScope(DataScope.UNIVERSE)
                .fields(List.of(
                        FieldMetadata.builder("sku", "String").build()))
                .build();

        GeneratedFile file = generator.generate(metadata);

        // UNIVERSE is rows owned by a tenant and readable across its shared scope. This metadata
        // names no sharedScopeField — the processor refuses that, but -io or plugin JSON does not
        // pass through the processor — so the widening has no column and must not be emitted:
        // what ships is the owner-private TENANT shape, strictly narrower than declared (and
        // KernelSharedScopeMigrationGenerator emits nothing). Treating the tier as GLOBAL would
        // drop the owner column and the policy and publish rows the author scoped to an owner;
        // that is the direction that must not fail.
        assertThat(file.content())
                .contains("tenant_id UUID NOT NULL")
                .doesNotContain("REFERENCES tenants(id)")
                .contains("ENABLE ROW LEVEL SECURITY")
                .contains("FORCE ROW LEVEL SECURITY")
                .doesNotContain("shared_scope");
        assertThat(file.className()).startsWith("V2");
        assertThat(new KernelSharedScopeMigrationGenerator().generate(metadata)).isNull();
    }

    @Test
    @DisplayName("T29 B: a transcribable UNIVERSE entity's CREATE migration is byte-identical to its TENANT twin")
    void universeCreateMigrationEqualsItsTenantTwin() {
        List<FieldMetadata> fields = List.of(
                FieldMetadata.builder("sku", "String").build(),
                FieldMetadata.builder("ownerTenantId", "java.util.UUID").build(),
                FieldMetadata.builder("universeId", "java.util.UUID").build());
        SystemFieldsMetadata owner = SystemFieldsMetadata.builder()
                .tenantIdField("ownerTenantId").build();
        SystemFieldsMetadata ownerAndScope = SystemFieldsMetadata.builder()
                .tenantIdField("ownerTenantId").sharedScopeField("universeId").build();
        DomainMetadata universe = DomainMetadata.builder("CatalogItem", "eu.exeris.app.domain")
                .dataScope(DataScope.UNIVERSE).systemFields(ownerAndScope).fields(fields).build();
        DomainMetadata tenant = DomainMetadata.builder("CatalogItem", "eu.exeris.app.domain")
                .dataScope(DataScope.TENANT).systemFields(owner).fields(fields).build();

        GeneratedFile universeFile = generator.generate(universe);
        GeneratedFile tenantFile = generator.generate(tenant);

        // The tier bit must never move this file: a TENANT table that becomes UNIVERSE would
        // otherwise edit a migration a database has already applied (Flyway checksum failure).
        // The read widening lives in its own additive migration instead.
        assertThat(universeFile.className()).isEqualTo(tenantFile.className());
        assertThat(universeFile.content()).isEqualTo(tenantFile.content());
        assertThat(universeFile.content())
                .contains("owner_tenant_id UUID NOT NULL")
                .contains("universe_id UUID")
                .contains("CREATE POLICY catalog_items_tenant_policy");
    }

    @Test
    @DisplayName("ADR-059: the tenantScoped fallback is unchanged — pre-0.10.0 sources emit byte-identical SQL")
    void deprecatedBooleanStillDrivesTheSameOutput() {
        DomainMetadata viaBoolean = DomainMetadata.builder("Invoice", "eu.exeris.app.domain")
                .tenantScoped(true)
                .fields(List.of(FieldMetadata.builder("number", "String").build()))
                .build();
        DomainMetadata viaTier = DomainMetadata.builder("Invoice", "eu.exeris.app.domain")
                .dataScope(DataScope.TENANT)
                .fields(List.of(FieldMetadata.builder("number", "String").build()))
                .build();

        // effectiveDataScope() maps the boolean onto exactly the tier it always
        // meant, so migrating a corpus to `dataScope` produces no SQL churn —
        // the property that makes the deprecation window safe to sit in.
        assertThat(generator.generate(viaBoolean).content())
                .isEqualTo(generator.generate(viaTier).content());
    }

    @Test
    @DisplayName("Migration filename is deterministic — repeated generation is identical (no wall-clock)")
    void filenameIsDeterministic() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .tenantScoped(true)
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        String first = generator.generate(metadata).className();
        String second = generator.generate(metadata).className();

        assertThat(first).isEqualTo(second);
        // No epoch-millis timestamp (13+ digits) — guards against regressing to System.currentTimeMillis().
        assertThat(first).doesNotMatch(".*\\d{13,}.*");
    }

    @Test
    @DisplayName("Tenant-scoped tables version above unscoped ones, so the referenced tenants table is created first")
    void tenantScopedSortsAfterReferencedTable() {
        DomainMetadata scoped = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .tenantScoped(true)
                .fields(List.of(FieldMetadata.builder("x", "String").build()))
                .build();
        DomainMetadata tenants = DomainMetadata.builder("Tenant", "eu.exeris.app.domain")
                .fields(List.of(FieldMetadata.builder("name", "String").build()))
                .build();

        long scopedVersion = versionNumber(generator.generate(scoped).className());
        long tenantsVersion = versionNumber(generator.generate(tenants).className());

        assertThat(tenantsVersion).isLessThan(scopedVersion);
    }

    @Test
    @DisplayName("The tenants table stays tier 1 even if its entity is (mistakenly) marked tenant-scoped")
    void tenantsTablePinnedToTierOne() {
        DomainMetadata tenants = DomainMetadata.builder("Tenant", "eu.exeris.app.domain")
                .tenantScoped(true) // user error: the FK target must still be created first
                .fields(List.of(FieldMetadata.builder("name", "String").build()))
                .build();

        long version = versionNumber(generator.generate(tenants).className());

        assertThat(version).isLessThan(2_000_000L); // tier 1
    }

    @Test
    @DisplayName("System-field overrides (T5): tenant/audit/soft-delete/version columns + RLS follow overridden names")
    void systemFieldOverridesFixture() {
        SystemFieldsMetadata sf = SystemFieldsMetadata.builder()
                .updatedAtField("modifiedAt")
                .tenantIdField("orgId")
                .versionField("rev")
                .softDeleteField("deleted")
                .build();

        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .tenantScoped(true).audited(true).softDelete(true).versioned(true)
                .systemFields(sf)
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                .contains("    org_id UUID NOT NULL")
                .contains("    modified_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP")
                .contains("    rev BIGINT DEFAULT 0")
                // createdAt / deleted left at defaults.
                .contains("    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP")
                .contains("    deleted BOOLEAN DEFAULT FALSE")
                // tenant index + RLS predicate use the overridden tenant column.
                .contains("CREATE INDEX IF NOT EXISTS idx_orders_tenant ON orders(org_id);")
                .contains("USING (org_id = NULLIF(current_setting('exeris.tenant_id', true), '')::uuid)")
                .contains("WITH CHECK (org_id = NULLIF(current_setting('exeris.tenant_id', true), '')::uuid)")
                // The default tenant_id *column* must NOT leak (the 'app.tenant_id'
                // GUC key is unrelated and legitimately retains the name).
                .doesNotContain("tenant_id UUID")
                .doesNotContain("(tenant_id ")
                .doesNotContain("(tenant_id)");
    }

    @Test
    @DisplayName("System-field overrides (T5): audit-by / soft-delete-timestamp / soft-deleted-by columns follow overrides")
    void systemFieldOverridesAuxiliaryColumnsFixture() {
        SystemFieldsMetadata sf = SystemFieldsMetadata.builder()
                .createdByField("authorId")
                .updatedByField("editorId")
                .softDeleteField("deleted")
                .softDeleteTimestampField("removedAt")
                .softDeletedByField("removedBy")
                .build();

        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .audited(true).softDelete(true)
                .systemFields(sf)
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                .contains("    author_id VARCHAR(255)")
                .contains("    editor_id VARCHAR(255)")
                .contains("    removed_at TIMESTAMPTZ")
                .contains("    removed_by VARCHAR(255)")
                // the default audit-by / soft-delete-aux column names must not leak
                .doesNotContain("created_by VARCHAR(255)")
                .doesNotContain("updated_by VARCHAR(255)")
                .doesNotContain("deleted_at TIMESTAMPTZ")
                .doesNotContain("deleted_by VARCHAR(255)");
    }

    @Test
    @DisplayName("Table-name override (T6): CREATE TABLE + filename honour the explicit tableName")
    void tableNameOverrideFixture() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .tableName("legacy_orders")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        GeneratedFile file = generator.generate(metadata);
        assertThat(file.className()).endsWith("__create_legacy_orders");
        assertThat(file.content())
                .contains("CREATE TABLE IF NOT EXISTS legacy_orders (")
                .doesNotContain("CREATE TABLE IF NOT EXISTS orders (");
    }

    @Test
    @DisplayName("Table-name override (T6): a mixed-case override is lower-cased for cross-engine safety")
    void tableNameOverrideIsLowerCased() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .tableName("MyOrders")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .build();

        GeneratedFile file = generator.generate(metadata);
        assertThat(file.className()).endsWith("__create_myorders");
        assertThat(file.content())
                .contains("CREATE TABLE IF NOT EXISTS myorders (")
                .doesNotContain("MyOrders");
    }

    @Test
    @DisplayName("T8: filterable fields are indexed (joined with searchable/unique — one index per column)")
    void filterableFieldsAreIndexed() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(
                        // searchable + filterable → still a single index.
                        FieldMetadata.builder("orderNumber", "String").searchable(true).filterable(true).build(),
                        FieldMetadata.builder("status", "String").filterable(true).build(),
                        // neither searchable/unique nor filterable → no index.
                        FieldMetadata.builder("note", "String").build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                .contains("CREATE INDEX IF NOT EXISTS idx_orders_status ON orders(status);")
                // searchable+filterable column appears exactly once.
                .containsOnlyOnce("idx_orders_order_number")
                .doesNotContain("idx_orders_note");
    }

    @Test
    @DisplayName("an indexed field is indexed once, also when it is searchable, unique or filterable")
    void indexedFieldIsIndexedOnce() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("sku", "String").indexed(true).build(),
                        FieldMetadata.builder("code", "String").indexed(true).unique(true).searchable(true)
                                .filterable(true).build(),
                        FieldMetadata.builder("note", "String").build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                .contains("CREATE INDEX IF NOT EXISTS idx_orders_sku ON orders(sku);")
                .containsOnlyOnce("CREATE INDEX IF NOT EXISTS idx_orders_code ON orders(code);")
                .doesNotContain("idx_orders_note");
        assertThat(sql.indexOf("idx_orders_sku")).isLessThan(sql.indexOf("idx_orders_code"));
    }

    @Test
    @DisplayName("a List column gets no index, whatever flags the field sets; its UNIQUE constraint stays")
    void listColumnIsNeverIndexed() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("tags", "List<String>").searchable(true).filterable(true).build(),
                        FieldMetadata.builder("relatedIds", "List<UUID>").indexed(true).build(),
                        FieldMetadata.builder("keys", "List<String>").unique(true).build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                .contains("related_ids TEXT")
                .contains("keys TEXT UNIQUE")
                .doesNotContain("CREATE INDEX IF NOT EXISTS idx_orders_tags")
                .doesNotContain("idx_orders_related_ids")
                .doesNotContain("CREATE INDEX IF NOT EXISTS idx_orders_keys");
    }

    @Test
    @DisplayName("T8: MANY_TO_ONE relationships get a plain UUID FK column + index (no REFERENCES — that is T9)")
    void manyToOneRelationshipsGetFkColumnAndIndex() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(FieldMetadata.builder("orderNumber", "String").build()))
                .relationships(List.of(
                        RelationshipMetadata.builder("customer", "Customer")
                                .type(RelationshipMetadata.RelationType.MANY_TO_ONE).build(),
                        RelationshipMetadata.builder("warehouseId", "Warehouse")
                                .type(RelationshipMetadata.RelationType.MANY_TO_ONE).build(),
                        // ONE_TO_MANY → no FK column / index on this side.
                        RelationshipMetadata.builder("items", "OrderItem")
                                .type(RelationshipMetadata.RelationType.ONE_TO_MANY).build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                // FK columns are created so the index targets a real column.
                .contains("    customer_id UUID")
                .contains("    warehouse_id UUID")
                // Explicit-UUID-FK name normalisation: warehouse_id, not warehouse_id_id.
                .doesNotContain("warehouse_id_id")
                // FK indexes.
                .contains("CREATE INDEX IF NOT EXISTS idx_orders_customer_id ON orders(customer_id);")
                .contains("CREATE INDEX IF NOT EXISTS idx_orders_warehouse_id ON orders(warehouse_id);")
                // No FK constraint (T9 is out of scope here).
                .doesNotContain("REFERENCES customers")
                .doesNotContain("REFERENCES warehouses")
                // ONE_TO_MANY side emits nothing.
                .doesNotContain("items");
    }

    @Test
    @DisplayName("T8: explicit-UUID-FK relationship does not duplicate the column already declared as a field")
    void explicitUuidFkDoesNotDuplicateFieldColumn() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("orderNumber", "String").build(),
                        // The FK is ALSO a declared field (explicit-UUID-FK style).
                        FieldMetadata.builder("customerId", "UUID").build()))
                .relationships(List.of(
                        RelationshipMetadata.builder("customerId", "Customer")
                                .type(RelationshipMetadata.RelationType.MANY_TO_ONE).build()))
                .build();

        String sql = generator.generate(metadata).content();
        // The field already produced customer_id — the relationship must not add a second column.
        assertThat(sql)
                .containsOnlyOnce("customer_id UUID")
                .containsOnlyOnce("idx_orders_customer_id");
    }

    @Test
    @DisplayName("T8: index emission is deterministic — same metadata yields byte-identical SQL")
    void indexEmissionIsDeterministic() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .tenantScoped(true)
                .fields(List.of(
                        FieldMetadata.builder("status", "String").filterable(true).build(),
                        FieldMetadata.builder("amount", "BigDecimal").filterable(true).build()))
                .relationships(List.of(
                        RelationshipMetadata.builder("warehouseId", "Warehouse")
                                .type(RelationshipMetadata.RelationType.MANY_TO_ONE).build(),
                        RelationshipMetadata.builder("customer", "Customer")
                                .type(RelationshipMetadata.RelationType.MANY_TO_ONE).build()))
                .build();

        String first = generator.generate(metadata).content();
        String second = generator.generate(metadata).content();
        assertThat(second).isEqualTo(first);
        // FK indexes are sorted by relationship name (customer before warehouseId).
        assertThat(first.indexOf("idx_orders_customer_id"))
                .isLessThan(first.indexOf("idx_orders_warehouse_id"));
    }

    @Test
    @DisplayName("T10: numeric min/max and string length bounds emit named CHECK constraints inside CREATE TABLE")
    void validationBoundsEmitCheckConstraints() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("orderNumber", "String")
                                .minLength(3).maxLength(20).build(),
                        FieldMetadata.builder("amount", "BigDecimal").min(0L).max(1000L).build(),
                        FieldMetadata.builder("quantity", "int").min(1L).build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                // string length via char_length
                .contains("CONSTRAINT chk_orders_order_number_min_length CHECK (char_length(order_number) >= 3)")
                .contains("CONSTRAINT chk_orders_order_number_max_length CHECK (char_length(order_number) <= 20)")
                // numeric bounds, BigDecimal + primitive alike
                .contains("CONSTRAINT chk_orders_amount_min CHECK (amount >= 0)")
                .contains("CONSTRAINT chk_orders_amount_max CHECK (amount <= 1000)")
                .contains("CONSTRAINT chk_orders_quantity_min CHECK (quantity >= 1)")
                // constraints ride inside the CREATE TABLE parens (before the closing ');')
                .contains(",\n    CONSTRAINT chk_orders");
        // the constraint block sits before the closing paren of CREATE TABLE
        assertThat(sql.indexOf("CONSTRAINT chk_orders_amount_min"))
                .isLessThan(sql.indexOf("\n);"));
    }

    @Test
    @DisplayName("T10: Float/Double/Short/Byte fields map to real numeric columns (not VARCHAR) so their CHECK is valid SQL")
    void widerNumericTypesMapToNumericColumnsWithChecks() {
        DomainMetadata metadata = DomainMetadata.builder("Reading", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("weight", "double").min(0L).max(1000L).build(),
                        FieldMetadata.builder("ratio", "Float").min(0L).build(),
                        FieldMetadata.builder("level", "short").min(1L).build(),
                        FieldMetadata.builder("flags", "Byte").max(127L).build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                // columns are REAL numeric types — not the VARCHAR(255) default a
                // CHECK (col >= n) would break against.
                .contains("    weight DOUBLE PRECISION")
                .contains("    ratio REAL")
                .contains("    level SMALLINT")
                .contains("    flags SMALLINT")
                .doesNotContain("weight VARCHAR")
                .doesNotContain("ratio VARCHAR")
                // CHECKs now target numeric columns → valid SQL.
                .contains("CONSTRAINT chk_readings_weight_min CHECK (weight >= 0)")
                .contains("CONSTRAINT chk_readings_weight_max CHECK (weight <= 1000)")
                .contains("CONSTRAINT chk_readings_ratio_min CHECK (ratio >= 0)")
                .contains("CONSTRAINT chk_readings_level_min CHECK (level >= 1)")
                .contains("CONSTRAINT chk_readings_flags_max CHECK (flags <= 127)");
    }

    @Test
    @DisplayName("a List field, in either spelling, is a TEXT column holding its JSON, with no declared width")
    void listFieldsMapToTextColumns() {
        DomainMetadata metadata = DomainMetadata.builder("Product", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("relatedIds", "java.util.List<java.util.UUID>").build(),
                        FieldMetadata.builder("tags", "List<String>").required(true).build(),
                        FieldMetadata.builder("name", "String").build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                .contains("    related_ids TEXT,")
                .contains("    tags TEXT NOT NULL")
                .contains("    name VARCHAR(255)")
                .doesNotContain("related_ids VARCHAR")
                .doesNotContain("tags VARCHAR");
    }

    @Test
    @DisplayName("T10: @Field(pattern) is NOT emitted as a CHECK (Java-vs-Postgres regex dialects diverge)")
    void patternIsNotEmittedAsCheck() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("code", "String").pattern("[A-Z0-9-]+").build()))
                .build();

        String sql = generator.generate(metadata).content();
        assertThat(sql)
                .doesNotContain("CHECK")
                .doesNotContain("[A-Z0-9-]+")
                .doesNotContain("~");
    }

    @Test
    @DisplayName("T10: a field with no validation bounds emits no CHECK (existing golden output unchanged)")
    void noBoundsEmitsNoCheck() {
        DomainMetadata metadata = DomainMetadata.builder("Tag", "eu.exeris.app.domain")
                .fields(List.of(FieldMetadata.builder("label", "String").build()))
                .build();

        assertThat(generator.generate(metadata).content()).doesNotContain("CHECK");
    }

    @Test
    @DisplayName("T10: CHECK emission is deterministic and follows source-field order")
    void checkEmissionIsDeterministic() {
        DomainMetadata metadata = DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .fields(List.of(
                        FieldMetadata.builder("amount", "BigDecimal").min(0L).build(),
                        FieldMetadata.builder("quantity", "int").min(1L).build()))
                .build();

        String first = generator.generate(metadata).content();
        String second = generator.generate(metadata).content();
        assertThat(second).isEqualTo(first);
        // source order: amount before quantity.
        assertThat(first.indexOf("chk_orders_amount_min"))
                .isLessThan(first.indexOf("chk_orders_quantity_min"));
    }

    /** Extracts the numeric version from a {@code "V<n>__create_x"} filename. */
    private static long versionNumber(String className) {
        return Long.parseLong(className.substring(1, className.indexOf("__")));
    }

    @Test
    @DisplayName("The version column is INTEGER for a declared 32-bit version field and BIGINT otherwise")
    void versionColumnFollowsTheDeclaredWidth() {
        FieldMetadata title = FieldMetadata.builder("title", "String").build();

        assertThat(sqlOfVersioned(title, FieldMetadata.builder("version", "Integer").build()))
                .contains("    version INTEGER DEFAULT 0").doesNotContain("BIGINT");
        assertThat(sqlOfVersioned(title, FieldMetadata.builder("version", "int").build()))
                .contains("    version INTEGER DEFAULT 0");
        assertThat(sqlOfVersioned(title, FieldMetadata.builder("version", "Long").build()))
                .contains("    version BIGINT DEFAULT 0");
        assertThat(sqlOfVersioned(title)).contains("    version BIGINT DEFAULT 0");
    }

    private String sqlOfVersioned(FieldMetadata... fields) {
        return generator.generate(DomainMetadata.builder("Order", "eu.exeris.app.domain")
                .versioned(true).fields(List.of(fields)).build()).content();
    }
    @Test
    @DisplayName("A version field on an entity that is not versioned is a domain column; versioned, it is the system column once")
    void versionFieldFollowsTheVersionedFlag() {
        FieldMetadata version = FieldMetadata.builder("version", "Long").build();

        assertThat(sqlOf(builder().fields(List.of(version))))
                .contains("    version BIGINT\n")
                .doesNotContain("DEFAULT 0");
        String versioned = sqlOf(builder().versioned(true).fields(List.of(version)));
        assertThat(versioned).contains("    version BIGINT DEFAULT 0");
        assertThat(columnCount(versioned, "version")).isEqualTo(1);
    }

    @Test
    @DisplayName("A createdAt field on an entity that is not audited is a domain column; audited, it is the system column once")
    void createdAtFieldFollowsTheAuditedFlag() {
        FieldMetadata createdAt = FieldMetadata.builder("createdAt", "Instant").build();

        assertThat(sqlOf(builder().fields(List.of(createdAt))))
                .contains("    created_at TIMESTAMPTZ\n")
                .doesNotContain("CURRENT_TIMESTAMP");
        String audited = sqlOf(builder().audited(true).fields(List.of(createdAt)));
        assertThat(audited).contains("    created_at TIMESTAMPTZ DEFAULT CURRENT_TIMESTAMP");
        assertThat(columnCount(audited, "created_at")).isEqualTo(1);
    }

    @Test
    @DisplayName("A deleted field on an entity without soft delete is a domain column; with it, the system column once")
    void deletedFieldFollowsTheSoftDeleteFlag() {
        FieldMetadata deleted = FieldMetadata.builder("deleted", "boolean").required(true).build();

        assertThat(sqlOf(builder().fields(List.of(deleted))))
                .contains("    deleted BOOLEAN NOT NULL\n")
                .doesNotContain("DEFAULT FALSE");
        String softDeleted = sqlOf(builder().softDelete(true).fields(List.of(deleted)));
        assertThat(softDeleted).contains("    deleted BOOLEAN DEFAULT FALSE");
        assertThat(columnCount(softDeleted, "deleted")).isEqualTo(1);
    }

    @Test
    @DisplayName("A tenantId field on a GLOBAL entity is a domain column: no owner column, index or policy")
    void tenantIdFieldOnAGlobalEntityIsADomainColumn() {
        String sql = sqlOf(builder().fields(List.of(FieldMetadata.builder("tenantId", "UUID").build())));

        assertThat(sql)
                .contains("    tenant_id UUID\n")
                .doesNotContain("NOT NULL")
                .doesNotContain("idx_orders_tenant")
                .doesNotContain("ROW LEVEL SECURITY");
    }

    @Test
    @DisplayName("A renamed version field follows the flag too: a domain column unversioned, the system column versioned")
    void renamedVersionFieldFollowsTheVersionedFlag() {
        SystemFieldsMetadata sf = SystemFieldsMetadata.builder().versionField("rev").build();
        List<FieldMetadata> fields = List.of(FieldMetadata.builder("rev", "Long").build(),
                FieldMetadata.builder("version", "String").build());

        assertThat(sqlOf(builder().systemFields(sf).fields(fields)))
                .contains("    rev BIGINT,")
                .contains("    version VARCHAR(255)")
                .doesNotContain("DEFAULT 0");
        String versioned = sqlOf(builder().versioned(true).systemFields(sf).fields(fields));
        assertThat(versioned)
                .contains("    rev BIGINT DEFAULT 0")
                // the canonical name is no role once the role is renamed: a field of its own
                .contains("    version VARCHAR(255)");
        assertThat(columnCount(versioned, "rev")).isEqualTo(1);
    }

    @Test
    @DisplayName("An audit-by or soft-delete-aux field is the system column once under its flag, a domain column without")
    void auxiliarySystemFieldsFollowTheirFlags() {
        List<FieldMetadata> fields = List.of(FieldMetadata.builder("createdBy", "String").build(),
                FieldMetadata.builder("deletedAt", "Instant").build());

        assertThat(sqlOf(builder().fields(fields)))
                .contains("    created_by VARCHAR(255),")
                .contains("    deleted_at TIMESTAMPTZ\n");
        String flagged = sqlOf(builder().audited(true).softDelete(true).fields(fields));
        assertThat(columnCount(flagged, "created_by")).isEqualTo(1);
        assertThat(columnCount(flagged, "deleted_at")).isEqualTo(1);
    }

    @Test
    @DisplayName("A searchable field in an inactive system role is indexed like any domain field")
    void inactiveSystemRoleFieldIsIndexed() {
        String sql = sqlOf(builder().fields(List.of(
                FieldMetadata.builder("version", "Long").searchable(true).build())));

        assertThat(sql).contains("CREATE INDEX IF NOT EXISTS idx_orders_version ON orders(version);");
    }

    private static DomainMetadata.Builder builder() {
        return DomainMetadata.builder("Order", "eu.exeris.app.domain");
    }

    private String sqlOf(DomainMetadata.Builder builder) {
        return generator.generate(builder.build()).content();
    }

    /** How many column definitions of the CREATE TABLE are named {@code column}. */
    private static long columnCount(String sql, String column) {
        return sql.lines().filter(line -> line.startsWith("    " + column + " ")).count();
    }
}
