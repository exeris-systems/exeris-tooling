package eu.exeris.e2e.codegen;

import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.sdk.sourcemodel.ast.GraphEdgeMetadata;
import eu.exeris.sdk.sourcemodel.ast.GraphMetadata;
import eu.exeris.sdk.sourcemodel.ast.RelationshipMetadata;
import eu.exeris.sdk.sourcemodel.ast.SagaMetadata;
import eu.exeris.sdk.sourcemodel.ast.SystemFieldsMetadata;
import eu.exeris.tooling.codegen.java.kernel.KernelApplicationGenerator;
import eu.exeris.tooling.codegen.java.kernel.KernelGeneratorStrategy;
import org.junit.jupiter.api.*;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("e2e")
@Tag("codegen")
@DisplayName("Kernel Codegen E2E Tests")
class KernelCodegenE2ETest {

    private static DomainMetadata orderMetadata;
    private static DomainMetadata productMetadata;
    private static DomainMetadata speciesMetadata;

    @BeforeAll
    static void setupMetadata() {
        orderMetadata = DomainMetadata.builder("Order", "com.example.domain")
                .path("/orders")
                .module("sales")
                .description("Sales order entity")
                .internalClient(true)
                .tenantScoped(true)
                .audited(true)
                .events(List.of(DomainEventMetadata.simple("OrderCreated")))
                .graphMetadata(GraphMetadata.simple("Order"))
                .sagaMetadata(SagaMetadata.simple("OrderSaga"))
                .build();

        productMetadata = DomainMetadata.builder("Product", "com.shop.domain")
                .path("/products")
                .module("catalog")
                .build();

        // Owned by organizationId, readable across worldId.
        speciesMetadata = DomainMetadata.builder("Species", "com.example.domain")
                .path("/species")
                .module("catalog")
                .dataScope(DataScope.UNIVERSE)
                .systemFields(SystemFieldsMetadata.builder()
                        .tenantIdField("organizationId").sharedScopeField("worldId").build())
                .fields(List.of(
                        FieldMetadata.builder("name", "String").build(),
                        FieldMetadata.builder("organizationId", "java.util.UUID").build(),
                        FieldMetadata.builder("worldId", "java.util.UUID").build()))
                .build();
    }

    @Nested
    @DisplayName("Kernel Backend")
    class KernelBackendTests {
        private final KernelGeneratorStrategy strategy = new KernelGeneratorStrategy();

        @Test
        @DisplayName("Should generate exactly the registered set (Controller, Service, Repository, DomainError, ListQuery + Page, Event + EventHandler + GraphSync + Saga when declared, Migration, OpenAPI, Client)")
        void shouldGenerateCoreArtifacts() {
            List<GeneratedFile> files = strategy.generate(orderMetadata);
            assertThat(files).extracting(GeneratedFile::artifactType)
                    .containsExactlyInAnyOrder(
                            ArtifactType.CONTROLLER,
                            ArtifactType.SERVICE,
                            ArtifactType.REPOSITORY,
                            ArtifactType.DOMAIN_ERROR,  // <Entity>NotFoundException (ADR-076)
                            ArtifactType.DOMAIN_ERROR,  // <Entity>TenantMismatchException
                            ArtifactType.LIST_QUERY,    // <Entity>ListQuery
                            ArtifactType.LIST_QUERY,    // <Entity>Page
                            ArtifactType.EVENT,
                            ArtifactType.EVENT_HANDLER,
                            ArtifactType.GRAPH_SYNC,
                            ArtifactType.SAGA,
                            ArtifactType.CONFIGURATION, // create migration
                            ArtifactType.CONFIGURATION, // tenant policy migration
                            ArtifactType.OPENAPI_SPEC,
                            ArtifactType.CLIENT);
        }

        @Test
        @DisplayName("Handler emits against Open-Core SPI HttpExchange")
        void handlerShouldUseSpiHttpExchange() {
            List<GeneratedFile> files = strategy.generate(orderMetadata);
            String handler = files.stream().filter(f -> f.artifactType() == ArtifactType.CONTROLLER)
                    .findFirst().orElseThrow().content();
            assertThat(handler)
                    .contains("eu.exeris.kernel.spi.http.HttpExchange")
                    .contains("eu.exeris.kernel.spi.http.HttpStatus")
                    .contains("eu.exeris.kernel.spi.memory.LoanedBuffer")
                    .contains("handleGetAll(HttpExchange exchange)")
                    .contains("handleCreate(HttpExchange exchange)");
        }

        @Test
        @DisplayName("EventPublisher emits against Open-Core SPI EventEngine")
        void eventPublisherShouldUseSpiEventEngine() {
            List<GeneratedFile> files = strategy.generate(orderMetadata);
            String publisher = files.stream().filter(f -> f.artifactType() == ArtifactType.EVENT)
                    .findFirst().orElseThrow().content();
            assertThat(publisher)
                    .contains("eu.exeris.kernel.spi.events.EventEngine")
                    .contains("eu.exeris.kernel.spi.events.EventDescriptor")
                    .contains("eu.exeris.kernel.spi.events.EventPayload")
                    .contains("eu.exeris.kernel.spi.events.EventTypeSpec")
                    .contains("EventTypeSpec.ofPersistent(\"OrderCreatedEvent\"")
                    .contains("eventEngine.bus().publish(descriptor, EventPayload.empty())");
        }

        @Test
        @DisplayName("ADR-050: a declared @DomainEvent.topic lands on the EventTypeSpec")
        void eventTopicLandsOnEventTypeSpec() {
            DomainMetadata withTopic = DomainMetadata.builder("Order", "com.shop.domain")
                    .path("/orders")
                    .events(List.of(
                            DomainEventMetadata.simple("OrderCreated"),
                            DomainEventMetadata.withTopic("OrderShipped", "orders.shipped")))
                    .build();
            String publisher = strategy.generate(withTopic).stream()
                    .filter(f -> f.artifactType() == ArtifactType.EVENT)
                    .findFirst().orElseThrow().content();
            assertThat(publisher)
                    // Topic-carrying event → three-arg factory, topic as the 3rd arg.
                    .contains("EventTypeSpec.ofPersistent(\"OrderShippedEvent\", ")
                    .contains(", \"orders.shipped\")")
                    // No-topic event stays two-arg (no override).
                    .contains("EventTypeSpec.ofPersistent(\"OrderCreatedEvent\", 1195226144)");
        }

        @Test
        @DisplayName("GraphSync emits against Open-Core SPI GraphEngine + GraphSession")
        void graphSyncShouldUseSpiGraphEngine() {
            DomainMetadata withEdges = DomainMetadata.builder("Order", "com.example.domain")
                    .path("/orders")
                    .graphMetadata(new GraphMetadata("Order", List.of(),
                            List.of(new GraphEdgeMetadata("ownerId", "User", "OWNED_BY")),
                            List.of()))
                    .build();
            List<GeneratedFile> files = strategy.generate(withEdges);
            String graphSync = files.stream().filter(f -> f.artifactType() == ArtifactType.GRAPH_SYNC)
                    .findFirst().orElseThrow().content();
            assertThat(graphSync)
                    .contains("eu.exeris.kernel.spi.graph.GraphEngine")
                    .contains("eu.exeris.kernel.spi.graph.GraphSession")
                    .contains("eu.exeris.kernel.spi.graph.model.GraphNodeDescriptor")
                    .contains("eu.exeris.kernel.spi.graph.model.GraphEdgeDescriptor")
                    .contains("GraphNodeDescriptor.create(\"Order\", \"orders\")")
                    .contains("GraphEdgeDescriptor.create(\"Order\", \"OWNED_BY\", \"User\")")
                    .contains("session.upsertNode(NODE_LABEL, entity.getId(), null)")
                    .contains("eu.exeris.kernel.spi.graph.model.GraphTraversal")
                    .contains("removeStaleEdges(session, entity.getId(), ownerIdTargets, OWNER_ID_EDGE)")
                    .contains("upsertEdges(session, OWNER_ID_EDGE, entity.getId(), ownerIdTargets, 1.0)")
                    .contains("session.traverseBreadthFirst(GraphTraversal.create(sourceId, outgoing, 1))")
                    .contains("session.deleteEdge(descriptor, sourceId, stored)")
                    .contains("session.upsertEdge(edge, sourceId, target, weight, null)");
        }

        @Test
        @DisplayName("SagaFlow emits against Open-Core SPI FlowEngine + flow model")
        void sagaShouldUseSpiFlowEngine() {
            List<GeneratedFile> files = strategy.generate(orderMetadata);
            String sagaFlow = files.stream().filter(f -> f.artifactType() == ArtifactType.SAGA)
                    .findFirst().orElseThrow().content();
            assertThat(sagaFlow)
                    .contains("eu.exeris.kernel.spi.flow.FlowEngine")
                    .contains("eu.exeris.kernel.spi.flow.FlowDefinitionBuilder")
                    .contains("eu.exeris.kernel.spi.flow.model.FlowContext")
                    .contains("eu.exeris.kernel.spi.flow.model.FlowExecutionPlan")
                    .contains("eu.exeris.kernel.spi.flow.model.FlowOutcome")
                    .contains("public synchronized FlowExecutionPlan initialize()")
                    .contains("flowEngine.plans().newDefinition(DEFINITION_NAME)")
                    .contains("flowEngine.plans().compile(builder.build())")
                    .contains("flowEngine.scheduler().schedule(initialize(), context)")
                    .contains("return FlowOutcome.CONTINUE")
                    // An undeclared version is version 1, which the builder produces by itself —
                    // no call, so a saga that declares no version regenerates byte-identical.
                    .doesNotContain("DEFINITION_VERSION")
                    .doesNotContain(".version(");
        }

        @Test
        @DisplayName("K5: a declared @Saga.version becomes the plan's version through FlowDefinitionBuilder.version(int)")
        void versionedSagaDeclaresItsPlanVersion() {
            DomainMetadata versioned = DomainMetadata.builder("Order", "com.example.domain")
                    .path("/orders")
                    .sagaMetadata(SagaMetadata.builder("OrderSaga").version(4).build())
                    .build();

            String sagaFlow = strategy.generate(versioned).stream()
                    .filter(f -> f.artifactType() == ArtifactType.SAGA)
                    .findFirst().orElseThrow().content();
            assertThat(sagaFlow)
                    .contains("private static final int DEFINITION_VERSION = 4;")
                    .contains("FlowDefinitionBuilder builder = flowEngine.plans().newDefinition(DEFINITION_NAME);\n"
                            + "        builder.version(DEFINITION_VERSION);");
        }

        @Test
        @DisplayName("EventSubscriber emits against Open-Core SPI EventBus + EventHandler")
        void eventSubscriberShouldUseSpiEventBus() {
            List<GeneratedFile> files = strategy.generate(orderMetadata);
            String subscriber = files.stream().filter(f -> f.artifactType() == ArtifactType.EVENT_HANDLER)
                    .findFirst().orElseThrow().content();
            assertThat(subscriber)
                    .contains("eu.exeris.kernel.spi.events.EventDescriptor")
                    .contains("eu.exeris.kernel.spi.events.EventPayload")
                    .contains("eu.exeris.kernel.spi.events.SubscriptionToken")
                    .contains("private static final String ORDER_CREATED_EVENT")
                    .doesNotContain("public static final String ORDER_CREATED_EVENT")
                    .contains("if (!subscriptions.isEmpty())")
                    .contains("eventEngine.bus().subscribe(ORDER_CREATED_EVENT, this::handleOrderCreatedEvent)")
                    .contains("protected void handleOrderCreatedEvent(EventDescriptor descriptor, EventPayload payload)")
                    .contains("try (payload)");
        }

        @Test
        @DisplayName("Should use canonical naming convention")
        void shouldUseCanonicalNaming() {
            List<GeneratedFile> files = strategy.generate(productMetadata);
            assertThat(files.stream().filter(f -> f.artifactType() == ArtifactType.SERVICE).findFirst().orElseThrow().className())
                    .isEqualTo("ProductService");
            assertThat(files.stream().filter(f -> f.artifactType() == ArtifactType.REPOSITORY).findFirst().orElseThrow().className())
                    .isEqualTo("ProductRepository");
        }

        @Test
        @DisplayName("T29 B: a UNIVERSE entity emits its TENANT-shaped CREATE plus one additive shared-scope migration")
        void universeEntityEmitsTheWideningMigration() {
            List<GeneratedFile> files = strategy.generate(speciesMetadata);

            List<GeneratedFile> migrations = files.stream()
                    .filter(f -> f.artifactType() == ArtifactType.CONFIGURATION)
                    .toList();
            assertThat(migrations).extracting(GeneratedFile::className)
                    .containsExactly("V2416003__create_specieses", "V4416003__shared_scope_specieses", "V5416003__tenant_policy_specieses");
            assertThat(migrations.get(1).content())
                    .contains("CREATE POLICY specieses_shared_scope_policy ON specieses FOR SELECT")
                    .contains("USING (world_id = NULLIF(current_setting('exeris.shared_scope', true), '')::uuid);");
            assertThat(migrations.get(2).content())
                    .contains("DROP POLICY IF EXISTS specieses_tenant_policy ON specieses;\n"
                            + "CREATE POLICY specieses_tenant_policy ON specieses\n"
                            + "    USING (organization_id = current_setting('exeris.tenant_id', true)::uuid)\n"
                            + "    WITH CHECK (organization_id = current_setting('exeris.tenant_id', true)::uuid\n"
                            + "        AND (world_id IS NULL\n"
                            + "             OR world_id = NULLIF(current_setting('exeris.shared_scope', true), '')::uuid));");
            assertThat(files.stream().filter(f -> f.artifactType() == ArtifactType.REPOSITORY)
                    .findFirst().orElseThrow().content())
                    .contains("if (entity.getWorldId() == null) entity.setWorldId(actingSharedScope());");
        }

        @Test
        @DisplayName("ADR-104: a renamed key names the key column, the identity clause, the accessors "
                + "and the target of a MANY_TO_ONE into the entity")
        void renamedPrimaryKeyReachesTheSchemaAndTheRepository() {
            DomainMetadata invoice = DomainMetadata.builder("Invoice", "com.example.domain")
                    .path("/invoices")
                    .module("billing")
                    .systemFields(SystemFieldsMetadata.builder().primaryKeyField("invoiceNo").build())
                    .fields(List.of(
                            FieldMetadata.simple("invoiceNo", "java.util.UUID"),
                            FieldMetadata.builder("customer", "String").sortable(true).build()))
                    .build();
            DomainMetadata payment = DomainMetadata.builder("Payment", "com.example.domain")
                    .path("/payments")
                    .module("billing")
                    .relationships(List.of(RelationshipMetadata.builder("invoice", "Invoice")
                            .type(RelationshipMetadata.RelationType.MANY_TO_ONE)
                            .build()))
                    .build();

            List<GeneratedFile> files = strategy.generate(invoice);
            assertThat(files.stream().filter(f -> f.artifactType() == ArtifactType.CONFIGURATION)
                    .findFirst().orElseThrow().content())
                    .contains("invoice_no UUID PRIMARY KEY DEFAULT gen_random_uuid()")
                    .doesNotContain(" id UUID");
            assertThat(files.stream().filter(f -> f.artifactType() == ArtifactType.REPOSITORY)
                    .findFirst().orElseThrow().content())
                    .contains("WHERE invoice_no = ?")
                    .contains("\" ASC, invoice_no\"")
                    .contains("entity.getInvoiceNo()")
                    .contains("entity.setInvoiceNo(")
                    .contains("findById(UUID id)");
            assertThat(new KernelApplicationGenerator().generateForeignKeys(List.of(invoice, payment)).content())
                    .contains("FOREIGN KEY (invoice_id) REFERENCES invoices(invoice_no)");
        }

        @Test
        @DisplayName("T29 B: the tenant-scoped and global fixtures emit no shared-scope migration")
        void otherTiersEmitNoWideningMigration() {
            assertThat(strategy.generate(orderMetadata)).extracting(GeneratedFile::className)
                    .noneMatch(name -> name.contains("__shared_scope_"));
            assertThat(strategy.generate(productMetadata)).extracting(GeneratedFile::className)
                    .noneMatch(name -> name.contains("__shared_scope_"));
        }
    }
}
