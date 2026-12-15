package eu.exeris.tooling.processor;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.testing.compile.Compilation;
import eu.exeris.sdk.sourcemodel.ast.ActionMetadata;
import eu.exeris.sdk.sourcemodel.ast.BindSource;
import eu.exeris.sdk.sourcemodel.ast.BindingMetadata;
import eu.exeris.sdk.sourcemodel.ast.BlobMetadata;
import eu.exeris.sdk.sourcemodel.ast.BlockType;
import eu.exeris.sdk.sourcemodel.ast.ComponentNodeMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.sdk.sourcemodel.ast.NavMenuMetadata;
import eu.exeris.sdk.sourcemodel.ast.RegionMetadata;
import eu.exeris.sdk.sourcemodel.ast.RouteAccess;
import eu.exeris.sdk.sourcemodel.ast.UIMetadata;
import eu.exeris.sdk.sourcemodel.ast.ViewKind;
import eu.exeris.sdk.sourcemodel.ast.ViewMetadata;
import eu.exeris.sdk.sourcemodel.mutation.BaselineTrust;
import eu.exeris.sdk.sourcemodel.mutation.SchemaVersion;
import eu.exeris.sdk.sourcemodel.mutation.SourceDigest;
import com.google.testing.compile.JavaFileObjects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;

import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.google.testing.compile.CompilationSubject.assertThat;
import static com.google.testing.compile.Compiler.javac;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for ExerisDomainProcessor - Phase 1.1 Metadata Verification.
 * Tests that the processor correctly builds metadata from SDK annotations.
 *
 * @author Exeris Team
 * @since 0.1.0
 */
@DisplayName("ExerisDomainProcessor Tests")
class ExerisDomainProcessorTest {

    /**
     * These cases read what the processor extracts; the refusals that only the generated kernel
     * application needs are covered by {@code KernelApplicationLayoutTest}.
     */
    private static final String METADATA_ONLY = "-Aexeris.metadataOnly=true";

    @Nested
    @DisplayName("1.1.1 Field Annotation Processing")
    class FieldAnnotationTests {

        @Test
        @DisplayName("Should extract required and searchable from @Field annotation")
        void shouldExtractFieldAttributes() throws IOException {
            // Given: Entity with @Field annotations
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    
                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        
                        @Field(label = "Customer ID", required = true)
                        private String customerId;
                        
                        @Field(label = "Description", searchable = true, sortable = true)
                        private String description;
                        
                        @Field(label = "Amount", filterable = true)
                        private Long amount;
                    }
                    """
            );

            // When: Compile with ExerisDomainProcessor
            Compilation compilation = compileWithProcessor(source);

            // Then: Compilation succeeds
            assertThat(compilation).succeededWithoutWarnings();

            // And: Metadata file is generated
            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Order.json"
            );
            assertThat(metadataFile).isPresent();

            // And: Metadata contains basic structure
            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"Order\"")
                    .contains("\"packageName\" : \"com.example\"")
                    .contains("\"module\" : \"sales\"")
                    .contains("\"path\" : \"/orders\"");
        }

        @Test
        @DisplayName("Static and transient fields do not reach metadata")
        void staticAndTransientFieldsDoNotReachMetadata() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    import java.util.UUID;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        public static final String STATUS_ACTIVE = "ACTIVE";
                        public static final String STATUS_CANCELLED = "CANCELLED";
                        private static String defaultTag = "standard";
                        private transient String sessionToken;

                        private UUID id;

                        @Field(label = "Customer")
                        private String customer;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            JsonNode fields = readMetadataRoot(compilation, "Order").path("fields");
            List<String> fieldNames = new java.util.ArrayList<>();
            for (JsonNode field : fields) {
                fieldNames.add(field.path("name").asText());
            }

            assertThat(fieldNames).containsExactly("id", "customer");
        }

        @Test
        @DisplayName("@Field on static or transient field emits a warning and is not persisted")
        void fieldOnStaticOrTransientEmitsWarning() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    import java.util.UUID;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @Field(label = "Default Prefix")
                        public static final String DEFAULT_PREFIX = "ORD-";

                        @Field(label = "Active Flag")
                        private static boolean active;

                        @Field(label = "Cached Total")
                        private transient Long cachedTotal;

                        private UUID id;

                        @Field(label = "Customer")
                        private String customer;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningCount(3);
            assertThat(compilation).hadWarningContaining(
                    "[Exeris] EXT-PROC-1108: @Field is on static field 'DEFAULT_PREFIX', which is not persisted.");
            assertThat(compilation).hadWarningContaining(
                    "[Exeris] EXT-PROC-1108: @Field is on static field 'active', which is not persisted.");
            assertThat(compilation).hadWarningContaining(
                    "[Exeris] EXT-PROC-1108: @Field is on transient field 'cachedTotal', which is not persisted.");

            JsonNode fields = readMetadataRoot(compilation, "Order").path("fields");
            List<String> fieldNames = new java.util.ArrayList<>();
            for (JsonNode field : fields) {
                fieldNames.add(field.path("name").asText());
            }

            assertThat(fieldNames).containsExactly("id", "customer");
        }

        @Test
        @DisplayName("Should extract field with unique and indexed attributes")
        void shouldExtractFieldWithUniqueAndIndexed() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Customer",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    
                    @ExerisDomain(module = "crm", path = "/customers")
                    public class Customer { private java.util.UUID id;
                        
                        @Field(label = "Email", required = true, unique = true, indexed = true)
                        private String email;
                        
                        @Field(label = "Account Number", sortable = true, filterable = true)
                        private String accountNumber;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Customer.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"Customer\"")
                    .contains("\"packageName\" : \"com.example\"");
        }

        @Test
        @DisplayName("Should extract @Field.dataType into FieldMetadata.dataType (Wave 1A)")
        void shouldExtractFieldDataType() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Invoice",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "billing", path = "/invoices")
                    public class Invoice { private java.util.UUID id;

                        @Field(label = "Amount", dataType = "currency")
                        private java.math.BigDecimal amount;

                        @Field(label = "Reference")
                        private String reference;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Invoice.json");
            assertThat(metadataFile).isPresent();

            ObjectMapper mapper = new ObjectMapper()
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
            DomainMetadata dm = mapper.readValue(readContent(metadataFile.get()), DomainMetadata.class);

            // The annotated dataType is propagated…
            assertThat(dm.findField("amount")).get()
                    .extracting("dataType").isEqualTo("currency");
            // …and a field without dataType keeps it null (blank -> null in the builder).
            assertThat(dm.findField("reference")).get()
                    .extracting("dataType").isNull();
        }
    }

    @Nested
    @DisplayName("1.1.2 Saga Annotation Processing")
    class SagaAnnotationTests {

        @Test
        @DisplayName("Should extract Saga metadata with steps")
        void shouldExtractSagaWithSteps() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderCreationSaga",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;
                    
                    @Saga(name = "OrderCreationSaga", timeout = "PT30M", maxRetries = 3)
                    public class OrderCreationSaga {
                        
                        @SagaStep(order = 1, name = "validateOrder", service = "order-service", command = "ValidateOrderCommand", compensation = "CancelValidationCommand")
                        public void step1() {}
                        public void CancelValidationCommand() {}
                        
                        @SagaStep(order = 2, name = "reserveInventory", service = "inventory-service", command = "ReserveInventoryCommand", compensation = "ReleaseInventoryCommand")
                        public void step2() {}
                        public void ReleaseInventoryCommand() {}
                        
                        @SagaStep(order = 3, name = "processPayment", service = "payment-service", command = "ProcessPaymentCommand", compensation = "RefundPaymentCommand")
                        public void step3() {}
                        public void RefundPaymentCommand() {}
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/OrderCreationSaga.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("OrderCreationSaga")
                    .contains("\"saga\" : true");
        }

        @Test
        @DisplayName("T56: a repeated @SagaStep contributes its steps instead of vanishing")
        void repeatedSagaStepIsExtracted() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.CheckoutSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "CheckoutSaga")
                    public class CheckoutSaga {

                        // Repeated on ONE method: javac replaces both with the synthesised
                        // @SagaSteps container and leaves no direct @SagaStep mirror behind.
                        @SagaStep(order = 1, name = "reserve", service = "stock", command = "Reserve")
                        @SagaStep(order = 2, name = "charge", service = "billing", command = "Charge")
                        public void bothHalves() {}

                        @SagaStep(order = 3, name = "notify", service = "mail", command = "Notify")
                        public void notifyCustomer() {}
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/CheckoutSaga.json").orElseThrow());

            // The first two are repeats. A lookup that matched only the exact type
            // eu.exeris.sdk.annotation.SagaStep, which a synthesised container does not present,
            // would drop them, and the emitted flow would be short by two steps with no diagnostic.
            assertThat(metadata)
                    .contains("\"reserve\"")
                    .contains("\"charge\"")
                    .contains("\"notify\"");
        }

        @Test
        @DisplayName("T56: the container and a standalone step on the same class do not double-count")
        void repeatedAndStandaloneStepsAreEachCountedOnce() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.CheckoutSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "CheckoutSaga")
                    public class CheckoutSaga {

                        @SagaStep(order = 1, name = "reserve", service = "stock", command = "Reserve")
                        @SagaStep(order = 2, name = "charge", service = "billing", command = "Charge")
                        public void bothHalves() {}

                        @SagaStep(order = 3, name = "notify", service = "mail", command = "Notify")
                        public void notifyCustomer() {}
                    }
                    """
            );

            String metadata = readContent(compileWithProcessor(source).generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/CheckoutSaga.json").orElseThrow());

            // The probe has to be a REPEATED step, not the standalone one. Reading both the direct
            // mirror and the container is the fix, so a javac that presented both shapes for one
            // annotation type would emit `reserve` and `charge` twice each — `notify` arrives
            // through the direct mirror either way and would stay at one, proving nothing. Raised
            // in review of this PR: the first version of this test asserted on `notify`.
            assertThat(metadata.split("\"reserve\"", -1))
                    .as("the first repeated step, once")
                    .hasSize(2);
            assertThat(metadata.split("\"charge\"", -1))
                    .as("the second repeated step, once")
                    .hasSize(2);
        }

        @Test
        @DisplayName("T55: @Saga.version reaches the metadata instead of always reporting 1")
        void sagaVersionIsExtracted() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.CheckoutSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "CheckoutSaga", version = 3)
                    public class CheckoutSaga {

                        @SagaStep(order = 1, name = "reserve", service = "stock", command = "Reserve")
                        public void reserve() {}
                    }
                    """
            );

            String metadata = readContent(compileWithProcessor(source).generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/CheckoutSaga.json").orElseThrow());

            // SagaMetadata declares `int version` defaulting to 1, and nothing set it — so a
            // document that said version 1 sat next to a source that said 3. This corrects an
            // existing field rather than adding one.
            assertThat(metadata).contains("\"version\" : 3");
        }

        @Test
        @DisplayName("Should extract Saga with compensation")
        void shouldExtractSagaWithCompensation() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.PaymentSaga",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;
                    
                    @Saga(name = "PaymentSaga")
                    public class PaymentSaga {
                        
                        @SagaStep(order = 1, name = "chargeCard", service = "payment-service", command = "ChargeCardCommand", compensation = "RefundCommand", parallel = false)
                        public void chargeStep() {}
                        public void RefundCommand() {}
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/PaymentSaga.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("PaymentSaga")
                    .contains("\"saga\" : true");
        }

        @Test
        @DisplayName("a compensation method not found on host type is refused with EXT-PROC-1025")
        void compensationMethodNotFoundRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga")
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "reserve", service = "svc", command = "cmd",
                                compensation = "missingRollback")
                        public void reserve() {}
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining("[Exeris] EXT-PROC-1025: @SagaStep(compensation = \"missingRollback\")");
        }

        @Test
        @DisplayName("a compensation naming a saga step is refused with EXT-PROC-1029")
        void compensationNamingAStepRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga")
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "reserve", service = "svc", command = "cmd")
                        public void reserve() {}

                        @SagaStep(order = 2, name = "charge", service = "svc", command = "cmd",
                                compensation = "reserve")
                        public void charge() {}
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining("[Exeris] EXT-PROC-1029: @SagaStep(compensation = \"reserve\")");
        }

        @Test
        @DisplayName("two steps may name one compensation method")
        void sharedCompensationAccepted() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga")
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "reserve", service = "svc", command = "cmd",
                                compensation = "rollback")
                        public void reserve() {}

                        @SagaStep(order = 2, name = "charge", service = "svc", command = "cmd",
                                compensation = "rollback")
                        public void charge() {}

                        public void rollback() {}
                    }
                    """);
            assertThat(compileWithProcessor(source)).succeeded();
        }

        @Test
        @DisplayName("an order sequence not starting at 1 is refused with EXT-PROC-1028")
        void orderNotStartingAtOneRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga")
                    public class OrderSaga {
                        @SagaStep(order = 0, name = "reserve", service = "svc", command = "cmd")
                        public void reserve() {}
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1028: @SagaStep(order = 0)");
        }

        @Test
        @DisplayName("a duplicate order among steps not all parallel is refused with EXT-PROC-1026")
        void duplicateOrderNonParallelRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga")
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "reserve", service = "svc", command = "cmd")
                        public void reserve() {}
                        @SagaStep(order = 1, name = "charge", service = "svc", command = "cmd")
                        public void charge() {}
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1026: @SagaStep(order = 1)");
        }

        @Test
        @DisplayName("a gap in order sequence is refused with EXT-PROC-1027")
        void orderGapRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga")
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "reserve", service = "svc", command = "cmd")
                        public void reserve() {}
                        @SagaStep(order = 3, name = "ship", service = "svc", command = "cmd")
                        public void ship() {}
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1027: @SagaStep(order = 3)");
        }

        @Test
        @DisplayName("deprecated trigger constants are read as replacements with warning EXT-PROC-1109")
        void deprecatedTriggerConstantWarned() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga", trigger = @Saga.SagaTrigger(
                            type = Saga.SagaTrigger.TriggerType.COMMAND))
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                        public void run() {}
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningContaining("[Exeris] EXT-PROC-1109: @Saga.SagaTrigger(type = COMMAND)");

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/OrderSaga.json").orElseThrow());
            assertThat(metadata).contains("\"type\" : \"MANUAL\"");
        }

        @Test
        @DisplayName("a SCHEDULED trigger is refused with EXT-PROC-1036, and so is its deprecated constant")
        void scheduledTriggerRefused() {
            for (String constant : List.of("SCHEDULED", "SCHEDULE")) {
                Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                        "com.example.OrderSaga",
                        """
                        package com.example;

                        import eu.exeris.sdk.annotation.Saga;
                        import eu.exeris.sdk.annotation.SagaStep;

                        @Saga(name = "OrderSaga", trigger = @Saga.SagaTrigger(
                                type = Saga.SagaTrigger.TriggerType.%s, schedule = "0 0 * * *"))
                        public class OrderSaga {
                            @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                            public void run() {}
                        }
                        """.formatted(constant)));

                assertThat(compilation).failed();
                assertThat(compilation).hadErrorContaining("EXT-PROC-1036");
                assertThat(compilation).hadErrorContaining("kernel ADR-057 Amendment A1");
            }
        }

        @Test
        @DisplayName("an EVENT trigger that sets none of source, sourceName and topic is refused with EXT-PROC-1038")
        void eventTriggerNamingNothingRefused() {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga", trigger = @Saga.SagaTrigger(
                            type = Saga.SagaTrigger.TriggerType.EVENT))
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                        public void run() {}
                    }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(
                    "EXT-PROC-1038: An EVENT trigger names no event: set source, sourceName or topic to a "
                            + "@DomainEvent declared in this build.");
        }

        @Test
        @DisplayName("an EVENT trigger that sets only a topic is accepted and its topic is written")
        void eventTriggerNamedByTopicAlone() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga", trigger = @Saga.SagaTrigger(
                            type = Saga.SagaTrigger.TriggerType.EVENT, topic = "orders.placed"))
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                        public void run() {}
                    }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            assertThat(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/OrderSaga.json").orElseThrow()))
                    .contains("\"topic\" : \"orders.placed\"")
                    .doesNotContain("\"source\"");
        }

        @Test
        @DisplayName("an EVENT trigger names its event by sourceName as well as by source")
        void eventTriggerNamedBySourceName() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga", trigger = @Saga.SagaTrigger(
                            type = Saga.SagaTrigger.TriggerType.EVENT, sourceName = "OrderPlacedEvent"))
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                        public void run() {}
                    }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            assertThat(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/OrderSaga.json").orElseThrow()))
                    .contains("\"source\" : \"OrderPlacedEvent\"");
        }

        @Test
        @DisplayName("an API trigger on a @Saga type without @ExerisDomain is refused with EXT-PROC-1037")
        void apiTriggerOnAStandaloneSagaRefused() {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga", trigger = @Saga.SagaTrigger(
                            type = Saga.SagaTrigger.TriggerType.API))
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                        public void run() {}
                    }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("EXT-PROC-1037: An API trigger on a @Saga type without");
        }

        private static JavaFileObject apiSagaOnAnEntity(String triggerAttributes) {
            return JavaFileObjects.forSourceString(
                    "com.example.domain.Order",
                    """
                    package com.example.domain;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Saga(name = "OrderFulfilment", trigger = @Saga.SagaTrigger(
                            type = Saga.SagaTrigger.TriggerType.API%s))
                    public class Order {
                        private java.util.UUID id;

                        @SagaStep(order = 1, name = "run", service = "svc", command = "cmd")
                        public void run() {}
                    }
                    """.formatted(triggerAttributes));
        }

        @Test
        @DisplayName("an API trigger on an entity is accepted without a diagnostic")
        void apiTriggerOnAnEntityAccepted() {
            assertThat(compileWithProcessor(apiSagaOnAnEntity(""))).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("an API trigger's httpPath and a non-POST httpMethod warn with EXT-PROC-1111")
        void apiTriggerRouteAttributesWarned() {
            Compilation compilation = compileWithProcessor(
                    apiSagaOnAnEntity(", httpPath = \"/start\", httpMethod = \"PUT\""));

            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningContaining(
                    "EXT-PROC-1111: @Saga.SagaTrigger.httpPath is not carried to the generated application");
            assertThat(compilation).hadWarningContaining(
                    "EXT-PROC-1111: @Saga.SagaTrigger.httpMethod is not carried to the generated application");
        }

        @Test
        @DisplayName("an API trigger's httpMethod = POST is the route and does not warn")
        void apiTriggerPostMethodNotWarned() {
            assertThat(compileWithProcessor(apiSagaOnAnEntity(", httpMethod = \"POST\"")))
                    .succeededWithoutWarnings();
        }

        @Test
        @DisplayName("-Aexeris.strict reports every trigger attribute no emitter reads")
        void strictReportsTheTriggerAttributesNothingReads() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(apiSagaOnAnEntity(", topic = \"t\", sourcePattern = \"p\", consumerGroup = \"g\","
                            + " filter = \"f\", startPosition = Saga.SagaTrigger.StartPosition.EARLIEST,"
                            + " httpPath = \"/start\", httpMethod = \"PUT\", schedule = \"0 0 * * *\""));

            assertThat(compilation).succeeded();
            for (String attribute : List.of("sourcePattern", "consumerGroup", "filter",
                    "startPosition", "httpPath", "httpMethod", "schedule")) {
                assertThat(compilation).hadWarningContaining(
                        "@SagaTrigger." + attribute + " is set but no code generator consumes it");
            }
            assertThat(compilation.warnings()).extracting(d -> d.getMessage(null))
                    .noneMatch(message -> message.contains("@SagaTrigger.topic"));
        }

        @Test
        @DisplayName("trigger and compensation components are extracted onto SagaMetadata")
        void triggerAndCompensationComponentsExtracted() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(
                            name = "OrderSaga",
                            compensationTimeout = "PT5M",
                            compensationMaxRetries = 2,
                            compensationRetryDelay = "PT10S",
                            continueCompensationOnFailure = true,
                            compensationDlq = "order.compensation.dlq",
                            compensationFailureHandler = OrderSaga.Handler.class,
                            manualInterventionOnCompensationFailure = false,
                            trigger = @Saga.SagaTrigger(
                                    type = Saga.SagaTrigger.TriggerType.EVENT,
                                    source = OrderSaga.Event.class,
                                    topic = "order.events"
                            )
                    )
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "reserve", service = "svc", command = "cmd",
                                compensation = "release")
                        public void reserve() {}
                        public void release() {}

                        public static class Handler {}
                        public static class Event {}
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/OrderSaga.json").orElseThrow());
            assertThat(metadata)
                    .contains("\"compensationTimeout\" : \"PT5M\"")
                    .contains("\"compensationMaxRetries\" : 2")
                    .contains("\"compensationRetryDelay\" : \"PT10S\"")
                    .contains("\"continueCompensationOnFailure\" : true")
                    .contains("\"compensationDlq\" : \"order.compensation.dlq\"")
                    .contains("\"compensationFailureHandler\" : \"com.example.OrderSaga.Handler\"")
                    .contains("\"manualInterventionOnCompensationFailure\" : false")
                    .contains("\"type\" : \"EVENT\"")
                    .contains("\"source\" : \"com.example.OrderSaga.Event\"")
                    .contains("\"topic\" : \"order.events\"");
        }
    }

    @Nested
    @DisplayName("1.1.3 Relationship & Graph Edge Processing")
    class RelationshipAndGraphTests {

        @Test
        @DisplayName("T57: @GraphEdge reaches graph.edges() instead of an always-empty list")
        void graphEdgesAreExtracted() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Graph(nodeClass = "Order", syncToGraph = true)
                    public class Order { private java.util.UUID id;
                        @GraphEdge(type = "OWNED_BY", targetLabel = "User")
                        private String ownerId;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode edges = readMetadataRoot(compilation, "Order").path("graphMetadata").path("edges");

            // GraphMetadata was built as `new GraphMetadata(label, null, List.of(), List.of())` —
            // the edge list was a literal empty, so KernelGraphSyncGenerator, which iterates
            // graph.edges() to emit one GraphEdgeDescriptor apiece, had nothing to iterate in any
            // build. Consumer ready, producer absent.
            assertThat(edges).hasSize(1);
            assertThat(edges.get(0).path("name").asText()).isEqualTo("ownerId");
            assertThat(edges.get(0).path("targetLabel").asText()).isEqualTo("User");
            assertThat(edges.get(0).path("relationType").asText()).isEqualTo("OWNED_BY");
        }

        @Test
        @DisplayName("graph properties are empty when undeclared; queries are absent")
        void graphPropertiesAreEmptyWhenUndeclaredAndQueriesAreNotCarried() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Graph(nodeClass = "Order")
                    public class Order {
                        private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode graph = readMetadataRoot(compilation, "Order").path("graphMetadata");

            assertThat(graph.path("label").asText()).isEqualTo("Order");
            assertThat(graph.has("edges")).isTrue();
            assertThat(graph.path("properties").isArray()).isTrue();
            assertThat(graph.path("properties").isEmpty()).isTrue();
            assertThat(graph.has("queries")).as("queries").isFalse();
        }

        @Test
        @DisplayName("T57: the target class supplies the label when targetLabel is not written")
        void graphEdgeTargetClassSuppliesTheLabel() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Graph(nodeClass = "Order")
                    public class Order { private java.util.UUID id;
                        // The obvious way to write an edge, and the one that used to produce a
                        // descriptor pointing at the generator's "Node" fallback: GraphEdgeMetadata
                        // holds one label, the annotation offers three ways to name a target.
                        @GraphEdge(type = "OWNED_BY", target = User.class)
                        private String ownerId;
                    }

                    class User {}
                    """
            );

            JsonNode edges = readMetadataRoot(compileWithProcessor(source), "Order")
                    .path("graphMetadata").path("edges");

            assertThat(edges).hasSize(1);
            assertThat(edges.get(0).path("targetLabel").asText()).isEqualTo("User");
        }

        @Test
        @DisplayName("two @GraphEdge on one field are extracted with distinct identities and shared field")
        void repeatedGraphEdgeOnOneFieldIsExtracted() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Graph(nodeClass = "Order")
                    public class Order { private java.util.UUID id;
                        @GraphEdge(type = "OWNED_BY", targetLabel = "User")
                        @GraphEdge(type = "BILLED_TO", targetLabel = "Account")
                        private String partyId;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode edges = readMetadataRoot(compilation, "Order")
                    .path("graphMetadata").path("edges");

            assertThat(edges).hasSize(2);
            assertThat(edges.get(0).path("name").asText()).isEqualTo("partyIdOwnedBy");
            assertThat(edges.get(0).path("targetLabel").asText()).isEqualTo("User");
            assertThat(edges.get(0).path("relationType").asText()).isEqualTo("OWNED_BY");
            assertThat(edges.get(0).path("field").asText()).isEqualTo("partyId");

            assertThat(edges.get(1).path("name").asText()).isEqualTo("partyIdBilledTo");
            assertThat(edges.get(1).path("targetLabel").asText()).isEqualTo("Account");
            assertThat(edges.get(1).path("relationType").asText()).isEqualTo("BILLED_TO");
            assertThat(edges.get(1).path("field").asText()).isEqualTo("partyId");
        }

        @Test
        @DisplayName("a direct @GraphEdge beside a hand-written @GraphEdges container extracts both edges")
        void directGraphEdgeBesideContainerIsExtracted() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "parity.EdgesMixed",
                    """
                    package parity;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;
                    import eu.exeris.sdk.annotation.GraphEdges;
                    import java.util.UUID;

                    @ExerisDomain(module = "m", path = "/p")
                    @Graph
                    public class EdgesMixed { private java.util.UUID id;
                        @GraphEdge(type = "DIRECT")
                        @GraphEdges({@GraphEdge(type = "CONTAINED")})
                        private UUID mixed;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode edges = readMetadataRoot(compilation, "EdgesMixed")
                    .path("graphMetadata").path("edges");

            assertThat(edges).hasSize(2);
            assertThat(edges.get(0).path("name").asText()).isEqualTo("mixedDirect");
            assertThat(edges.get(0).path("relationType").asText()).isEqualTo("DIRECT");
            assertThat(edges.get(0).path("field").asText()).isEqualTo("mixed");

            assertThat(edges.get(1).path("name").asText()).isEqualTo("mixedContained");
            assertThat(edges.get(1).path("relationType").asText()).isEqualTo("CONTAINED");
            assertThat(edges.get(1).path("field").asText()).isEqualTo("mixed");
        }

        @Test
        @DisplayName("extracts all eight 0.13 GraphEdgeMetadata components when declared")
        void extractsAllGraphEdgeMetadataComponents() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.SocialLink",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;
                    import java.util.UUID;

                    @ExerisDomain(module = "social", path = "/links")
                    @Graph
                    public class SocialLink {
                        private UUID id;

                        @GraphEdge(
                                type = "FOLLOWS",
                                targetLabel = "User",
                                direction = GraphEdge.Direction.INCOMING,
                                bidirectional = true,
                                inverseType = "FOLLOWED_BY",
                                description = "Follows connection",
                                weighted = true,
                                weightField = "strength",
                                staticWeight = 2.5
                        )
                        private UUID targetUser;

                        private Double strength;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode edges = readMetadataRoot(compilation, "SocialLink")
                    .path("graphMetadata").path("edges");

            assertThat(edges).hasSize(1);
            JsonNode edge = edges.get(0);
            assertThat(edge.path("name").asText()).isEqualTo("targetUser");
            assertThat(edge.path("targetLabel").asText()).isEqualTo("User");
            assertThat(edge.path("relationType").asText()).isEqualTo("FOLLOWS");
            assertThat(edge.has("field")).isFalse(); // field == name is omitted from JSON
            assertThat(edge.path("direction").asText()).isEqualTo("INCOMING");
            assertThat(edge.path("bidirectional").asBoolean()).isTrue();
            assertThat(edge.path("inverseType").asText()).isEqualTo("FOLLOWED_BY");
            assertThat(edge.path("description").asText()).isEqualTo("Follows connection");
            assertThat(edge.path("weighted").asBoolean()).isTrue();
            assertThat(edge.path("weightField").asText()).isEqualTo("strength");
            assertThat(edge.path("staticWeight").asDouble()).isEqualTo(2.5);
        }

        @Test
        @DisplayName("preserves declared false and zero values in GraphEdgeMetadata")
        void preservesFalseAndZeroValuesInGraphEdge() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.ZeroLink",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;
                    import java.util.UUID;

                    @ExerisDomain(module = "social", path = "/zero-links")
                    @Graph
                    public class ZeroLink {
                        private UUID id;

                        @GraphEdge(
                                type = "CONNECTED",
                                targetLabel = "Node",
                                bidirectional = false,
                                weighted = false,
                                staticWeight = 0.0
                        )
                        private UUID targetNode;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode edges = readMetadataRoot(compilation, "ZeroLink")
                    .path("graphMetadata").path("edges");

            assertThat(edges).hasSize(1);
            JsonNode edge = edges.get(0);
            assertThat(edge.path("bidirectional").asBoolean()).isFalse();
            assertThat(edge.path("weighted").asBoolean()).isFalse();
            assertThat(edge.path("staticWeight").asDouble()).isEqualTo(0.0);
        }

        @TempDir
        Path tempDir;

        private String metadataWrittenDespiteErrors(JavaFileObject source, String entity, Path out)
                throws IOException {
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
                files.setLocationFromPaths(StandardLocation.CLASS_OUTPUT, List.of(out));
                JavaCompiler.CompilationTask task = compiler.getTask(null, files,
                        diagnostic -> { },
                        List.of("-proc:only", METADATA_ONLY, "-classpath", System.getProperty("java.class.path")),
                        null, List.of(source));
                task.setProcessors(List.of(new ExerisDomainProcessor()));
                task.call();
            }
            return Files.readString(out.resolve("exeris-metadata").resolve(entity + ".json"));
        }

        @Test
        @DisplayName("a hand-written @GraphEdges holding one edge extracts that edge")
        void singleElementContainerExtractsOneEdge() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;
                    import eu.exeris.sdk.annotation.GraphEdges;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Graph(nodeClass = "Order")
                    public class Order { private java.util.UUID id;
                        @GraphEdges({@GraphEdge(type = "OWNED_BY", targetLabel = "User")})
                        private String ownerId;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode edges = readMetadataRoot(compilation, "Order").path("graphMetadata").path("edges");
            assertThat(edges).hasSize(1);
            assertThat(edges.get(0).path("name").asText()).isEqualTo("ownerId");
            assertThat(edges.get(0).path("relationType").asText()).isEqualTo("OWNED_BY");
        }

        @Test
        @DisplayName("T57: an entity declaring no edge yields an empty list, never null")
        void graphWithoutEdgesYieldsAnEmptyList() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Graph(nodeClass = "Order")
                    public class Order { private java.util.UUID id;
                        private String reference;
                    }
                    """
            );

            JsonNode graph = readMetadataRoot(compileWithProcessor(source), "Order").path("graphMetadata");

            // KernelGraphSyncGenerator guards with `edges() != null && !isEmpty()`. Empty keeps
            // that guard on its documented path; null would rely on the first half of it.
            assertThat(graph.path("edges").isArray()).isTrue();
            assertThat(graph.path("edges")).isEmpty();
        }

        @Test
        @DisplayName("Should extract @Relationship metadata")
        void shouldExtractRelationshipMetadata() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Invoice",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Relationship;
                    import eu.exeris.sdk.annotation.Field;
                    import java.util.List;
                    
                    @ExerisDomain(module = "billing", path = "/invoices")
                    public class Invoice { private java.util.UUID id;
                        
                        @Field(label = "Invoice Number", required = true)
                        private String invoiceNumber;
                        
                        @Field(label = "Customer")
                        @Relationship(targetEntity = Object.class, displayField = "name")
                        private Object customer;
                        
                        @Field(label = "Items")
                        @Relationship(targetEntity = Object.class, displayField = "name")
                        private List<Object> items;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Invoice.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"Invoice\"")
                    .contains("\"relationships\"");
        }

        @Test
        @DisplayName("@Relationship.relationshipType reaches the metadata — a ONE_TO_MANY side "
                + "must not be recorded as MANY_TO_ONE")
        void shouldExtractRelationshipType() throws IOException {
            // Regression: the extraction read an attribute named `type`, which the SDK
            // annotation does not have (it declares `relationshipType`). Every relationship
            // therefore kept the builder default MANY_TO_ONE, and since the Flyway, repository,
            // service and FK-constraint emitters all gate on MANY_TO_ONE, the collection side of
            // a relationship was getting an FK column, an index, a FOREIGN KEY constraint and a
            // findBy…Id finder that belong to the owning side.
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Relationship;
                    import eu.exeris.sdk.annotation.Relationship.RelationshipType;
                    import java.util.List;
                    import java.util.UUID;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;

                        @Relationship(targetEntity = Object.class, displayField = "name",
                                relationshipType = RelationshipType.ONE_TO_MANY)
                        private List<Object> items;

                        // No relationshipType written: the annotation default (MANY_TO_ONE) and
                        // the AST default agree, so the owning side still resolves correctly.
                        @Relationship(targetEntity = Object.class, displayField = "name")
                        private UUID customerId;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow());
            assertThat(metadata)
                    .contains("\"name\" : \"items\"")
                    .contains("\"type\" : \"ONE_TO_MANY\"")
                    .contains("\"name\" : \"customerId\"")
                    .contains("\"type\" : \"MANY_TO_ONE\"");
        }

        @Test
        @DisplayName("@Relationship cascade flags map onto the AST CascadeType the FK emitter reads")
        void shouldExtractCascadeFlags() throws IOException {
            // deletePolicy() reads ALL/REMOVE as ON DELETE CASCADE; neither flag was extracted
            // before, so every generated FOREIGN KEY was RESTRICT regardless of the annotation.
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Relationship;
                    import java.util.UUID;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;

                        @Relationship(targetEntity = Object.class, displayField = "name",
                                cascadeDelete = true)
                        private UUID customerId;

                        @Relationship(targetEntity = Object.class, displayField = "name",
                                cascadeDelete = true, cascadeUpdate = true)
                        private UUID warehouseId;

                        @Relationship(targetEntity = Object.class, displayField = "name",
                                cascadeUpdate = true)
                        private UUID carrierId;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow());
            assertThat(metadata)
                    .contains("\"cascade\" : \"REMOVE\"")
                    .contains("\"cascade\" : \"ALL\"")
                    // cascadeUpdate alone must NOT become a delete cascade — MERGE is outside
                    // deletePolicy()'s CASCADE set, so that FK stays RESTRICT.
                    .contains("\"cascade\" : \"MERGE\"");
        }

        @Test
        @DisplayName("T4: @Relationship.targetEntity wins over the field's Java type")
        void shouldHonourExplicitTargetEntityOverFieldType() throws IOException {
            JavaFileObject customer = JavaFileObjects.forSourceString(
                    "com.example.Customer",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "billing", path = "/customers")
                    public class Customer { private java.util.UUID id;
                        @Field(label = "Name")
                        private String name;
                    }
                    """
            );
            JavaFileObject order = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Relationship;
                    import java.util.UUID;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;

                        // Explicit-UUID-FK style: the field type is UUID, but the
                        // relationship targets Customer — targetEntity must win.
                        @Relationship(targetEntity = Customer.class, displayField = "name")
                        private UUID customerId;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(customer, order);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Order.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            // targetEntity resolves to the explicit Customer.class, not the UUID field
            // type. (The customerId field itself is legitimately UUID-typed — we assert
            // only that the relationship *target* is not derived from it.)
            assertThat(metadata)
                    .contains("\"targetEntity\" : \"Customer\"")
                    .doesNotContain("\"targetEntity\" : \"UUID\"")
                    .doesNotContain("\"targetEntity\" : \"java.util.UUID\"");
        }

        @Test
        @DisplayName("Should extract @Graph and @GraphEdge metadata")
        void shouldExtractGraphEdgeMetadata() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Person",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;
                    
                    @ExerisDomain(module = "social", path = "/persons")
                    @Graph(nodeClass = "Person", syncToGraph = true)
                    public class Person { private java.util.UUID id;
                        
                        @Field(label = "Name", required = true)
                        private String name;
                        
                        @GraphEdge(type = "KNOWS", target = Person.class)
                        private Object friends;
                        
                        @GraphEdge(type = "WORKS_AT", target = Object.class)
                        private Object employer;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Person.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"Person\"")
                    .contains("\"graphMetadata\"");
        }
    }

    @Nested
    @DisplayName("1.1.4 Domain Entity Configuration")
    class DomainEntityConfigTests {

        @Test
        @DisplayName("Should extract @ExerisDomain attributes")
        void shouldExtractDomainAttributes() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Product",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    
                    @ExerisDomain(
                        module = "inventory",
                        path = "/products",
                        description = "Product entity",
                        softDelete = true,
                        audited = true
                    )
                    public class Product { private java.util.UUID id; }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Product.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"Product\"")
                    .contains("\"softDelete\" : true")
                    .contains("\"audited\" : true");
        }

        @Test
        @DisplayName("Should extract EventSourced configuration")
        void shouldExtractEventSourcedConfig() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.EventSourced;
                    
                    @ExerisDomain(module = "banking", path = "/accounts")
                    @EventSourced(streamPrefix = "Account", snapshotThreshold = 50)
                    public class Account { private java.util.UUID id; }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Account.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"Account\"")
                    .contains("\"eventSourced\"")
                    .contains("\"enabled\" : true");
        }

        @Test
        @DisplayName("Should extract InternalApi configuration")
        void shouldExtractInternalApiConfig() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.AuditLog",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.InternalApi;
                    
                    @ExerisDomain(module = "system", path = "/audit-logs")
                    @InternalApi(consumers = {"admin-service"}, rateLimit = 100)
                    public class AuditLog { private java.util.UUID id; }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/AuditLog.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"AuditLog\"")
                    .contains("\"internalApi\"");
        }
    }

    @Nested
    @DisplayName("1.1.5 Action Processing")
    class ActionProcessingTests {

        @Test
        @DisplayName("Should extract @Action with parameters")
        void shouldExtractActionWithParameters() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;
                    
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    
                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        
                        @Action(name = "cancel", label = "Cancel Order", path = "/{id}/cancel")
                        public void cancel(@ActionParam(label = "Reason", required = true) String reason) {}
                        
                        @Action(name = "ship", label = "Ship Order", path = "/{id}/ship", async = true)
                        public void ship(@ActionParam(label = "Tracking Number") String trackingNumber) {}
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Order.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"entityName\" : \"Order\"")
                    .contains("\"actions\"")
                    .contains("\"module\" : \"sales\"");
        }

        @Test
        @DisplayName("action resultType extracts void, entity, nested type, generic, primitive, and strips type-use annotations")
        void actionResultTypeForms() throws IOException {
            JavaFileObject markerSource = JavaFileObjects.forSourceString(
                    "com.example.Marker",
                    """
                    package com.example;

                    import java.lang.annotation.ElementType;
                    import java.lang.annotation.Target;

                    @Target(ElementType.TYPE_USE)
                    public @interface Marker {}
                    """
            );
            JavaFileObject customerSource = JavaFileObjects.forSourceString(
                    "com.example.Customer",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/customers")
                    public class Customer {
                        private java.util.UUID id;
                    }
                    """
            );
            JavaFileObject orderSource = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import java.util.List;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        private java.util.UUID id;

                        public record Receipt(String ref) {}

                        @Action(name = "submit", label = "Submit")
                        public void submit() {}

                        @Action(name = "customer", label = "Customer")
                        public Customer customer() { return null; }

                        @Action(name = "receipt", label = "Receipt")
                        public Receipt receipt() { return null; }

                        @Action(name = "receipts", label = "Receipts")
                        public List<Receipt> receipts() { return null; }

                        @Action(name = "lineCount", label = "Line count")
                        public int lineCount() { return 0; }

                        @Action(name = "annotated", label = "Annotated")
                        public @Marker String annotated() { return null; }

                        @Action(name = "annotatedNested", label = "Annotated Nested")
                        public List<@Marker Receipt> annotatedNested() { return null; }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(markerSource, customerSource, orderSource);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Order.json"
            );
            assertThat(metadataFile).isPresent();

            JsonNode actions = new ObjectMapper().readTree(readContent(metadataFile.get())).path("actions");
            Map<String, String> resultTypes = new HashMap<>();
            for (JsonNode action : actions) {
                resultTypes.put(action.path("name").asText(), action.path("resultType").asText());
            }

            assertThat(resultTypes)
                    .containsEntry("submit", "void")
                    .containsEntry("customer", "com.example.Customer")
                    .containsEntry("receipt", "com.example.Order.Receipt")
                    .containsEntry("receipts", "java.util.List<com.example.Order.Receipt>")
                    .containsEntry("lineCount", "int")
                    .containsEntry("annotated", "java.lang.String")
                    .containsEntry("annotatedNested", "java.util.List<com.example.Order.Receipt>");
        }

        @Test
        @DisplayName("T3: action identity is @Action(name=…), not the method name")
        void shouldUseActionNameAttributeOverMethodName() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Squad",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;

                    @ExerisDomain(module = "tactics", path = "/squads")
                    public class Squad { private java.util.UUID id;

                        // Bean-setter-shaped method: its simple name would collide with
                        // the generated setter — the action must be identified by `name`.
                        @Action(name = "assign-formation", label = "Assign Formation", path = "/{id}/assign-formation")
                        public void setFormation(@ActionParam(label = "Formation") String formation) {}
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/Squad.json"
            );
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            // The action IDENTITY is @Action(name), never the method name (T3); but the
            // JVM method name is recorded separately as methodName so the T1 server-side
            // dispatch can invoke the actual aggregate method.
            assertThat(metadata)
                    .contains("\"name\" : \"assign-formation\"")
                    .contains("\"methodName\" : \"setFormation\"");
        }

        @Test
        @DisplayName("a @QueryParam parameter of a type with no text conversion is refused with EXT-PROC-1022")
        void queryParamOfUnreadableTypeIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString("com.example.Drone", """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.QueryParam;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "tag", label = "Tag")
                        public void tag(@QueryParam("tags") java.util.List<String> tags,
                                        @QueryParam("since") java.time.Instant since) {
                        }
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1022: Entity 'Drone', action method 'tag': parameter 'tags'");
        }

        @Test
        @DisplayName("@ActionParam(name) that is not a Java name is refused with EXT-PROC-1024")
        void actionParamNameThatIsNotANameIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString("com.example.Drone", """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "plan", label = "Plan")
                        public void plan(@ActionParam(name = "start-date", label = "Start") String start) {
                        }
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1024: Parameter 'start': @ActionParam(name = \"start-date\") is not a Java name");
        }

        @Test
        @DisplayName("a @QueryParam parameter on a streaming action is refused with EXT-PROC-1023")
        void queryParamOnStreamingActionIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString("com.example.Drone", """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.QueryParam;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "track", label = "Track", streaming = true)
                        public void track(@QueryParam("q") String term) {
                        }
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1023: Entity 'Drone', action method 'track': parameter 'term'");
        }

        @Test
        @DisplayName("an unannotated parameter of an @Action method is refused with EXT-PROC-1020")
        void unannotatedParameterIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Drone",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "updateTelemetry", label = "Update battery telemetry")
                        public void updateBatteryTelemetry(int newPercentage) {
                        }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1020: Entity 'Drone', action method "
                    + "'updateBatteryTelemetry': parameter 'newPercentage' carries neither @ActionParam nor "
                    + "@QueryParam, so the generated handler could not pass it. "
                    + "Add @ActionParam(label = \"...\") or @QueryParam(\"key\").");
        }

        @Test
        @DisplayName("a fully annotated @Action method compiles")
        void fullyAnnotatedActionCompiles() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Drone",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "updateTelemetry", label = "Update battery telemetry")
                        public void updateBatteryTelemetry(@ActionParam(label = "Percentage") int newPercentage) {
                        }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("a zero-parameter @Action method compiles")
        void zeroParameterActionCompiles() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Drone",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "reboot", label = "Reboot")
                        public void reboot() {
                        }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("a mixed annotated and unannotated parameter list refuses only the unannotated parameter")
        void mixedParametersRefusesUnannotated() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Drone",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "navigate", label = "Navigate")
                        public void navigate(@ActionParam(label = "Heading") double heading, double speed) {
                        }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1020: Entity 'Drone', action method "
                    + "'navigate': parameter 'speed' carries neither @ActionParam nor "
                    + "@QueryParam, so the generated handler could not pass it. "
                    + "Add @ActionParam(label = \"...\") or @QueryParam(\"key\").");
        }

        @Test
        @DisplayName("overloaded action methods: annotated overload compiles while unannotated overload fails")
        void overloadedActionMethods() {
            JavaFileObject validOverload = JavaFileObjects.forSourceString(
                    "com.example.Drone",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "calibrate", label = "Calibrate")
                        public void calibrate() {
                        }

                        @Action(name = "calibrateLevel", label = "Calibrate Level")
                        public void calibrate(@ActionParam(label = "Level") int level) {
                        }
                    }
                    """
            );

            Compilation validCompilation = compileWithProcessor(validOverload);
            assertThat(validCompilation).succeededWithoutWarnings();

            JavaFileObject invalidOverload = JavaFileObjects.forSourceString(
                    "com.example.Drone",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "fleet", path = "/drones")
                    public class Drone {
                        private java.util.UUID id;

                        @Action(name = "calibrate", label = "Calibrate")
                        public void calibrate() {
                        }

                        @Action(name = "calibrateLevel", label = "Calibrate Level")
                        public void calibrate(int level) {
                        }
                    }
                    """
            );

            Compilation invalidCompilation = compileWithProcessor(invalidOverload);
            assertThat(invalidCompilation).failed();
            assertThat(invalidCompilation).hadErrorCount(1);
            assertThat(invalidCompilation).hadErrorContaining("[Exeris] EXT-PROC-1020: Entity 'Drone', action method "
                    + "'calibrate': parameter 'level' carries neither @ActionParam nor "
                    + "@QueryParam, so the generated handler could not pass it. "
                    + "Add @ActionParam(label = \"...\") or @QueryParam(\"key\").");
        }

        @Test
        @DisplayName("a parameter carrying @QueryParam alone compiles and extracts as QUERY parameter")
        void queryParamAloneCompilesAndExtracts() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.QueryParam;

                    @ExerisDomain(module = "core", path = "/accounts")
                    public class Account {
                        private java.util.UUID id;

                        @Action(name = "search", label = "Search")
                        public void search(@QueryParam("q") String query) {
                        }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
            JsonNode param = readMetadataRoot(compilation, "Account")
                    .path("actions").get(0).path("params").get(0);
            assertThat(param.path("name").asText()).isEqualTo("query");
            assertThat(param.path("type").asText()).isEqualTo("java.lang.String");
            assertThat(param.path("bindingSource").asText()).isEqualTo("QUERY");
            assertThat(param.path("queryKey").asText()).isEqualTo("q");
            assertThat(param.path("required").asBoolean()).isTrue();
        }

        @Test
        @DisplayName("@QueryParam with value attribute and non-default attributes")
        void queryParamExplicitValueAndDefaults() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.QueryParam;

                    @ExerisDomain(module = "core", path = "/accounts")
                    public class Account {
                        private java.util.UUID id;

                        @Action(name = "search", label = "Search")
                        public void search(
                                @QueryParam(value = "limit", required = false, defaultValue = "10",
                                        description = "Maximum results") int limit) {
                        }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
            JsonNode param = readMetadataRoot(compilation, "Account")
                    .path("actions").get(0).path("params").get(0);
            assertThat(param.path("name").asText()).isEqualTo("limit");
            assertThat(param.path("type").asText()).isEqualTo("int");
            assertThat(param.path("bindingSource").asText()).isEqualTo("QUERY");
            assertThat(param.hasNonNull("queryKey")).isFalse();
            assertThat(param.path("required").asBoolean()).isFalse();
            assertThat(param.path("defaultValue").asText()).isEqualTo("10");
            assertThat(param.path("description").asText()).isEqualTo("Maximum results");
        }

        @Test
        @DisplayName("both @ActionParam and @QueryParam: @ActionParam wins on precedence, binding is QUERY")
        void actionParamAndQueryParamPrecedence() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.QueryParam;

                    @ExerisDomain(module = "core", path = "/accounts")
                    public class Account {
                        private java.util.UUID id;

                        @Action(name = "filter", label = "Filter")
                        public void filter(
                                @ActionParam(name = "searchTerm", label = "Search Query", required = false,
                                        description = "Search filter", defaultValue = "active")
                                @QueryParam("q") String term) {
                        }
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
            JsonNode param = readMetadataRoot(compilation, "Account")
                    .path("actions").get(0).path("params").get(0);
            assertThat(param.path("name").asText()).isEqualTo("searchTerm");
            assertThat(param.path("displayName").asText()).isEqualTo("Search Query");
            assertThat(param.path("bindingSource").asText()).isEqualTo("QUERY");
            assertThat(param.path("queryKey").asText()).isEqualTo("q");
            assertThat(param.path("required").asBoolean()).isFalse();
            assertThat(param.path("defaultValue").asText()).isEqualTo("active");
            assertThat(param.path("description").asText()).isEqualTo("Search filter");
        }
    }

    @Nested
    @DisplayName("1.1.7 ADR-059 data-scope tier (dataScope supersedes tenantScoped)")
    class DataScopeTests {

        @Test
        @DisplayName("dataScope alone — extracted, no fallback warning")
        void canonicalDataScopeNoWarning() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.TENANT)
                    public class Item { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).contains("\"dataScope\" : \"TENANT\"");
        }

        @Test
        @DisplayName("UNSPECIFIED is not a tier — absent from the JSON, same as unwritten")
        void unspecifiedIsAbsentOnTheWire() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.UNSPECIFIED)
                    public class Item { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            // UNSPECIFIED exists only because an annotation attribute cannot
            // default to null; the AST expresses it as an absent field and has
            // no such constant. Writing it must not materialise anything, or a
            // reader would round-trip a tier the author never declared.
            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).doesNotContain("dataScope");
        }

        @Test
        @DisplayName("tenantScoped alone — read as a fallback, with a deprecation warning")
        void deprecatedTenantScopedWarnsAndCarriesOver() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "catalog", path = "/items", tenantScoped = true)
                    public class Item { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation)
                    .hadWarningContaining("@ExerisDomain.tenantScoped is deprecated for removal");
            assertThat(compilation)
                    .hadWarningContaining("tenantScoped = true → TENANT");

            // The boolean still reaches the AST — the fallback lives in
            // DomainMetadata.effectiveDataScope(), so a pre-0.10.0 baseline
            // reads back with the meaning it always had. No tier is invented.
            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).contains("\"tenantScoped\" : true");
            assertThat(metadata).doesNotContain("dataScope");
        }

        @Test
        @DisplayName("Agreeing pair — no warning, both flow through")
        void agreeingPairIsSilent() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.TENANT, tenantScoped = true)
                    public class Item { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata)
                    .contains("\"tenantScoped\" : true")
                    .contains("\"dataScope\" : \"TENANT\"");
        }

        @Test
        @DisplayName("Contradicting pair — build error, not a silent resolution")
        void contradictingPairIsRejected() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.GLOBAL, tenantScoped = true)
                    public class Item { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation)
                    .hadErrorContaining("contradict each other");
        }

        @ParameterizedTest(name = "tenantScoped = {0}")
        @ValueSource(booleans = {true, false})
        @DisplayName("UNIVERSE + any tenantScoped contradicts — the boolean cannot express the tier")
        void universeWithTenantScopedIsRejected(boolean tenantScoped) {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.UNIVERSE, tenantScoped = %s)
                    public class Item { private java.util.UUID id;
                    }
                    """.formatted(tenantScoped)
            );

            // The fallback mapping is total (true → TENANT, false → GLOBAL), so
            // no boolean value agrees with UNIVERSE. Declaring both is always a
            // contradiction — which is the point of the enum: the third tier is
            // exactly what the boolean could not say. Both values are exercised
            // because "any" in the display name is a claim, not a shorthand.
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("contradict each other");
            // The reserved-tier warning is suppressed on the error path — a
            // declaration that never reaches codegen should not also be told
            // what it would have emitted.
            assertThat(compilation).hadWarningCount(0);
        }

        /** A UNIVERSE entity whose body is {@code fields}, with the system annotations imported. */
        private JavaFileObject universeItem(String fields) {
            return JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;
                    import eu.exeris.sdk.annotation.system.SharedScope;
                    import eu.exeris.sdk.annotation.system.TenantId;
                    import java.util.UUID;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.UNIVERSE)
                    public class Item { private java.util.UUID id;
                    %s
                    }
                    """.formatted(fields));
        }

        @Test
        @DisplayName("T29 B: an owned UNIVERSE entity with a @SharedScope UUID compiles and carries the field")
        void ownedUniverseWithSharedScopeIsTranscribed() throws IOException {
            Compilation compilation = compileWithProcessor(universeItem("""
                        @TenantId private UUID ownerTenantId;
                        @SharedScope private UUID universeId;
                    """));

            // A UNIVERSE row is owned (kernel ADR-012 §4b.2): a shared-world row with no owner
            // cannot be written. This one names both columns, so it is transcribable and passes
            // silently.
            assertThat(compilation).succeededWithoutWarnings();
            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata)
                    .contains("\"dataScope\" : \"UNIVERSE\"")
                    .contains("\"tenantIdField\" : \"ownerTenantId\"")
                    .contains("\"sharedScopeField\" : \"universeId\"");
        }

        @Test
        @DisplayName("T29 B: a String shared-scope key and the canonical tenantId owner are accepted too")
        void stringSharedScopeWithCanonicalOwnerIsTranscribed() throws IOException {
            Compilation compilation = compileWithProcessor(universeItem("""
                        private UUID tenantId;
                        @SharedScope private String worldKey;
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata)
                    .contains("\"tenantIdField\" : \"tenantId\"")
                    .contains("\"sharedScopeField\" : \"worldKey\"");
        }

        @Test
        @DisplayName("T29 B: UNIVERSE with no @SharedScope field is refused — nothing would widen")
        void universeWithoutSharedScopeIsRefused() {
            Compilation compilation = compileWithProcessor(universeItem("""
                        private UUID tenantId;
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("needs a field marked @SharedScope");
            assertThat(compilation).hadErrorCount(1);
        }

        @Test
        @DisplayName("T29 B: UNIVERSE with no owner is refused at the declaration, citing ADR-012 §4b.2")
        void universeWithoutAnOwnerIsRefused() {
            Compilation compilation = compileWithProcessor(universeItem("""
                        @SharedScope private UUID universeId;
                    """));

            // The repository binds the owner's accessor, so an ownerless UNIVERSE entity would
            // fail with `cannot find symbol` inside generated code. The refusal names the missing
            // field and the kernel rule that makes it mandatory.
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("needs an owning tenant");
            assertThat(compilation).hadErrorContaining("no field 'tenantId'");
            assertThat(compilation).hadErrorContaining("ADR-012 §4b.2");
            assertThat(compilation).hadErrorCount(1);
        }

        @Test
        @DisplayName("T29 B: a @SharedScope field that is neither UUID nor String is refused")
        void sharedScopeOfAnotherTypeIsRefused() {
            Compilation compilation = compileWithProcessor(universeItem("""
                        private UUID tenantId;
                        @SharedScope private Long universeId;
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("of type java.lang.Long");
            assertThat(compilation).hadErrorContaining("java.util.UUID or java.lang.String");
        }

        @Test
        @DisplayName("T29 B: @SharedScope on the owner field itself is refused — two predicates, two columns")
        void sharedScopeOnTheOwnerIsRefused() {
            Compilation compilation = compileWithProcessor(universeItem("""
                        @TenantId @SharedScope private UUID ownerTenantId;
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("also the owning tenant field");
            assertThat(compilation).hadErrorCount(1);
        }

        @Test
        @DisplayName("T29 B: a required @SharedScope field is refused — the stamp could never fill it")
        void requiredSharedScopeIsRefused() {
            Compilation compilation = compileWithProcessor(universeItem("""
                        private UUID tenantId;
                        @Field(label = "Universe", required = true) @SharedScope private UUID universeId;
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("@SharedScope field 'universeId' is required");
        }

        @Test
        @DisplayName("T29 B: required-ness through the deprecated @Validation(required) is refused as well")
        void deprecatedRequiredSharedScopeIsRefused() {
            Compilation compilation = compileWithProcessor(universeItem("""
                        private UUID tenantId;
                        @Validation(required = true) @SharedScope private UUID universeId;
                    """));

            // The processor turns @Validation(required = true) into FieldMetadata.required, so it
            // reaches the handler and the migration exactly like @Field(required = true) does.
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("@SharedScope field 'universeId' is required");
        }

        @Test
        @DisplayName("T29 B: two @SharedScope fields hit the repeated-role refusal, once")
        void repeatedSharedScopeIsRefusedOnce() {
            Compilation compilation = compileWithProcessor(universeItem("""
                        private UUID tenantId;
                        @SharedScope private UUID universeId;
                        @SharedScope private UUID otherUniverseId;
                    """));

            assertThat(compilation).failed();
            assertThat(compilation)
                    .hadErrorContaining("@SharedScope is declared on 2 fields ('universeId', 'otherUniverseId')");
            // Not also "needs a field marked @SharedScope": the author declared two, not none.
            assertThat(compilation).hadErrorCount(1);
        }

        @Test
        @DisplayName("T29 B: @SharedScope on a TENANT entity warns and is not recorded — the JSON is unchanged")
        void sharedScopeOffTheUniverseTierWarnsAndIsDropped() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.SharedScope;
                    import java.util.UUID;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.TENANT)
                    public class Item { private java.util.UUID id;
                        private UUID tenantId;
                        @SharedScope private UUID universeId;
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningContaining("this entity is TENANT, so it has no effect");
            // The marker was the only system annotation on the entity, so dropping it leaves no
            // systemFields block at all — the document an unmarked twin produces.
            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).doesNotContain("sharedScopeField").doesNotContain("\"systemFields\"");
        }

        @Test
        @DisplayName("T29 B: -Aexeris.strict no longer reports @SharedScope as never read")
        void strictDoesNotReportSharedScopeAsNeverRead() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(universeItem("""
                                @TenantId private UUID ownerTenantId;
                                @SharedScope private UUID universeId;
                            """));

            assertThat(compilation).succeeded();
            assertThat(compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("SharedScope")))
                    .isEmpty();
        }

        @Test
        @DisplayName("T29: a contradicted UNIVERSE reports the contradiction only — "
                + "not a second error about an emission the fixed declaration may never reach")
        void contradictedUniverseDoesNotAlsoReportTheReservedTier() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "catalog", path = "/items",
                            dataScope = ExerisDomain.DataScope.UNIVERSE, tenantScoped = true)
                    public class Item { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("tenantScoped");
            assertThat(compilation).hadErrorCount(1);
        }
    }

    @Nested
    @DisplayName("ADR-104: an entity's primary key is present (EXT-PROC-1015), a UUID (EXT-PROC-1018), "
            + "and not renamed beside an id (EXT-PROC-1019)")
    class PrimaryKeyTests {

        private static final String MISSING = "[Exeris] EXT-PROC-1015: ";
        private static final String NOT_UUID = "[Exeris] EXT-PROC-1018: ";
        private static final String BESIDE_ID = "[Exeris] EXT-PROC-1019: ";
        private static final String RENAMED = ", primaryKeyField = \"key\"";
        private static final String UUID_TYPE = "java.util.UUID";

        /** An entity with {@code attributes} appended to {@code @ExerisDomain}; the annotation is on line 6. */
        private JavaFileObject workspace(String attributes, String body) {
            return JavaFileObjects.forSourceString(
                    "com.example.Workspace",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "studio", path = "workspaces"%s)
                    public class Workspace %s
                    """.formatted(attributes, body));
        }

        /** An abstract superclass declaring {@code field} of {@code type}. */
        private JavaFileObject base(String type, String field) {
            return JavaFileObjects.forSourceString(
                    "com.example.Identified",
                    """
                    package com.example;

                    public abstract class Identified {
                        private %s %s;
                    }
                    """.formatted(type, field));
        }

        @Test
        @DisplayName("no id field: refused on the @ExerisDomain line, naming the type and the declaration to add")
        void missingIdIsRefused() {
            JavaFileObject source = workspace("", """
                    {
                        @Field(label = "Name", required = true) private String name;
                    }""");

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining(MISSING + "@ExerisDomain type 'Workspace' declares no field 'id', its "
                            + "primary key. The generated schema, repository and Angular model identify a "
                            + "row by the primary key, which is 'id' unless primaryKeyField names another "
                            + "field. Declare 'private UUID id;' with its getter and setter.")
                    .inFile(source)
                    .onLine(6);
        }

        @Test
        @DisplayName("an id field passes without a diagnostic")
        void declaredIdPasses() {
            Compilation compilation = compileWithProcessor(workspace("", """
                    {
                        private java.util.UUID id;
                        @Field(label = "Name", required = true) private String name;
                    }"""));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("an id inherited from a superclass passes: the generated Java reaches it through the accessors")
        void inheritedIdPasses() {
            Compilation compilation = compileWithProcessor(base(UUID_TYPE, "id"), workspace("", """
                    extends Identified {
                        @Field(label = "Name", required = true) private String name;
                    }"""));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("a renamed UUID key passes, and its name reaches systemFields.primaryKeyField")
        void renamedUuidKeyPasses() throws IOException {
            Compilation compilation = compileWithProcessor(workspace(RENAMED, """
                    {
                        private java.util.UUID key;
                    }"""));

            assertThat(compilation).succeededWithoutWarnings();
            JsonNode metadata = new ObjectMapper().readTree(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Workspace.json").orElseThrow()));
            assertThat(metadata.path("systemFields").path("primaryKeyField").asText()).isEqualTo("key");
        }

        @Test
        @DisplayName("a renamed key inherited from a superclass passes")
        void inheritedRenamedKeyPasses() {
            Compilation compilation = compileWithProcessor(base(UUID_TYPE, "key"),
                    workspace(RENAMED, "extends Identified { }"));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("a renamed key the entity does not declare: EXT-PROC-1015 names the key primaryKeyField names")
        void missingRenamedKeyIsRefused() {
            JavaFileObject source = workspace(RENAMED, """
                    {
                        private String name;
                    }""");

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining(MISSING + "@ExerisDomain type 'Workspace' declares no field 'key', the "
                            + "primary key primaryKeyField names. The generated schema, repository and "
                            + "Angular model identify a row by that field. Declare 'private UUID key;' with "
                            + "its getter and setter, or name an existing UUID field in primaryKeyField.")
                    .inFile(source)
                    .onLine(6);
        }

        @Test
        @DisplayName("a static id is not a row's key and is refused")
        void staticIdIsRefused() {
            Compilation compilation = compileWithProcessor(workspace("", """
                    {
                        private static java.util.UUID id;
                    }"""));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(MISSING);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"Long", "long", "String", "Integer"})
        @DisplayName("an id that is not a UUID: refused on the field, naming its type")
        void nonUuidIdIsRefused(String type) {
            JavaFileObject source = workspace("", """
                    {
                        private %s id;
                    }""".formatted(type));

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining(NOT_UUID + "The primary key 'id' of @ExerisDomain type 'Workspace' is ")
                    .inFile(source)
                    .onLine(8);
            assertThat(compilation).hadErrorContaining("; it must be java.util.UUID.");
        }

        @Test
        @DisplayName("a renamed key that is not a UUID is refused with the key's name")
        void nonUuidRenamedKeyIsRefused() {
            Compilation compilation = compileWithProcessor(workspace(RENAMED, """
                    {
                        private String key;
                    }"""));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(NOT_UUID + "The primary key 'key' of @ExerisDomain type "
                    + "'Workspace' is java.lang.String; it must be java.util.UUID. The kernel identifies an "
                    + "entity's event stream and graph node by a UUID, and the generated repository fills a "
                    + "new row's key with UUID.randomUUID(). Declare 'private UUID key;', and keep any other "
                    + "identifier as an ordinary unique field.");
        }

        @Test
        @DisplayName("an inherited key that is not a UUID is refused on the @ExerisDomain line")
        void inheritedNonUuidKeyIsRefused() {
            JavaFileObject source = workspace("", "extends Identified { }");

            Compilation compilation = compileWithProcessor(base("Long", "id"), source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining(NOT_UUID + "The primary key 'id' of @ExerisDomain type 'Workspace' is "
                            + "java.lang.Long")
                    .inFile(source)
                    .onLine(6);
        }

        @Test
        @DisplayName("a renamed key beside a field id is refused: the rename would move an existing key column")
        void renamedKeyBesideIdIsRefused() {
            JavaFileObject source = workspace(RENAMED, """
                    {
                        private java.util.UUID id;
                        private java.util.UUID key;
                    }""");

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining(BESIDE_ID + "@ExerisDomain type 'Workspace' names 'key' as its primary "
                            + "key and also declares a field 'id'. Moving the key off an 'id' column changes "
                            + "the entity's CREATE TABLE migration, which then fails Flyway's checksum on every "
                            + "database that applied it. Drop primaryKeyField, or move @PrimaryKey to 'id', to "
                            + "keep 'id' as the key; if no database has applied the migration, rename or remove "
                            + "the field 'id' instead.")
                    .inFile(source)
                    .onLine(6);
        }

        @Test
        @DisplayName("an inherited id beside a renamed key is refused as well")
        void renamedKeyBesideInheritedIdIsRefused() {
            Compilation compilation = compileWithProcessor(base(UUID_TYPE, "id"), workspace(RENAMED, """
                    extends Identified {
                        private java.util.UUID key;
                    }"""));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(BESIDE_ID);
        }

        @Test
        @DisplayName("primaryKeyField = \"id\" is the default key, not a rename, and passes beside its id")
        void explicitDefaultKeyPasses() {
            Compilation compilation = compileWithProcessor(workspace(", primaryKeyField = \"id\"", """
                    {
                        private java.util.UUID id;
                    }"""));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("@PrimaryKey marker on a UUID field renames the key into systemFields.primaryKeyField")
        void markerRenamesKey() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @PrimaryKey private java.util.UUID orderId;
                    }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            JsonNode metadata = new ObjectMapper().readTree(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow()));
            assertThat(metadata.path("systemFields").path("primaryKeyField").asText()).isEqualTo("orderId");
        }

        @Test
        @DisplayName("@PrimaryKey marker and matching primaryKeyField override pass and name the key")
        void markerAndMatchingOverridePass() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders", primaryKeyField = "orderId")
                    public class Order {
                        @PrimaryKey private java.util.UUID orderId;
                    }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            JsonNode metadata = new ObjectMapper().readTree(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow()));
            assertThat(metadata.path("systemFields").path("primaryKeyField").asText()).isEqualTo("orderId");
        }

        @ParameterizedTest(name = "strategy = {0}")
        @ValueSource(strings = {"SEQUENCE", "IDENTITY", "NONE"})
        @DisplayName("@PrimaryKey with refused strategy (SEQUENCE, IDENTITY, NONE) is refused with EXT-PROC-1021")
        void refusedStrategyIsRefused(String strategy) {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @PrimaryKey(strategy = PrimaryKey.Strategy.%s) private java.util.UUID orderId;
                    }
                    """.formatted(strategy));

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1021: @PrimaryKey on field 'orderId' "
                    + "of @ExerisDomain type 'Order' declares strategy = " + strategy
                    + "; only UUID and UUID_DATABASE are accepted.");
        }

        @Test
        @DisplayName("@PrimaryKey on more than one field is refused with EXT-PROC-1011")
        void markerOnMultipleFieldsIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @PrimaryKey private java.util.UUID orderId;
                        @PrimaryKey private java.util.UUID altId;
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1011: @PrimaryKey is declared on 2 fields "
                    + "('orderId', 'altId'). SystemFieldsMetadata carries one field name per role, so the pipeline "
                    + "cannot express more than one. Declare it once.");
        }

        @Test
        @DisplayName("@PrimaryKey marker and conflicting primaryKeyField override are refused with EXT-PROC-1012")
        void markerConflictingWithOverrideIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders", primaryKeyField = "otherId")
                    public class Order {
                        @PrimaryKey private java.util.UUID orderId;
                        private java.util.UUID otherId;
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1012: @PrimaryKey is on field 'orderId' "
                    + "while @ExerisDomain(primaryKeyField = \"otherId\") names a different one. One role resolves to one "
                    + "field; drop whichever is wrong.");
        }

        @Test
        @DisplayName("@PrimaryKey on a non-UUID field is refused with EXT-PROC-1018")
        void markerOnNonUuidFieldIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @PrimaryKey private Long orderId;
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(NOT_UUID + "The primary key 'orderId' of @ExerisDomain type "
                    + "'Order' is java.lang.Long; it must be java.util.UUID.");
        }

        @Test
        @DisplayName("@PrimaryKey on a renamed key beside a field 'id' is refused with EXT-PROC-1019")
        void markerOnRenamedKeyBesideIdIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        private java.util.UUID id;
                        @PrimaryKey private java.util.UUID orderId;
                    }
                    """);

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(BESIDE_ID + "@ExerisDomain type 'Order' names 'orderId' as its "
                    + "primary key and also declares a field 'id'.");
        }

        @Test
        @DisplayName("@PrimaryKey with strategy = UUID_DATABASE is accepted and produces same output")
        void uuidDatabaseStrategyAccepted() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @PrimaryKey(strategy = PrimaryKey.Strategy.UUID_DATABASE) private java.util.UUID orderId;
                    }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            JsonNode metadata = new ObjectMapper().readTree(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow()));
            assertThat(metadata.path("systemFields").path("primaryKeyField").asText()).isEqualTo("orderId");
        }

        @Test
        @DisplayName("@PrimaryKey inert attributes (generated, sequenceName, allowClientId) warned only under -Aexeris.strict")
        void primaryKeyInertAttributesWarnedOnlyUnderStrict() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @PrimaryKey(generated = false, sequenceName = "order_seq", allowClientId = true)
                        private java.util.UUID orderId;
                    }
                    """);

            Compilation normalCompilation = compileWithProcessor(source);
            assertThat(normalCompilation).succeededWithoutWarnings();

            Compilation strictCompilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(strictCompilation).succeeded();
            assertThat(strictCompilation.warnings()).hasSize(3);
            assertThat(strictCompilation).hadWarningContaining("[Exeris] EXT-PROC-1201: @PrimaryKey.generated");
            assertThat(strictCompilation).hadWarningContaining("[Exeris] EXT-PROC-1201: @PrimaryKey.sequenceName");
            assertThat(strictCompilation).hadWarningContaining("[Exeris] EXT-PROC-1201: @PrimaryKey.allowClientId");
        }
    }

    @Nested
    @DisplayName("realTimeApi on a tenant-partitioned entity is refused (EXT-PROC-1014)")
    class RealTimeApiTenancyTests {

        private static final String REFUSAL = "[Exeris] EXT-PROC-1014: ";

        /**
         * An entity with {@code attributes} appended to {@code @ExerisDomain} and {@code fields} as
         * its body. The annotation starts on line 9.
         */
        private JavaFileObject item(String attributes, String fields) {
            return JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.DomainEvent;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.SharedScope;
                    import java.util.UUID;

                    @ExerisDomain(module = "catalog", path = "/items", %s)
                    @DomainEvent(name = "ItemMoved", topic = "catalog.items", trigger = DomainEvent.Trigger.MANUAL)
                    public class Item {
                        private UUID id;
                    %s
                    }
                    """.formatted(attributes, fields));
        }

        private long refusals(Compilation compilation) {
            return compilation.errors().stream()
                    .filter(d -> d.getMessage(null).startsWith(REFUSAL))
                    .count();
        }

        @Test
        @DisplayName("TENANT: refused on the @ExerisDomain line, naming the tier and both ways out")
        void tenantIsRefused() {
            JavaFileObject source = item(
                    "realTimeApi = true, dataScope = ExerisDomain.DataScope.TENANT",
                    "    private UUID tenantId;");

            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation)
                    .hadErrorContaining(REFUSAL + "@ExerisDomain(realTimeApi = true) on a "
                            + "DataScope.TENANT entity: the generated live view forwards every Item "
                            + "event on the bus to every subscriber, and kernel events carry no tenant "
                            + "to filter on, so each tenant would receive every other tenant's events. "
                            + "Declare dataScope = DataScope.GLOBAL if the rows are not tenant-owned, "
                            + "or drop realTimeApi until stream events carry an isolation key.")
                    .inFile(source)
                    .onLine(9);
        }

        @Test
        @DisplayName("UNIVERSE: refused too — a UNIVERSE row is owned by a tenant")
        void universeIsRefused() {
            Compilation compilation = compileWithProcessor(item(
                    "realTimeApi = true, dataScope = ExerisDomain.DataScope.UNIVERSE",
                    """
                        private UUID tenantId;
                        @SharedScope private UUID universeId;
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(REFUSAL
                    + "@ExerisDomain(realTimeApi = true) on a DataScope.UNIVERSE entity");
        }

        @Test
        @DisplayName("the deprecated tenantScoped = true resolves to TENANT and is refused")
        void deprecatedTenantScopedIsRefused() {
            Compilation compilation = compileWithProcessor(item(
                    "realTimeApi = true, tenantScoped = true", "    private UUID tenantId;"));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(REFUSAL
                    + "@ExerisDomain(realTimeApi = true) on a DataScope.TENANT entity");
        }

        @Test
        @DisplayName("a TENANT entity with no @DomainEvent is refused as well")
        void tenantWithoutEventsIsRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Pulse",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import java.util.UUID;

                    @ExerisDomain(module = "catalog", path = "/pulses", realTimeApi = true,
                            dataScope = ExerisDomain.DataScope.TENANT)
                    public class Pulse {
                        private UUID id;
                        private UUID tenantId;
                    }
                    """);

            // Its stream sends keep-alives only today, but declaring an event later would start
            // the cross-tenant feed with no further diagnostic.
            Compilation compilation = compileWithProcessor(source);

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(REFUSAL);
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"realTimeApi = true, dataScope = ExerisDomain.DataScope.GLOBAL",
                "realTimeApi = true"})
        @DisplayName("GLOBAL, declared or by default: accepted, and realTimeApi reaches the metadata")
        void globalIsAccepted(String attributes) throws IOException {
            Compilation compilation = compileWithProcessor(item(attributes, ""));

            assertThat(compilation).succeededWithoutWarnings();
            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).contains("\"realTimeApi\" : true");
        }

        @Test
        @DisplayName("a TENANT entity without realTimeApi is not refused")
        void tenantWithoutRealTimeApiIsAccepted() {
            Compilation compilation = compileWithProcessor(item(
                    "dataScope = ExerisDomain.DataScope.TENANT", "    private UUID tenantId;"));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @ParameterizedTest(name = "dataScope = {0}")
        @ValueSource(strings = {"GLOBAL", "UNIVERSE"})
        @DisplayName("a contradicted dataScope reports the contradiction only, not the refusal too")
        void contradictedScopeReportsOnlyTheContradiction(String tier) {
            Compilation compilation = compileWithProcessor(item(
                    "realTimeApi = true, dataScope = ExerisDomain.DataScope." + tier + ", tenantScoped = true",
                    "    private UUID tenantId;"));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1003: ");
            assertThat(refusals(compilation)).isZero();
        }

        @Test
        @DisplayName("an untranscribable UNIVERSE reports its missing @SharedScope and the refusal: "
                + "neither fix clears the other")
        void untranscribableUniverseReportsBoth() {
            Compilation compilation = compileWithProcessor(item(
                    "realTimeApi = true, dataScope = ExerisDomain.DataScope.UNIVERSE",
                    "    private UUID tenantId;"));

            // EXT-PROC-1007 offers dataScope = TENANT as its way out, which the refusal also
            // covers, so the tier is decided either way and both facts hold.
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(2);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1007: ");
            assertThat(refusals(compilation)).isEqualTo(1);
        }

        @Test
        @DisplayName("a streaming action on a TENANT entity is not refused: its stream loads the row under "
                + "row-level security and forwards only that row's events")
        void streamingActionOnTenantEntityIsNotRefused() {
            Compilation compilation = compileWithProcessor(item(
                    "dataScope = ExerisDomain.DataScope.TENANT",
                    """
                        private UUID tenantId;

                        @Action(name = "track", label = "Track", streaming = true)
                        public void track() {
                        }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            assertThat(refusals(compilation)).isZero();
        }
    }

    @Nested
    @DisplayName("1.1.8 @ExerisDomain.tableName and the derived table")
    class TableNameTests {

        private JavaFileObject entity(String name, String extraAttributes) {
            return JavaFileObjects.forSourceString(
                    "com.example." + name,
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "empire", path = "/things"%s)
                    public class %s { private java.util.UUID id; }
                    """.formatted(extraAttributes, name));
        }

        @Test
        @DisplayName("tableName reaches the metadata as written")
        void tableNameIsExtracted() throws IOException {
            Compilation compilation = compileWithProcessor(entity("Colony", ", tableName = \"colonys\""));

            assertThat(compilation).succeededWithoutWarnings();
            assertThat(readMetadataRoot(compilation, "Colony").path("tableName").asText())
                    .isEqualTo("colonys");
        }

        @Test
        @DisplayName("an unset tableName stays off the metadata's explicit value")
        void unsetTableNameIsNotInvented() throws IOException {
            Compilation compilation = compileWithProcessor(entity("Order", ""));

            assertThat(compilation).succeededWithoutWarnings();
            String tableName = readMetadataRoot(compilation, "Order").path("tableName").asText("");
            assertThat(tableName).isEmpty();
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"Order", "ConstructionOrder", "Key", "Day", "Colony", "Box", "Address", "Branch"})
        @DisplayName("an entity that derives its table compiles without warnings")
        void derivedTableDrawsNoWarning(String name) {
            Compilation compilation = compileWithProcessor(entity(name, ""));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("a blank tableName derives the table and compiles without warnings")
        void blankTableNameDrawsNoWarning() {
            Compilation compilation = compileWithProcessor(entity("Colony", ", tableName = \"  \""));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("-Aexeris.strict does not report tableName as inert or unread")
        void strictDoesNotReportTableName() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(entity("Colony", ", tableName = \"colonys\""));

            assertThat(compilation).succeeded();
            assertThat(compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("tableName")))
                    .isEmpty();
        }
    }

    @Nested
    @DisplayName("1.1.6 Deprecated @Validation read-and-warn (SDK 0.2.x → 1.0.0)")
    class DeprecatedValidationFallbackTests {

        @Test
        @DisplayName("@Field(required=true) alone — no warning, required=true")
        void canonicalFieldRequiredNoWarning() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Name", required = true)
                        private String name;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).contains("\"required\" : true");
        }

        @Test
        @DisplayName("@Validation(required=true) only — read-and-warn, required carries over")
        void deprecatedValidationRequiredOnly() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Name")
                        @Validation(required = true)
                        private String name;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation)
                    .hadWarningContaining("@Validation.required is deprecated")
                    .inFile(source)
                    .onLineContaining("private String name");
            assertProcessorWarningCount(compilation, 1);

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).contains("\"required\" : true");
        }

        @Test
        @DisplayName("@Field(required=true) AND @Validation(required=true) — Field wins, still warns once")
        void bothRequiredFieldWinsStillWarns() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Name", required = true)
                        @Validation(required = true)
                        private String name;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningContaining("@Validation.required is deprecated");
            assertProcessorWarningCount(compilation, 1);

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Item.json").orElseThrow());
            assertThat(metadata).contains("\"required\" : true");
        }

        @Test
        @DisplayName("@Validation(validateOn=\"CREATE\") — maps to inUpdate=false, warns")
        void deprecatedValidateOnCreate() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Created At")
                        @Validation(validateOn = "CREATE")
                        private String createdAt;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation)
                    .hadWarningContaining("@Validation.validateOn is deprecated")
                    .inFile(source)
                    .onLineContaining("private String createdAt");
            assertProcessorWarningCount(compilation, 1);

            JsonNode field = readFirstField(compilation, "Item");
            assertThat(field.path("inUpdate").asBoolean(false))
                    .as("validateOn=CREATE should force inUpdate=false")
                    .isFalse();
            assertThat(field.path("inCreate").asBoolean(false))
                    .as("inCreate left untouched at default true")
                    .isTrue();
        }

        @Test
        @DisplayName("@Validation(validateOn=\"UPDATE\") — maps to inCreate=false, warns")
        void deprecatedValidateOnUpdate() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Modified At")
                        @Validation(validateOn = "UPDATE")
                        private String modifiedAt;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertProcessorWarningCount(compilation, 1);

            JsonNode field = readFirstField(compilation, "Item");
            assertThat(field.path("inCreate").asBoolean(false))
                    .as("validateOn=UPDATE should force inCreate=false")
                    .isFalse();
            assertThat(field.path("inUpdate").asBoolean(false))
                    .as("inUpdate left untouched at default true")
                    .isTrue();
        }

        @Test
        @DisplayName("@Field(inUpdate=false) AND @Validation(validateOn=\"CREATE\") — Field wins, still warns once")
        void bothValidateOnFieldWinsStillWarns() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Created At", inUpdate = false)
                        @Validation(validateOn = "CREATE")
                        private String createdAt;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningContaining("@Validation.validateOn is deprecated");
            assertProcessorWarningCount(compilation, 1);

            JsonNode field = readFirstField(compilation, "Item");
            assertThat(field.path("inUpdate").asBoolean(false))
                    .as("@Field.inUpdate=false set explicitly — value preserved")
                    .isFalse();
        }

        @Test
        @DisplayName("@Validation(validateOn=\"FOO\") — unrecognized value, two warnings, no fallback")
        void unrecognizedValidateOnTwoWarnings() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Mystery")
                        @Validation(validateOn = "MAYBE")
                        private String mystery;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningContaining("@Validation.validateOn is deprecated");
            assertThat(compilation).hadWarningContaining(
                    "@Validation.validateOn = \"MAYBE\" is not a recognized value");
            assertProcessorWarningCount(compilation, 2);

            JsonNode field = readFirstField(compilation, "Item");
            // Neither inCreate nor inUpdate touched — both stay at builder default true.
            assertThat(field.path("inCreate").asBoolean(false))
                    .as("inCreate untouched at builder default true")
                    .isTrue();
            assertThat(field.path("inUpdate").asBoolean(false))
                    .as("inUpdate untouched at builder default true")
                    .isTrue();
        }

        @Test
        @DisplayName("@Validation() with empty validateOn (default) — no warning, no behavior change")
        void emptyValidateOnNoWarning() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Item",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "catalog", path = "/items")
                    public class Item { private java.util.UUID id;
                        @Field(label = "Email")
                        @Validation(email = true, minLength = 3)
                        private String email;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
        }

        /**
         * Counts only the warnings emitted by the processor itself (i.e. those
         * carrying our {@code [Exeris]} prefix). javac may emit additional
         * "removal" warnings at the user-side {@code @Validation(required=true)}
         * call site because the SDK declares those attributes
         * {@code @Deprecated(forRemoval=true)}; those are independent of this
         * test's contract and should not be counted.
         */
        private void assertProcessorWarningCount(Compilation compilation, int expected) {
            long count = compilation.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("[Exeris]"))
                    .count();
            assertThat(count)
                    .as("processor-emitted [Exeris] warnings")
                    .isEqualTo(expected);
        }

        /**
         * Parses the generated {@code exeris-metadata/<entity>.json} and returns
         * its first {@code fields[]} entry other than the {@code id} every entity
         * declares, as a JsonNode. Using JsonNode rather than asserting on raw
         * string substrings makes the inCreate/inUpdate checks robust against
         * {@code @JsonInclude(NON_DEFAULT)} dropping primitive-default values
         * from the wire form.
         */
        private JsonNode readFirstField(Compilation compilation, String entity) throws IOException {
            JavaFileObject metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/" + entity + ".json")
                    .orElseThrow();
            JsonNode root = new ObjectMapper().readTree(readContent(metadataFile));
            for (JsonNode field : root.path("fields")) {
                if (!"id".equals(field.path("name").asText())) {
                    return field;
                }
            }
            throw new AssertionError("no field other than id in " + entity);
        }
    }

    @Nested
    @DisplayName("Processor minors — trigger suffix mapping")
    class TriggerSuffixTests {

        @Test
        @DisplayName("Each canonical Trigger maps to its expected event-name suffix")
        void canonicalTriggerSuffixMapping() throws IOException {
            // Repeatable @DomainEvent on one entity covers each branch of
            // triggerToEventSuffix. Names are derived from
            // <EntitySimpleName> + suffix. STATE_TRANSITION has no explicit
            // suffix mapping and must fall through to the generic "Event".
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.DomainEvent;
                    import eu.exeris.sdk.annotation.DomainEvent.Trigger;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @DomainEvent(trigger = Trigger.CREATE,           topic = "orders.created")
                    @DomainEvent(trigger = Trigger.UPDATE,           topic = "orders.updated")
                    @DomainEvent(trigger = Trigger.DELETE,           topic = "orders.deleted")
                    @DomainEvent(trigger = Trigger.FIELD_CHANGED,    topic = "orders.changed", field  = "status")
                    @DomainEvent(trigger = Trigger.ACTION,           topic = "orders.action",  action = "cancel")
                    @DomainEvent(trigger = Trigger.STATE_TRANSITION, topic = "orders.state")
                    public class Order { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();

            JsonNode events = readMetadataRoot(compilation, "Order").path("events");
            assertThat(events.isArray()).isTrue();

            // Collect derived event names (order does not matter — JSR 269 makes
            // no guarantee about repeatable-annotation iteration order).
            java.util.Set<String> names = new java.util.HashSet<>();
            for (JsonNode event : events) {
                names.add(event.path("name").asText());
            }
            assertThat(names).containsExactlyInAnyOrder(
                    "OrderCreatedEvent",
                    "OrderUpdatedEvent",
                    "OrderDeletedEvent",
                    "OrderChangedEvent",
                    "OrderActionEvent",
                    "OrderEvent"
            );
        }

    }

    @Nested
    @DisplayName("Processor minors — -Aexeris.verbose option")
    class VerboseOptionTests {

        @Test
        @DisplayName("Default build emits no [Exeris] NOTE messages (clean output)")
        void defaultBuildIsQuiet() {
            JavaFileObject source = simpleDomainSource();

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            long exerisNotes = compilation.notes().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("[Exeris]"))
                    .count();
            assertThat(exerisNotes)
                    .as("[Exeris] NOTE messages with verbose unset")
                    .isZero();
        }

        @Test
        @DisplayName("-Aexeris.verbose=true emits per-entity [Exeris] NOTE messages")
        void verboseFlagEmitsNotes() {
            JavaFileObject source = simpleDomainSource();

            Compilation compilation = javac()
                    .withOptions("-Aexeris.verbose=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            long exerisNotes = compilation.notes().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("[Exeris]"))
                    .count();
            assertThat(exerisNotes)
                    .as("[Exeris] NOTE messages with verbose set")
                    .isPositive();
        }

        private JavaFileObject simpleDomainSource() {
            return JavaFileObjects.forSourceString(
                    "com.example.Widget",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        private String name;
                    }
                    """
            );
        }
    }

    @Nested
    @DisplayName("-Aexeris.strict unread-annotation audit (C0)")
    class StrictModeUnreadAnnotationTests {

        /**
         * C0's pass reports "never read", which is a different sentence from the inert pass's
         * "no code generator consumes it" — deliberately, so the two counts stay separable and a
         * test cannot mistake one pass's output for the other's.
         */
        private long unreadWarnings(Compilation compilation) {
            return compilation.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("this processor never reads it"))
                    .count();
        }

        private boolean hasUnreadWarningFor(Compilation compilation, String annotation) {
            return compilation.warnings().stream()
                    .anyMatch(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("this processor never reads it")
                            && d.getMessage(null).contains(annotation));
        }

        private long inertWarnings(Compilation compilation) {
            return compilation.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("no code generator consumes it"))
                    .count();
        }

        @Test
        @DisplayName("warns on @Channel — a type-level annotation no extraction ever touched")
        void strictWarnsOnUnreadTypeAnnotation() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Channel;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "core", path = "/accounts")
                    @Channel
                    public class Account { private java.util.UUID id;
                        private String name;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasUnreadWarningFor(compilation, "@Channel"))
                    .as("warning naming @Channel")
                    .isTrue();
            // Before C0 this was unreportable by construction: no extraction means no call site,
            // and the audit was driven from call sites. Neither inert registry could hold it.
            assertThat(inertWarnings(compilation))
                    .as("the inert pass says nothing about it — the two passes are separate")
                    .isZero();
        }

        @Test
        @DisplayName("warns on @Derived at the field sweep, and says it is reserved rather than unbuilt")
        void strictWarnsOnUnreadFieldAnnotationWithItsReason() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Derived;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "core", path = "/accounts")
                    public class Account { private java.util.UUID id;
                        @Derived(expression = "first + last")
                        private String fullName;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasUnreadWarningFor(compilation, "@Derived")).isTrue();
            // "No effect on output" covers both a reserved surface and an unbuilt one, and an
            // author is owed the difference: @Derived is design-gated, not forgotten.
            assertThat(compilation.warnings().stream()
                    .anyMatch(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("@Derived")
                            && d.getMessage(null).contains("Reserved rather than overlooked")))
                    .as("the registered reason, not the generic sentence")
                    .isTrue();
        }

        @Test
        @DisplayName("warns on @Channel with the reserved-surface reason, once, as unread")
        void strictWarnsOnChannelAsReserved() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Article",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Channel;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "cms", path = "/articles")
                    @Channel(messageType = "ArticleEdit")
                    public class Article { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasUnreadWarningFor(compilation, "@Channel")).isTrue();
            List<String> channelWarnings = compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("@Channel"))
                    .toList();
            assertThat(channelWarnings).hasSize(1);
            assertThat(channelWarnings.getFirst())
                    .contains("no generator opens a WebSocket endpoint")
                    .contains("DomainMetadata carries no channel")
                    .doesNotContain("no extraction exists for it in ExerisDomainProcessor");
        }

        @Test
        @DisplayName("Default build stays quiet on @Channel")
        void defaultBuildDoesNotWarnOnChannel() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Article",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Channel;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "cms", path = "/articles")
                    @Channel
                    public class Article { private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .noneMatch(m -> m != null && m.contains("@Channel")))
                    .isTrue();
        }

        @Test
        @DisplayName("warns on @SagaTransition and blames the kernel's flow plan, not the generator")
        void strictWarnsOnSagaTransitionWithTheKernelReason() {
            // The gap is the kernel's, not the generator's: the kernel precomputes one next step
            // per step and routes no outcome or tag, so only an unguarded SUCCESS edge could be
            // compiled. The fixture is a standalone @Saga class, the home the SDK documents for
            // the annotation, which strict mode audits too.
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Checkout",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;
                    import eu.exeris.sdk.annotation.SagaTransition;

                    @Saga(name = "Checkout")
                    @SagaTransition(from = "reserve", to = "charge")
                    public class Checkout {
                        @SagaStep(order = 1, name = "reserve", service = "stock", command = "reserve")
                        public void reserve() {
                        }

                        @SagaStep(order = 2, name = "charge", service = "billing", command = "charge")
                        public void charge() {
                        }
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasUnreadWarningFor(compilation, "@SagaTransition")).isTrue();
            List<String> transitionWarnings = compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("@SagaTransition"))
                    .toList();
            assertThat(transitionWarnings).hasSize(1);
            assertThat(transitionWarnings.getFirst())
                    .contains("held back, and the gate is the kernel")
                    .contains("the gate is the kernel, not a generator")
                    .contains("only an unguarded SUCCESS edge is expressible")
                    .doesNotContain("discarded before it reaches any generator");
        }

        @Test
        @DisplayName("-Aexeris.strict does not warn on @QueryParam: the processor extracts it")
        void strictDoesNotWarnOnExtractedQueryParam() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.QueryParam;

                    @ExerisDomain(module = "core", path = "/accounts")
                    public class Account {
                        private java.util.UUID id;
                        private String name;

                        @Action(name = "search", label = "Search")
                        public void search(@ActionParam(label = "Query") @QueryParam("q") String query) {
                        }
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasUnreadWarningFor(compilation, "@QueryParam"))
                    .as("no warning naming @QueryParam as unread")
                    .isFalse();
        }

        /**
         * Both {@code @Repeatable} idioms the SDK uses, in one test because the assertion is the
         * same and only the idiom differs — which is exactly the asymmetry that produced the bug.
         *
         * <p>{@code @SagaStep} takes the plain-plural container ({@code @SagaSteps});
         * {@code @DomainEvent} takes the nested one ({@code @DomainEvent.DomainEvents}), whose
         * last dot-segment is {@code "DomainEvents"}. The first implementation keyed a registry on
         * simple names, covered the first idiom and missed the second, so an entity declaring two
         * events — ordinary, encouraged, and exercised six-deep elsewhere in this file — was told
         * that an annotation the processor fully extracts "is never read". Caught in review of the
         * C0 PR; the fix detects containers structurally (JLS 9.6.3) rather than by name.
         */
        static Stream<Arguments> repeatableIdioms() {
            return Stream.of(
                    Arguments.of("plain-plural container (@SagaStep → @SagaSteps)",
                            """
                            package com.example;

                            import eu.exeris.sdk.annotation.Saga;
                            import eu.exeris.sdk.annotation.SagaStep;

                            @Saga(name = "Checkout")
                            public class Subject {

                                @SagaStep(order = 1, name = "reserve", service = "stock", command = "reserve")
                                public void reserve() {
                                }

                                @SagaStep(order = 2, name = "charge", service = "billing", command = "charge")
                                public void charge() {
                                }
                            }
                            """),
                    Arguments.of("nested container (@DomainEvent → @DomainEvent.DomainEvents)",
                            """
                            package com.example;

                            import eu.exeris.sdk.annotation.DomainEvent;
                            import eu.exeris.sdk.annotation.DomainEvent.Trigger;
                            import eu.exeris.sdk.annotation.ExerisDomain;

                            @ExerisDomain(module = "core", path = "/orders")
                            @DomainEvent(trigger = Trigger.CREATE, topic = "orders.created")
                            @DomainEvent(trigger = Trigger.DELETE, topic = "orders.deleted")
                            public class Subject { private java.util.UUID id;
                                private String reference;
                            }
                            """));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("repeatableIdioms")
        @DisplayName("a synthesised @Repeatable container is not reported — the member is what the author wrote")
        void strictDoesNotWarnOnSynthesisedContainer(String idiom, String sourceText) {
            JavaFileObject source = JavaFileObjects.forSourceString("com.example.Subject", sourceText);

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(unreadWarnings(compilation))
                    .as("no warning about a container the author never wrote (%s)", idiom)
                    .isZero();
        }

        @Test
        @DisplayName("C0 + T57: @GraphEdge stops being reported the moment its extraction lands")
        void strictIsQuietForAnAnnotationThatJustGainedAnExtraction() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Graph(nodeClass = "Order")
                    public class Order { private java.util.UUID id;
                        @GraphEdge(type = "OWNED_BY", targetLabel = "User")
                        private String ownerId;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            // Guards the rule EXTRACTED_ANNOTATIONS states — "a new extraction must join the set in
            // the same change". An extraction missing from the set makes strict mode tell every
            // author that a consumed annotation "has no effect on emitted output".
            assertThat(hasUnreadWarningFor(compilation, "@GraphEdge"))
                    .as("no unread warning for an annotation the processor now reads")
                    .isFalse();
        }

        @Test
        @DisplayName("default build stays quiet — the audit is opt-in like the rest of strict mode")
        void defaultBuildDoesNotWarnOnUnreadAnnotations() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Channel;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "core", path = "/accounts")
                    @Channel
                    public class Account { private java.util.UUID id;
                        private String name;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(unreadWarnings(compilation)).isZero();
        }

        @Test
        @DisplayName("an entity using only extracted annotations draws no unread warning")
        void strictIsQuietForAFullyReadEntity() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "core", path = "/accounts")
                    public class Account { private java.util.UUID id;
                        @Field(label = "Name")
                        private String name;

                        @Action(name = "close", label = "Close")
                        public void close() {
                        }
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(unreadWarnings(compilation))
                    .as("no false positive on the annotations the pipeline does read")
                    .isZero();
        }
    }

    @Nested
    @DisplayName("@RouteAccess — PUBLIC beside permissions is refused, access level and permissions extracted")
    class RouteAccessTests {

        private static final String CONTRADICTION = "a permission on it can never be satisfied";

        private JavaFileObject order(String typeAnnotations, String domainExtras, String methods) {
            return JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.RouteAccess;

                    @ExerisDomain(module = "sales", path = "/orders"%s)
                    %s
                    public class Order { private java.util.UUID id;
                    %s
                    }
                    """.formatted(domainExtras, typeAnnotations, methods));
        }

        private long errorsContaining(Compilation compilation, String fragment) {
            return compilation.errors().stream()
                    .filter(d -> d.getMessage(null).contains(fragment))
                    .count();
        }

        @Test
        @DisplayName("a: type-level PUBLIC with @ExerisDomain.permissions is a build error")
        void publicTypeWithDomainPermissionsIsRejected() {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.PUBLIC)",
                    ", permissions = {\"order:read\"}",
                    ""));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(
                    "[Exeris] EXT-PROC-1004: @RouteAccess(PUBLIC) on 'Order' contradicts its "
                            + "@ExerisDomain.permissions");
            assertThat(compilation).hadErrorContaining(CONTRADICTION);
            assertThat(compilation).hadErrorContaining(
                    "Drop the permissions, or declare @RouteAccess(AUTHENTICATED)");
            assertThat(compilation.errors()).hasSize(1);
        }

        @Test
        @DisplayName("b: method-level PUBLIC with @Action.permissions is a build error")
        void publicMethodWithActionPermissionsIsRejected() {
            Compilation compilation = compileWithProcessor(order("", "", """
                        @RouteAccess(RouteAccess.Level.PUBLIC)
                        @Action(name = "approve", label = "Approve", permissions = {"order:approve"})
                        public void approve() {
                        }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(
                    "[Exeris] EXT-PROC-1004: @RouteAccess(PUBLIC) on action method 'approve' contradicts its "
                            + "@Action.permissions");
            assertThat(compilation).hadErrorContaining(
                    "Drop the permissions, or declare @RouteAccess(AUTHENTICATED)");
            assertThat(compilation.errors()).hasSize(1);
        }

        @Test
        @DisplayName("a + c: domain permissions and an inheriting action each draw their own error")
        void publicTypeAndInheritingActionAreRejectedSeparately() {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.PUBLIC)",
                    ", permissions = {\"order:read\"}", """
                        @Action(name = "approve", label = "Approve", permissions = {"order:approve"})
                        public void approve() {
                        }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(
                    "@RouteAccess(PUBLIC) on 'Order' contradicts its @ExerisDomain.permissions");
            assertThat(compilation).hadErrorContaining(
                    "action method 'approve' declares @Action.permissions but no @RouteAccess");
            assertThat(compilation.errors()).hasSize(2);
        }

        @Test
        @DisplayName("c: an action with permissions inheriting type-level PUBLIC is a build error")
        void actionInheritingPublicWithPermissionsIsRejected() {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.PUBLIC)", "", """
                        @Action(name = "approve", label = "Approve", permissions = {"order:approve"})
                        public void approve() {
                        }

                        @Action(name = "view", label = "View")
                        public void view() {
                        }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(
                    "[Exeris] EXT-PROC-1005: action method 'approve' declares @Action.permissions but no "
                            + "@RouteAccess of its own, so it inherits @RouteAccess(PUBLIC) from "
                            + "type 'Order' and its route is public");
            assertThat(compilation).hadErrorContaining(
                    "Drop the permissions, or declare @RouteAccess(AUTHENTICATED) on the method");
            assertThat(errorsContaining(compilation, CONTRADICTION))
                    .as("only the action with permissions is refused, not its public sibling")
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("AUTHENTICATED beside permissions, at both targets, compiles")
        void authenticatedWithPermissionsCompiles() {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.AUTHENTICATED)",
                    ", permissions = {\"order:read\"}", """
                        @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                        @Action(name = "approve", label = "Approve", permissions = {"order:approve"})
                        public void approve() {
                        }
                    """));

            assertThat(compilation).succeeded();
        }

        @Test
        @DisplayName("PUBLIC without permissions, at both targets, compiles")
        void publicWithoutPermissionsCompiles() {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.PUBLIC)", "", """
                        @RouteAccess(RouteAccess.Level.PUBLIC)
                        @Action(name = "login", label = "Log in")
                        public void login() {
                        }

                        @Action(name = "ping", label = "Ping", permissions = {})
                        public void ping() {
                        }
                    """));

            assertThat(compilation).succeeded();
        }

        @Test
        @DisplayName("a method-level AUTHENTICATED overrides a type-level PUBLIC, so its permissions stand")
        void methodLevelAuthenticatedOverridesTypeLevelPublic() {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.PUBLIC)", "", """
                        @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                        @Action(name = "approve", label = "Approve", permissions = {"order:approve"})
                        public void approve() {
                        }
                    """));

            assertThat(compilation).succeeded();
        }

        private DomainMetadata readDomainMetadata(Compilation compilation) throws IOException {
            JavaFileObject file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow();
            return new ObjectMapper()
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(readContent(file), DomainMetadata.class);
        }

        @Test
        @DisplayName("entity-level and action-level routeAccess are extracted and PUBLIC is written explicitly")
        void routeAccessReachesMetadataAndPublicWrittenExplicitly() throws IOException {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.PUBLIC)", "", """
                        @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                        @Action(name = "approve", label = "Approve")
                        public void approve() {
                        }

                        @RouteAccess(RouteAccess.Level.PUBLIC)
                        @Action(name = "track", label = "Track")
                        public void track() {
                        }
                    """));

            assertThat(compilation).succeeded();
            String metadataJson = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow());
            assertThat(metadataJson).contains("\"routeAccess\" : \"PUBLIC\"");

            DomainMetadata dm = readDomainMetadata(compilation);
            assertThat(dm.routeAccess()).isEqualTo(RouteAccess.PUBLIC);

            ActionMetadata approve = dm.actions().stream()
                    .filter(a -> a.name().equals("approve"))
                    .findFirst().orElseThrow();
            assertThat(approve.routeAccess()).isEqualTo(RouteAccess.AUTHENTICATED);

            ActionMetadata track = dm.actions().stream()
                    .filter(a -> a.name().equals("track"))
                    .findFirst().orElseThrow();
            assertThat(track.routeAccess()).isEqualTo(RouteAccess.PUBLIC);
        }

        @Test
        @DisplayName("permissions are extracted in declaration order on entity and action")
        void permissionsOrderPreserved() throws IOException {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.AUTHENTICATED)",
                    ", permissions = {\"order:read\", \"order:write\", \"order:admin\"}", """
                        @Action(name = "approve", label = "Approve",
                                permissions = {"order:approve", "order:audit"})
                        public void approve() {
                        }
                    """));

            assertThat(compilation).succeeded();
            DomainMetadata dm = readDomainMetadata(compilation);
            assertThat(dm.permissions()).containsExactly("order:read", "order:write", "order:admin");

            ActionMetadata approve = dm.actions().stream()
                    .filter(a -> a.name().equals("approve"))
                    .findFirst().orElseThrow();
            assertThat(approve.permissions()).containsExactly("order:approve", "order:audit");
        }

        @Test
        @DisplayName("an inheriting action carries null routeAccess and empty permissions")
        void inheritingActionCarriesNullRouteAccessAndEmptyPermissions() throws IOException {
            Compilation compilation = compileWithProcessor(order(
                    "@RouteAccess(RouteAccess.Level.AUTHENTICATED)",
                    ", permissions = {\"order:read\"}", """
                        @Action(name = "submit", label = "Submit")
                        public void submit() {
                        }
                    """));

            assertThat(compilation).succeeded();
            DomainMetadata dm = readDomainMetadata(compilation);
            assertThat(dm.routeAccess()).isEqualTo(RouteAccess.AUTHENTICATED);
            assertThat(dm.permissions()).containsExactly("order:read");

            ActionMetadata submit = dm.actions().stream()
                    .filter(a -> a.name().equals("submit"))
                    .findFirst().orElseThrow();
            assertThat(submit.routeAccess()).isNull();
            assertThat(submit.permissions()).isEmpty();
        }

        @Test
        @DisplayName("-Aexeris.strict reports @RouteAccess and permissions neither as inert nor as unread")
        void strictDoesNotReportRouteAccessOrPermissionsAsInert() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(order("@RouteAccess(RouteAccess.Level.AUTHENTICATED)",
                            ", permissions = {\"order:read\"}", """
                        @RouteAccess(RouteAccess.Level.PUBLIC)
                        @Action(name = "track", label = "Track")
                        public void track() {
                        }

                        @Action(name = "approve", label = "Approve", permissions = {"order:approve"})
                        public void approve() {
                        }
                    """));

            assertThat(compilation).succeeded();
            assertThat(compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .noneMatch(m -> m.contains("@RouteAccess is set")
                            || m.contains("@ExerisDomain.permissions is set")
                            || m.contains("@Action.permissions is set")))
                    .isTrue();
        }
    }

    @Nested
    @DisplayName("Stream frame names — reserved names and the result frame (EXT-PROC-1016, EXT-PROC-1017)")
    class StreamFrameNameTests {

        private static final String RESERVED_EVENT = "[Exeris] EXT-PROC-1016: ";
        private static final String RESULT_FRAME = "[Exeris] EXT-PROC-1017: ";

        private JavaFileObject order(String typeAnnotations, String methods) {
            return JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.DomainEvent;
                    import eu.exeris.sdk.annotation.DomainEvent.Trigger;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders")
                    %s
                    public class Order { private java.util.UUID id;
                    %s
                    }
                    """.formatted(typeAnnotations, methods));
        }

        @Test
        @DisplayName("a streaming action compiles without a warning, and is extracted as streaming")
        void streamingActionRaisesNoWarning() throws IOException {
            Compilation compilation = compileWithProcessor(order(
                    "@DomainEvent(name = \"OrderTracked\", trigger = Trigger.ACTION, action = \"trackShipment\", "
                            + "topic = \"orders.x\")",
                    """
                        @Action(name = "trackShipment", label = "Track", streaming = true)
                        public void trackShipment() {
                        }

                        @Action(name = "watchPrice", label = "Watch", streaming = true,
                                streamEventType = "PriceMoved")
                        public void watchPrice() {
                        }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            String json = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow());
            assertThat(json).contains("\"streaming\" : true");
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"stream-error", "keep-alive", "message", "open", "error"})
        @DisplayName("a @DomainEvent named like a reserved frame or an EventSource event type is refused")
        void reservedEventNameIsRefused(String reserved) {
            Compilation compilation = compileWithProcessor(order(
                    "@DomainEvent(name = \"" + reserved + "\", trigger = Trigger.UPDATE, topic = \"orders.x\")", ""));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(RESERVED_EVENT + "@DomainEvent \"" + reserved
                    + "\": the name is a frame name the generated streams reserve "
                    + "[stream-error, keep-alive, message, open, error]");
        }

        @ParameterizedTest(name = "{0}")
        @ValueSource(strings = {"stream-error", "keep-alive", "message", "open", "error"})
        @DisplayName("a streamEventType equal to a reserved frame name is refused at the @Action")
        void reservedStreamEventTypeIsRefused(String reserved) {
            Compilation compilation = compileWithProcessor(order("", """
                        @Action(name = "trackShipment", label = "Track", streaming = true,
                                streamEventType = "%s")
                        public void trackShipment() {
                        }
                    """.formatted(reserved)));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(RESULT_FRAME + "Streaming action \"trackShipment\": "
                    + "its result frame is named by @Action(streamEventType = \"" + reserved + "\"), which "
                    + "is a frame name the generated streams reserve");
            assertThat(compilation.errors().get(0).getLineNumber()).isEqualTo(11L);
        }

        @Test
        @DisplayName("a streamEventType equal to an event the action triggers is refused")
        void streamEventTypeNamingATriggeredEventIsRefused() {
            Compilation compilation = compileWithProcessor(order(
                    "@DomainEvent(name = \"ShipmentMoved\", trigger = Trigger.ACTION, action = \"trackShipment\", "
                            + "topic = \"orders.x\")",
                    """
                        @Action(name = "trackShipment", label = "Track", streaming = true,
                                streamEventType = "ShipmentMoved")
                        public void trackShipment() {
                        }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(RESULT_FRAME + "Streaming action \"trackShipment\": "
                    + "its result frame is named by @Action(streamEventType = \"ShipmentMoved\"), which is "
                    + "also the name of the @DomainEvent the action triggers");
        }

        @Test
        @DisplayName("with streamEventType blank, an action named like an event it triggers is refused")
        void actionNameNamingATriggeredEventIsRefused() {
            Compilation compilation = compileWithProcessor(order(
                    "@DomainEvent(name = \"track\", trigger = Trigger.ACTION, action = \"track\", topic = \"orders.x\")",
                    """
                        @Action(name = "track", label = "Track", streaming = true)
                        public void track() {
                        }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining(RESULT_FRAME + "Streaming action \"track\": its "
                    + "result frame is named by the action name \"track\" (streamEventType is blank)");
        }

        @Test
        @DisplayName("no refusal for an event of another action, or for a respond-once action")
        void unrelatedNamesAreNotRefused() {
            Compilation compilation = compileWithProcessor(order(
                    """
                    @DomainEvent(name = "ShipmentMoved", trigger = Trigger.ACTION, action = "cancel", topic = "orders.x")
                    @DomainEvent(name = "Cancelled", trigger = Trigger.ACTION, action = "cancel", topic = "orders.x")""",
                    """
                        @Action(name = "trackShipment", label = "Track", streaming = true,
                                streamEventType = "ShipmentMoved")
                        public void trackShipment() {
                        }

                        @Action(name = "cancel", label = "Cancel", streamEventType = "Cancelled")
                        public void cancel() {
                        }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
        }

        @Test
        @DisplayName("-Aexeris.strict does not report streamEventType: the TypeScript client reads it")
        void strictDoesNotReportStreamEventType() {
            Compilation compilation = javac()
                    .withProcessors(new ExerisDomainProcessor())
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .compile(order("", """
                        @Action(name = "trackShipment", label = "Track", streaming = true,
                                streamEventType = "ShipmentMoved")
                        public void trackShipment() {
                        }
                    """));

            assertThat(compilation).succeeded();
            assertThat(compilation.warnings().stream()
                    .map(d -> d.getMessage(java.util.Locale.ROOT))
                    .noneMatch(m -> m.contains("streamEventType"))).isTrue();
        }

        @Test
        @DisplayName("with streamEventType blank, an action named like an EventSource event type is refused")
        void actionNamedLikeAnEventSourceTypeIsRefused() {
            Compilation compilation = compileWithProcessor(order("", """
                        @Action(name = "open", label = "Open", streaming = true)
                        public void open() {
                        }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining(RESULT_FRAME + "Streaming action \"open\": its "
                    + "result frame is named by the action name \"open\" (streamEventType is blank), which "
                    + "is a frame name the generated streams reserve");
        }

        @Test
        @DisplayName("EventSource event types match case-sensitively: Error, Open and Message are not reserved")
        void eventSourceTypesAreCaseSensitive() {
            Compilation compilation = compileWithProcessor(order(
                    """
                    @DomainEvent(name = "Error", trigger = Trigger.UPDATE, topic = "orders.x")
                    @DomainEvent(name = "Open", trigger = Trigger.CREATE, topic = "orders.x")""",
                    """
                        @Action(name = "trackShipment", label = "Track", streaming = true,
                                streamEventType = "Message")
                        public void trackShipment() {
                        }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
        }
    }

    @Nested
    @DisplayName("Processor minors — -Aexeris.strict inert-attribute audit (T11)")
    class StrictModeInertAttributeTests {

        private long inertWarnings(Compilation compilation) {
            return compilation.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("no code generator consumes it"))
                    .count();
        }

        private long inertWarningCountFor(Compilation compilation, String attribute) {
            return compilation.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("no code generator consumes it")
                            && d.getMessage(null).contains(attribute + " is set"))
                    .count();
        }

        private boolean hasInertWarningFor(Compilation compilation, String attribute) {
            return compilation.warnings().stream()
                    .anyMatch(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("no code generator consumes it")
                            && d.getMessage(null).contains(attribute + " is set"));
        }

        @Test
        @DisplayName("Default build stays quiet even when an inert attribute is set")
        void defaultBuildDoesNotWarnOnInertAttribute() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(actionParamWithInertAttributes());

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("inert-attribute warnings with strict unset")
                    .isZero();
        }

        @Test
        @DisplayName("-Aexeris.strict no longer flags @Field.dataType (it is consumed now — Wave 1A)")
        void strictDoesNotWarnOnConsumedFieldDataType() {
            // Wave 1A wired @Field.dataType end-to-end (processor extract + reader
            // parity + emitters), so its INERT_ATTRIBUTES entry was removed; the
            // strict audit must NOT flag it as inert any more.
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(fieldWithConsumedDataType());

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@Field.dataType"))
                    .as("no inert warning naming @Field.dataType (now consumed)")
                    .isFalse();
            assertThat(inertWarnings(compilation))
                    .as("no inert warnings at all (dataType is the only attribute set)")
                    .isZero();
        }

        @Test
        @DisplayName("-Aexeris.strict does not warn on @ExerisDomain.primaryKeyField: the generators key the row by it")
        void strictDoesNotWarnOnPrimaryKeyField() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString(
                            "com.example.Invoice",
                            """
                            package com.example;
                            import eu.exeris.sdk.annotation.ExerisDomain;

                            @ExerisDomain(module = "billing", path = "/invoices",
                                          primaryKeyField = "invoiceNo")
                            public class Invoice { private java.util.UUID invoiceNo;
                            }
                            """));

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@ExerisDomain.primaryKeyField"))
                    .as("no inert warning naming @ExerisDomain.primaryKeyField")
                    .isFalse();
        }

        @Test
        @DisplayName("-Aexeris.strict warns on @ActionParam.helpText and not on description or required")
        void strictWarnsOnInertActionParamAttributes() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(actionParamWithInertAttributes());

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@ActionParam.helpText")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@ActionParam.description")).isFalse();
            assertThat(hasInertWarningFor(compilation, "@ActionParam.required")).isFalse();
            assertThat(inertWarnings(compilation))
                    .as("exactly one inert warning (helpText)")
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("-Aexeris.strict warns on @QueryParam unconsumed attributes")
        void strictWarnsOnInertQueryParamAttributes() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.QueryParam;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        private java.util.UUID id;

                        @Action(name = "search", label = "Search")
                        public void search(@QueryParam(value = "q", sanitize = false) String q) {
                        }
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@QueryParam.sanitize")).isTrue();
        }

        @Test
        @DisplayName("-Aexeris.strict warns on the access attributes nothing extracts")
        void strictWarnsOnInertAccessAttributes() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Action;

                    @ExerisDomain(module = "core", path = "/orders",
                            roles = {"ROLE_MANAGER"}, permissions = {"order:read"})
                    public class Order { private java.util.UUID id;
                        @Action(name = "approve", label = "Approve",
                                roles = {"ROLE_MANAGER"}, permissions = {"order:approve"})
                        public void approve() {
                        }
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@ExerisDomain.roles")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@ExerisDomain.permissions")).isFalse();
            assertThat(hasInertWarningFor(compilation, "@Action.roles")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@Action.permissions")).isFalse();
            assertThat(inertWarnings(compilation))
                    .as("two inert warnings, one per role attribute set")
                    .isEqualTo(2);
        }

        @Test
        @DisplayName("-Aexeris.strict is quiet on @ActionParam.required set to false")
        void strictIsQuietOnActionParamRequiredFalse() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;

                    @ExerisDomain(module = "core", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @Action(name = "approve", label = "Approve")
                        public void approve(
                                @ActionParam(label = "Reason", required = false) String reason) {
                        }
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            // required = false is an optional parameter, which the OpenAPI schema and the
            // TypeScript signature both carry.
            assertThat(hasInertWarningFor(compilation, "@ActionParam.required")).isFalse();
            assertThat(inertWarnings(compilation))
                    .as("no inert warning (only required is set)")
                    .isZero();
        }

        @Test
        @DisplayName("-Aexeris.strict warns on @EventSourced (no generator consumes it yet)")
        void strictWarnsOnInertEventSourcedAnnotation() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.EventSourced;

                    @ExerisDomain(module = "core", path = "/accounts")
                    @EventSourced
                    public class Account { private java.util.UUID id;
                        private String name;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@EventSourced"))
                    .as("warning naming @EventSourced")
                    .isTrue();
            assertThat(inertWarnings(compilation))
                    .as("exactly one inert warning (reported once per entity, not per attribute)")
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("Default build stays quiet even when @EventSourced is set")
        void defaultBuildDoesNotWarnOnEventSourced() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Account",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.EventSourced;

                    @ExerisDomain(module = "core", path = "/accounts")
                    @EventSourced
                    public class Account { private java.util.UUID id;
                        private String name;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("inert warnings with strict unset")
                    .isZero();
        }

        @Test
        @DisplayName("-Aexeris.strict is quiet when no inert attribute is set")
        void strictIsQuietWithoutInertAttributes() {
            JavaFileObject clean = JavaFileObjects.forSourceString(
                    "com.example.Widget",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name")
                        private String name;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(clean);

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("inert-attribute warnings when nothing inert is set")
                    .isZero();
        }

        private JavaFileObject fieldWithConsumedDataType() {
            return JavaFileObjects.forSourceString(
                    "com.example.Widget",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name", dataType = "text")
                        private String name;
                    }
                    """
            );
        }

        @Test
        @DisplayName("-Aexeris.strict reaches every registered inert attribute (the audit is driven by call sites)")
        void strictReachesEveryRegisteredInertAttribute() {
            // The registry is a list; the warnings come from warnInertAttributes call
            // sites. An entry whose annotation has no call site is unreachable and reads
            // as coverage while producing nothing — which is what @Action.path and
            // @ExerisDomain.apiVersion did. This fixture sets six registered attributes
            // at once — the saga ones on an @ExerisDomain entity carrying @Saga — so a
            // future entry added without its call site fails here rather than going quiet.
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(everyInertAttributeSet());

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@Action.path")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@Action.httpMethod")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@ExerisDomain.apiVersion")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@ActionParam.helpText")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@Saga.description")).isFalse();
            assertThat(hasInertWarningFor(compilation, "@SagaStep.description")).isFalse();
            assertThat(hasInertWarningFor(compilation, "@SagaStep.service")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@SagaStep.command")).isTrue();
            assertThat(inertWarnings(compilation))
                    .as("one warning per registered inert attribute, no more")
                    .isEqualTo(6);
        }

        @Test
        @DisplayName("-Aexeris.strict reaches a standalone @Saga and every repeat of a @SagaStep")
        void strictReachesStandaloneSagaAndRepeatedSteps() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(standaloneSagaWithInertAttributes());

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@Saga.description")).isFalse();
            assertThat(hasInertWarningFor(compilation, "@SagaStep.description")).isFalse();
            List<String> serviceWarnings = compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("@SagaStep.service"))
                    .toList();
            assertThat(serviceWarnings)
                    .as("one per step, both out of the synthesised @SagaSteps container")
                    .hasSize(2);
            assertThat(serviceWarnings.getFirst())
                    .contains("no code generator consumes it")
                    .contains("logs and returns CONTINUE")
                    .contains("nothing dispatches to the named service");
            // 2 × (service, command).
            assertThat(inertWarnings(compilation)).isEqualTo(4);
        }

        @Test
        @DisplayName("-Aexeris.strict reports @SagaStep.parallel and .timeout with the missing kernel contract")
        void strictReportsKernelGatedSagaStepAttributes() {
            // Both are extracted and read by no emitter: a FlowDefinition expresses neither
            // concurrent steps nor a per-step deadline. The consumed @Saga attributes (timeout,
            // maxRetries, version) and @SagaStep.compensation must stay quiet.
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Payment",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "Payment", timeout = "PT10M", maxRetries = 5, version = 2)
                    public class Payment {
                        @SagaStep(order = 1, name = "charge", service = "billing", command = "Charge",
                                compensation = "Refund", timeout = "PT5S", parallel = true)
                        public void charge() {
                        }
                        public void Refund() {
                        }
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("no code generator consumes it"))
                    .toList())
                    .as("the two attributes nothing dispatches and the two the kernel has no carrier for")
                    .allMatch(m -> m.contains("@SagaStep.service") || m.contains("@SagaStep.command")
                            || m.contains("@SagaStep.parallel") || m.contains("@SagaStep.timeout"))
                    .anyMatch(m -> m.contains("@SagaStep.parallel") && m.contains("FlowDefinition"))
                    .anyMatch(m -> m.contains("@SagaStep.timeout") && m.contains("FlowStepDescriptor"))
                    .hasSize(4);
        }

        @Test
        @DisplayName("Default build stays quiet on a standalone @Saga that sets every registered saga attribute")
        void defaultBuildDoesNotWarnOnSagaAttributes() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(standaloneSagaWithInertAttributes());

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("inert-attribute warnings with strict unset")
                    .isZero();
        }

        @Test
        @DisplayName("-Aexeris.strict reports @Action.httpMethod: every emitter serves and calls actions on POST")
        void strictReportsActionHttpMethodWithTheVerbActuallyServed() {
            // Extracted into ActionMetadata.httpMethod and read by no generator: the router,
            // the OpenAPI document and the TS service all use POST. Without this entry an author
            // writing httpMethod = "GET" hears nothing.
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(everyInertAttributeSet());

            assertThat(compilation).succeeded();
            List<String> httpMethodWarnings = compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("@Action.httpMethod"))
                    .toList();
            assertThat(httpMethodWarnings).hasSize(1);
            assertThat(httpMethodWarnings.getFirst())
                    .contains("no generator reads it")
                    .contains("POST {domainPath}/{id}/actions/{kebab-action-name}");
        }

        @Test
        @DisplayName("-Aexeris.strict is quiet on an @Action that omits path (SDK 0.11.0 gave it a default)")
        void strictIsQuietOnActionWithoutPath() {
            // Before SDK 0.11.0 `path` had no default, so every @Action carried it and
            // a working audit would have warned on all of them. Omitting it is legal
            // now, and the audit reports only what an author actually wrote.
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(actionWithoutPath());

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("inert warnings when the action sets nothing inert")
                    .isZero();
        }

        @Test
        @DisplayName("Default build stays quiet on @Action.path and @ExerisDomain.apiVersion too")
        void defaultBuildDoesNotWarnOnTheNewlyReachedEntries() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(everyInertAttributeSet());

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("inert-attribute warnings with strict unset")
                    .isZero();
        }

        @Test
        @DisplayName("-Aexeris.strict reaches every registered inert annotation, at all three targets (D6)")
        void strictReachesEveryRegisteredInertAnnotation() {
            // Same gate as the attribute one, for the other registry. INERT_ANNOTATIONS
            // is driven by warnInertAnnotations call sites, and until D6 there were only
            // type-level ones — so a FIELD- or METHOD-targeted entry would have been dead
            // on arrival. This fixture places all registered annotations at their
            // declared targets in one compilation unit.
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(everyInertAnnotationSet());

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@EventSourced")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@Blob")).isFalse();
            assertThat(hasInertWarningFor(compilation, "@RowLevelSecurity")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@Encrypted")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@RouteAccess")).isFalse();
            assertThat(inertWarnings(compilation))
                    .as("one warning per registered inert annotation occurrence, no more")
                    .isEqualTo(3);
        }

        @Test
        @DisplayName("-Aexeris.strict does not report @Blob as inert or unread")
        void strictDoesNotReportBlobAsInert() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(blobOnAFieldWithoutFieldAnnotation());

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@Blob")).isFalse();
        }

        @Test
        @DisplayName("-Aexeris.strict warns on @RowLevelSecurity and cites kernel ADR-012 §4c.1 and replacements")
        void strictWarnsOnRowLevelSecurity() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.security.RowLevelSecurity;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @RowLevelSecurity(policy = RowLevelSecurity.Policy.TENANT_ISOLATION)
                    public class Order {
                        private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@RowLevelSecurity")).isTrue();
            assertThat(compilation.warnings()).extracting(d -> d.getMessage(null))
                    .anyMatch(m -> m.contains("@RowLevelSecurity is set but no code generator consumes it")
                            && m.contains("Kernel ADR-012 §4c.1")
                            && m.contains("no principal session key at 1.0")
                            && m.contains("field-level encryption at rest outside kernel scope in every tier")
                            && m.contains("@ExerisDomain(dataScope = TENANT) for tenant isolation")
                            && m.contains("roles / permissions / @RouteAccess for role checks"));
        }

        @Test
        @DisplayName("-Aexeris.strict warns on @Encrypted and cites kernel ADR-012 §4c.1 and replacements")
        void strictWarnsOnEncrypted() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Secret",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.security.Encrypted;

                    @ExerisDomain(module = "core", path = "/secrets")
                    public class Secret {
                        private java.util.UUID id;
                        @Encrypted
                        private String payload;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@Encrypted")).isTrue();
            assertThat(compilation.warnings()).extracting(d -> d.getMessage(null))
                    .anyMatch(m -> m.contains("@Encrypted is set but no code generator consumes it")
                            && m.contains("Kernel ADR-012 §4c.1")
                            && m.contains("field-level encryption at rest outside kernel scope in every tier")
                            && m.contains("no principal session key at 1.0")
                            && m.contains("@ExerisDomain(dataScope = TENANT) for tenant isolation")
                            && m.contains("roles / permissions / @RouteAccess for role checks"));
        }

        @Test
        @DisplayName("-Aexeris.strict warns on @Field.encrypted and cites kernel ADR-012 §4c.1 and replacements")
        void strictWarnsOnFieldEncrypted() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Vault",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "core", path = "/vault")
                    public class Vault {
                        private java.util.UUID id;
                        @Field(label = "Secret Key", encrypted = true)
                        private String secretKey;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@Field.encrypted")).isTrue();
            assertThat(compilation.warnings()).extracting(d -> d.getMessage(null))
                    .anyMatch(m -> m.contains("@Field.encrypted is set but no code generator consumes it")
                            && m.contains("Kernel ADR-012 §4c.1")
                            && m.contains("field-level encryption at rest outside kernel scope in every tier")
                            && m.contains("no principal session key at 1.0")
                            && m.contains("@ExerisDomain(dataScope = TENANT) for tenant isolation")
                            && m.contains("roles / permissions / @RouteAccess for role checks"));
        }

        @Test
        @DisplayName("-Aexeris.strict does not report @RouteAccess as inert or unread")
        void strictDoesNotReportRouteAccessAsInert() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Route",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.RouteAccess;

                    @ExerisDomain(module = "core", path = "/routes")
                    @RouteAccess(RouteAccess.Level.AUTHENTICATED)
                    public class Route {
                        private java.util.UUID id;
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@RouteAccess")).isFalse();
        }

        @Test
        @DisplayName("@Schedule is refused at build time with EXT-PROC-1030 (kernel ADR-057 Amendment A1)")
        void scheduleIsRefusedAtBuildTime() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(scheduleOnAMethodWithoutAction());

            assertThat(compilation).failed();
            assertThat(compilation.errors()).extracting(d -> d.getMessage(null))
                    .anyMatch(m -> m.contains("EXT-PROC-1030")
                            && m.contains("@Schedule is refused at build time")
                            && m.contains("kernel issues no service principal at 1.0")
                            && m.contains("kernel ADR-057 Amendment A1"));
        }

        @Test
        @DisplayName("Default build stays quiet on the registered inert annotations")
        void defaultBuildDoesNotWarnOnTheNewAnnotationEntries() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(everyInertAnnotationSet());

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("inert warnings with strict unset")
                    .isZero();
        }

        private JavaFileObject everyInertAnnotationSet() {
            return JavaFileObjects.forSourceString(
                    "com.example.Document",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.EventSourced;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.security.Encrypted;
                    import eu.exeris.sdk.annotation.security.RowLevelSecurity;

                    @ExerisDomain(module = "core", path = "/documents")
                    @EventSourced
                    @RowLevelSecurity(policy = RowLevelSecurity.Policy.TENANT_ISOLATION)
                    public class Document { private java.util.UUID id;

                        @Encrypted
                        private String secret;

                        @Action(name = "archive", label = "Archive")
                        public void archive() {
                        }

                        @Action(name = "preview", label = "Preview")
                        public void preview() {
                        }
                    }
                    """
            );
        }

        private JavaFileObject blobOnAFieldWithoutFieldAnnotation() {
            return JavaFileObjects.forSourceString(
                    "com.example.Document",
                    """
                    package com.example;

                    import eu.exeris.kernel.spi.storage.blob.BlobRef;
                    import eu.exeris.sdk.annotation.Blob;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "core", path = "/documents", dataScope = ExerisDomain.DataScope.TENANT)
                    public class Document { private java.util.UUID id;
                        @Blob
                        private BlobRef content;
                    }
                    """
            );
        }

        private JavaFileObject scheduleOnAMethodWithoutAction() {
            return JavaFileObjects.forSourceString(
                    "com.example.Document",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Schedule;

                    @ExerisDomain(module = "core", path = "/documents")
                    public class Document { private java.util.UUID id;
                        @Schedule(every = "PT1H")
                        public void sweep() {
                        }
                    }
                    """
            );
        }

        private JavaFileObject everyInertAttributeSet() {
            return JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;
                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @ExerisDomain(module = "core", path = "/orders", apiVersion = "v1")
                    @Saga(name = "OrderApproval", description = "Approves an order end to end")
                    public class Order { private java.util.UUID id;
                        @Action(name = "approve", label = "Approve", path = "/{id}/approve",
                                httpMethod = "GET")
                        public void approve(
                                @ActionParam(label = "Reason",
                                        description = "Why this order is approved",
                                        helpText = "Say why",
                                        required = true) String reason) {
                        }

                        @SagaStep(order = 1, name = "reserve", description = "Holds the stock",
                                service = "stock", command = "Reserve")
                        public void reserve() {
                        }
                    }
                    """
            );
        }

        /**
         * A standalone {@code @Saga} class — the annotation's documented home, reached through
         * {@code processSaga} rather than the entity path — with a repeated {@code @SagaStep}, so
         * the audit is shown to see steps that came out of the synthesised container. Every
         * registered saga attribute is set once on the first step; the repeat sets only the two
         * the SDK requires.
         */
        private JavaFileObject standaloneSagaWithInertAttributes() {
            return JavaFileObjects.forSourceString(
                    "com.example.Checkout",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "Checkout", description = "Takes an order to payment")
                    public class Checkout {
                        @SagaStep(order = 1, name = "reserve", description = "Holds the stock",
                                service = "stock", command = "Reserve")
                        @SagaStep(order = 2, name = "charge", service = "billing", command = "Charge")
                        public void reserveAndCharge() {
                        }
                    }
                    """
            );
        }

        private JavaFileObject actionWithoutPath() {
            return JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Action;

                    @ExerisDomain(module = "core", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @Action(name = "approve", label = "Approve")
                        public void approve() {
                        }
                    }
                    """
            );
        }

        private JavaFileObject actionParamWithInertAttributes() {
            return JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Action;
                    import eu.exeris.sdk.annotation.ActionParam;

                    @ExerisDomain(module = "core", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @Action(name = "approve", label = "Approve")
                        public void approve(
                                @ActionParam(label = "Reason",
                                        description = "Why this order is approved",
                                        helpText = "Say why",
                                        required = true) String reason) {
                        }
                    }
                    """
            );
        }

        private JavaFileObject domainEvent(String eventAttributes) {
            return JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.DomainEvent;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "core", path = "/orders")
                    @DomainEvent(trigger = DomainEvent.Trigger.CREATE, topic = "orders.created"%s)
                    public class Order { private java.util.UUID id;
                        @Field(label = "Total") private String total;
                    }
                    """.formatted(eventAttributes)
            );
        }

        @Test
        @DisplayName("-Aexeris.strict warns on unconsumed @DomainEvent attributes, with the inert-attribute id")
        void strictWarnsOnInertDomainEventAttributes() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(domainEvent(", description = \"Order created\", retentionDays = 90"));

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@DomainEvent.description")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@DomainEvent.retentionDays")).isTrue();
            assertThat(inertWarnings(compilation)).as("one warning per inert attribute").isEqualTo(2);
            assertThat(compilation.warnings().stream()
                    .filter(d -> d.getMessage(null).contains("@DomainEvent.retentionDays"))
                    .allMatch(d -> d.getMessage(null).contains("EXT-PROC-1201")))
                    .as("the warning carries the strict-inert-attribute diagnostic id")
                    .isTrue();
        }

        @Test
        @DisplayName("-Aexeris.strict stays quiet on the @DomainEvent attributes a generator reads")
        void strictDoesNotWarnOnConsumedDomainEventAttributes() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(domainEvent(", name = \"OrderPlaced\", includeFields = {\"total\"}, "
                            + "excludeFields = {}, sensitiveFields = {\"total\"}"));

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation)).as("trigger, topic, name, includeFields, "
                    + "excludeFields and sensitiveFields are all read").isZero();
        }

        @Test
        @DisplayName("-Aexeris.strict warns on an unconsumed attribute of a nested @DomainEvent class")
        void strictWarnsOnInertAttributeOfNestedDomainEvent() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString(
                            "com.example.Order",
                            """
                            package com.example;

                            import eu.exeris.sdk.annotation.ExerisDomain;
                            import eu.exeris.sdk.annotation.DomainEvent;

                            @ExerisDomain(module = "core", path = "/orders")
                            public class Order { private java.util.UUID id;
                                @DomainEvent(trigger = DomainEvent.Trigger.CREATE, topic = "orders.created",
                                        useOutbox = false)
                                public static class OrderCreated {
                                }
                            }
                            """));

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@DomainEvent.useOutbox")).isTrue();
        }

        @Test
        @DisplayName("-Aexeris.strict warns that a nested @DomainEvent class ignores name, and the class name wins")
        void strictWarnsThatNestedDomainEventIgnoresName() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(nestedEventNamed(", name = \"OrderShipped\""));

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@DomainEvent.name")).isTrue();
        }

        @Test
        @DisplayName("A nested @DomainEvent class without name draws no name warning under -Aexeris.strict")
        void strictStaysQuietOnNestedDomainEventWithoutName() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(nestedEventNamed(""));

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@DomainEvent.name")).isFalse();
        }

        @Test
        @DisplayName("A default build stays quiet when a nested @DomainEvent class sets name")
        void defaultBuildStaysQuietOnNestedDomainEventName() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(nestedEventNamed(", name = \"OrderShipped\""));

            assertThat(compilation).succeeded();
            assertThat(hasInertWarningFor(compilation, "@DomainEvent.name")).isFalse();
        }

        private JavaFileObject nestedEventNamed(String extraAttributes) {
            return JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.DomainEvent;

                    @ExerisDomain(module = "core", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @DomainEvent(trigger = DomainEvent.Trigger.CREATE, topic = "orders.shipped"%s)
                        public static class Shipped {
                        }
                    }
                    """.formatted(extraAttributes));
        }

        @Test
        @DisplayName("Default build stays quiet when an inert @DomainEvent attribute is set")
        void defaultBuildDoesNotWarnOnInertDomainEventAttribute() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(domainEvent(", description = \"Order created\", retentionDays = 90"));

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation)).isZero();
        }

        private Compilation strictCompileOf(String className, String source) {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example." + className, source));
            assertThat(compilation).succeeded();
            return compilation;
        }

        private String entityWithField(String fieldAnnotations) {
            return """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Relationship;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        %s
                        private String name;
                    }
                    """.formatted(fieldAnnotations);
        }

        @Test
        @DisplayName("@Validation: an unread attribute warns under strict on a field with and without @Field")
        void strictWarnsOnInertValidationAttributes() {
            assertThat(inertWarningCountFor(strictCompileOf("Widget",
                    entityWithField("@Field(label = \"Name\") @Validation(email = true)")),
                    "@Validation.email")).isEqualTo(1);
            assertThat(inertWarningCountFor(strictCompileOf("Widget",
                    entityWithField("@Validation(message = \"bad\")")),
                    "@Validation.message")).isEqualTo(1);
        }

        @Test
        @DisplayName("@Validation: the consumed bounds and an untouched default stay quiet")
        void strictIsQuietOnConsumedValidationAttributes() {
            assertThat(inertWarnings(strictCompileOf("Widget",
                    entityWithField("@Field(label = \"Name\") @Validation(minLength = 2, maxLength = 9, "
                            + "pattern = \"[a-z]+\")")))).isZero();
            assertThat(inertWarnings(strictCompileOf("Widget",
                    entityWithField("@Validation")))).isZero();
        }

        @Test
        @DisplayName("@Relationship: an unread attribute warns under strict, the consumed ones do not")
        void strictReportsInertRelationshipAttributes() {
            assertThat(inertWarningCountFor(strictCompileOf("Widget",
                    entityWithField("@Relationship(targetEntity = Object.class, displayField = \"name\", searchable = true)")),
                    "@Relationship.searchable")).isEqualTo(1);
            assertThat(inertWarnings(strictCompileOf("Widget",
                    entityWithField("@Relationship(targetEntity = Object.class, displayField = \"name\")"))))
                    .isZero();
        }

        @Test
        @DisplayName("@PrimaryKey: a refused strategy gets the error alone, not the strict audit as well")
        void refusedPrimaryKeyStrategyIsNotAudited() {
            Compilation refused = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example.Order", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.PrimaryKey;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        @PrimaryKey(strategy = PrimaryKey.Strategy.SEQUENCE) private java.util.UUID orderId;
                    }
                    """));

            assertThat(refused).hadErrorContaining("EXT-PROC-1021");
            assertThat(inertWarningCountFor(refused, "@PrimaryKey.strategy")).isZero();
        }

        private String graphEntity(String graphAnnotation, String edgeAnnotations) {
            return """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Graph;
                    import eu.exeris.sdk.annotation.GraphEdge;
                    import eu.exeris.sdk.annotation.GraphEdges;

                    @ExerisDomain(module = "core", path = "/orders")
                    %s
                    public class Order { private java.util.UUID id;
                        %s
                        private String owner;
                    }
                    """.formatted(graphAnnotation, edgeAnnotations);
        }

        @Test
        @DisplayName("@Graph: an unread attribute warns under strict, nodeClass does not")
        void strictReportsInertGraphAttributes() {
            Compilation inert = strictCompileOf("Order",
                    graphEntity("@Graph(nodeClass = \"Order\", idProperty = \"orderId\")", ""));
            assertThat(hasInertWarningFor(inert, "@Graph.idProperty")).isTrue();
            assertThat(hasInertWarningFor(inert, "@Graph.nodeClass")).isFalse();
            assertThat(inertWarnings(strictCompileOf("Order",
                    graphEntity("@Graph(nodeClass = \"Order\")", "")))).isZero();
        }

        @Test
        @DisplayName("@GraphEdge: an unread attribute warns once per repeated edge, type and target do not")
        void strictReportsInertGraphEdgeAttributes() {
            Compilation single = strictCompileOf("Order", graphEntity("@Graph",
                    "@GraphEdge(type = \"OWNED_BY\", targetLabel = \"User\", upsert = true)"));
            assertThat(inertWarnings(single)).isEqualTo(1);
            assertThat(hasInertWarningFor(single, "@GraphEdge.upsert")).isTrue();
            assertThat(inertWarnings(strictCompileOf("Order", graphEntity("@Graph",
                    "@GraphEdge(type = \"OWNED_BY\", targetLabel = \"User\", bidirectional = true,"
                            + " direction = GraphEdge.Direction.INCOMING, staticWeight = 2.0,"
                            + " weightField = \"score\")")))).isZero();

            Compilation repeated = strictCompileOf("Order", graphEntity("@Graph",
                    "@GraphEdge(type = \"OWNED_BY\", targetLabel = \"User\", weighted = true)"
                            + " @GraphEdge(type = \"BILLED_TO\", targetLabel = \"Account\", weighted = true)"));
            assertThat(inertWarnings(repeated)).isEqualTo(2);

            assertThat(inertWarnings(strictCompileOf("Order", graphEntity("@Graph",
                    "@GraphEdge(type = \"OWNED_BY\", targetLabel = \"User\")")))).isZero();
        }

        private String view(String extraAttributes) {
            return """
                    package com.example;

                    import eu.exeris.sdk.annotation.View;

                    @View(name = "Landing", kind = View.Kind.PAGE, route = "/landing", title = "Landing"%s)
                    public final class Landing {
                    }
                    """.formatted(extraAttributes);
        }

        @Test
        @DisplayName("@View: titleKey warns under strict, the consumed attributes (layout included) do not")
        void strictReportsInertViewAttributes() {
            Compilation compilation = strictCompileOf("Landing",
                    view(", titleKey = \"landing.title\", layout = \"wide\""));
            assertThat(hasInertWarningFor(compilation, "@View.titleKey")).isTrue();
            assertThat(hasInertWarningFor(compilation, "@View.layout")).isFalse();
            assertThat(inertWarnings(strictCompileOf("Landing", view("")))).isZero();
        }

        @Test
        @DisplayName("@InternalApi: reported once per entity under strict, silent without it")
        void strictReportsInternalApiAnnotation() {
            String source = """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.InternalApi;

                    @ExerisDomain(module = "core", path = "/widgets")
                    @InternalApi
                    public class Widget { private java.util.UUID id; }
                    """;
            Compilation strict = strictCompileOf("Widget", source);
            assertThat(strict.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("@InternalApi is set but no code generator consumes it"))
                    .count()).isEqualTo(1);

            Compilation quiet = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example.Widget", source));
            assertThat(quiet).succeeded();
            assertThat(quiet.warnings().stream()
                    .filter(d -> d.getMessage(null) != null && d.getMessage(null).contains("@InternalApi"))
                    .count()).isZero();
        }
    }

    @Nested
    @DisplayName("ADR-042 baseline trust (T16) — sourceDigest + schemaVersion siblings")
    class BaselineTrustTests {

        private final ObjectMapper mapper = new ObjectMapper()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

        @Test
        @DisplayName("Domain JSON stamps sourceDigest + current schemaVersion as siblings of DomainMetadata")
        void stampsBaselineTrustSiblings() throws IOException {
            String source = """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @Field(label = "Number")
                        private String number;
                    }
                    """;

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example.Order", source));

            assertThat(compilation).succeeded();
            Optional<JavaFileObject> file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json");
            assertThat(file).isPresent();
            String json = readContent(file.get());

            // Two reads of one file: BaselineTrust picks up just the trust fields…
            BaselineTrust trust = mapper.readValue(json, BaselineTrust.class);
            assertThat(trust.schemaVersion()).isEqualTo(SchemaVersion.CURRENT);
            assertThat(trust.sourceDigest()).isNotBlank();
            // …and equals SourceDigest.of over the SAME source text the -io reader will recompute
            assertThat(trust.sourceDigest()).isEqualTo(SourceDigest.of(source));
            // checkBaselineTrust's gate is exactly this — schema is current ⇒ trusted
            assertThat(SchemaVersion.isCurrent(trust.schemaVersion())).isTrue();

            // …while a DomainMetadata read of the SAME file ignores the trust fields
            DomainMetadata dm = mapper.readValue(json, DomainMetadata.class);
            assertThat(dm.entityName()).isEqualTo("Order");
            assertThat(dm.module()).isEqualTo("sales");
        }

        @Test
        @DisplayName("Degraded path (no source text) stamps schemaVersion only, omits sourceDigest")
        void degradedPathOmitsDigest() throws IOException {
            DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                    .module("sales").path("/orders").build();

            // source == null simulates an environment without the javac Tree API
            var node = ExerisDomainProcessor.buildMetadataNode(mapper, metadata, null);
            String json = mapper.writeValueAsString(node);

            // sourceDigest is omitted (not an explicit JSON null), schemaVersion still stamped
            assertThat(node.has("sourceDigest")).isFalse();
            BaselineTrust trust = mapper.readValue(json, BaselineTrust.class);
            assertThat(trust.sourceDigest()).isNull();
            assertThat(trust.schemaVersion()).isEqualTo(SchemaVersion.CURRENT);
            // still a valid DomainMetadata baseline
            assertThat(mapper.readValue(json, DomainMetadata.class).entityName()).isEqualTo("Order");
        }

        @Test
        @DisplayName("A standalone @Saga entity is also stamped with baseline-trust fields")
        void sagaEntityAlsoStamped() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga", timeout = "PT30M", maxRetries = 3)
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "validate", service = "order-service",
                                command = "ValidateCommand", compensation = "CancelCommand")
                        public void step1() {}
                        public void CancelCommand() {}
                    }
                    """
            );

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            Optional<JavaFileObject> file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/OrderSaga.json");
            assertThat(file).isPresent();
            String json = readContent(file.get());

            BaselineTrust trust = mapper.readValue(json, BaselineTrust.class);
            assertThat(trust.schemaVersion()).isEqualTo(SchemaVersion.CURRENT);
            assertThat(trust.sourceDigest()).isNotBlank();
        }

        @Test
        @DisplayName("A @Saga without @ExerisDomain is written with standaloneSaga true beside the trust fields")
        void standaloneSagaCarriesItsKey() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.OrderSaga",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @Saga(name = "OrderSaga")
                    public class OrderSaga {
                        @SagaStep(order = 1, name = "validate", service = "order-service",
                                command = "ValidateCommand", compensation = "CancelCommand")
                        public void step1() {}
                        public void CancelCommand() {}
                    }
                    """);

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            JavaFileObject file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/OrderSaga.json").orElseThrow();
            var tree = mapper.readTree(readContent(file));
            assertThat(tree.path("standaloneSaga").isBoolean()).isTrue();
            assertThat(tree.path("standaloneSaga").asBoolean()).isTrue();
            assertThat(tree.has("schemaVersion")).isTrue();
        }

        @Test
        @DisplayName("An @ExerisDomain entity that declares a @Saga is written without a standaloneSaga key")
        void entitySagaHasNoStandaloneKey() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.domain.Order",
                    """
                    package com.example.domain;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Saga;
                    import eu.exeris.sdk.annotation.SagaStep;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @Saga(name = "OrderSaga")
                    public class Order {
                        private java.util.UUID id;
                        @SagaStep(order = 1, name = "validate", service = "order-service",
                                command = "ValidateCommand", compensation = "CancelCommand")
                        public void step1() {}
                        public void CancelCommand() {}
                    }
                    """);

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            JavaFileObject file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow();
            assertThat(mapper.readTree(readContent(file)).has("standaloneSaga")).isFalse();
        }

        @Test
        @DisplayName("The tree of a type that is not a standalone saga is the tree written without the flag")
        void entityTreeIsUnchangedByTheFlagParameter() {
            DomainMetadata metadata = DomainMetadata.builder("Order", "com.example.domain")
                    .module("sales").path("/orders").build();

            var plain = ExerisDomainProcessor.buildMetadataNode(mapper, metadata, "class Order {}");
            var notStandalone = ExerisDomainProcessor.buildMetadataNode(mapper, metadata, "class Order {}", false);
            var standalone = ExerisDomainProcessor.buildMetadataNode(mapper, metadata, "class Order {}", true);

            assertThat(notStandalone).isEqualTo(plain);
            assertThat(notStandalone.has("standaloneSaga")).isFalse();
            assertThat(standalone.path("standaloneSaga").asBoolean()).isTrue();
        }
    }

    @Nested
    @DisplayName("Capability modules (PR-E) — capability_*.json extraction")
    class CapabilityModuleTests {

        @Test
        @DisplayName("@CapabilityModule with single @Provides/@Requires emits capability JSON")
        void shouldExtractSingleProvidesAndRequires() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.BillingModule",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.capability.CapabilityModule;
                    import eu.exeris.sdk.annotation.capability.CapabilityLifecycle;
                    import eu.exeris.sdk.annotation.capability.Provides;
                    import eu.exeris.sdk.annotation.capability.Requires;

                    interface PaymentApi {}
                    interface LedgerApi {}

                    @CapabilityModule
                    @CapabilityLifecycle
                    @Provides(service = PaymentApi.class, version = "1.2.0")
                    @Requires(service = LedgerApi.class, versionRange = "[1.0,2.0)")
                    public class BillingModule {}
                    """
            );

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            Optional<JavaFileObject> file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/capability_BillingModule.json");
            assertThat(file).isPresent();

            String json = readContent(file.get());
            assertThat(json)
                    .contains("\"name\" : \"BillingModule\"")
                    .contains("\"qualifiedName\" : \"com.example.BillingModule\"")
                    .contains("com.example.PaymentApi")
                    .contains("\"version\" : \"1.2.0\"")
                    .contains("com.example.LedgerApi")
                    .contains("[1.0,2.0)")
                    // @CapabilityLifecycle present on the module -> it owns its lifecycle
                    .contains("\"lifecycleOwner\" : \"com.example.BillingModule\"");
        }

        @Test
        @DisplayName("repeatable @Provides (container form) are all captured")
        void shouldExtractRepeatableProvides() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.MultiModule",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.capability.CapabilityModule;
                    import eu.exeris.sdk.annotation.capability.Provides;

                    interface AlphaApi {}
                    interface BetaApi {}

                    @CapabilityModule
                    @Provides(service = AlphaApi.class, version = "1.0")
                    @Provides(service = BetaApi.class)
                    public class MultiModule {}
                    """
            );

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            Optional<JavaFileObject> file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/capability_MultiModule.json");
            assertThat(file).isPresent();

            String json = readContent(file.get());
            assertThat(json)
                    .contains("com.example.AlphaApi")
                    .contains("com.example.BetaApi");
            // BetaApi has no version -> NON_NULL omits the version field (no "version" : "")
            assertThat(json).doesNotContain("\"version\" : \"\"");
            // no @CapabilityLifecycle -> lifecycleOwner omitted (NON_NULL)
            assertThat(json).doesNotContain("lifecycleOwner");
        }
    }

    @Nested
    @DisplayName("Presentation views (RFC-2026-06-28) — view_*.json extraction")
    class ViewExtractionTests {

        // ObjectMapper that tolerates the ViewJson wrapper's name/packageName/
        // qualifiedName siblings when reading the nested ViewMetadata back out, and
        // the @JsonInclude(NON_NULL) absence of unset fields.
        private final ObjectMapper mapper = new ObjectMapper()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

        /**
         * The first-slice fixture (RFC-2026-06-28 §1): a PAGE @View with two
         * regions. The {@code body} region's block class carries two @Block+@Bind
         * members, one of which is a nested block class (recursion → children).
         * Bindings exercise both STATIC and ENTITY sources.
         *
         * <pre>
         * ProductLanding (@View PAGE /products)
         *   ├─ header → HeaderRegion
         *   │     └─ @Block(HERO)  @Bind(STATIC)         "banner"
         *   └─ body   → BodyRegion
         *         ├─ @Block(GRID)  → ProductCard (recurse)
         *         │     └─ @Block(CARD) @Bind(ENTITY ref=Product path=name)
         *         └─ @Block(LIST)  @Bind(ENTITY ref=Product path=tags)  "related"
         * </pre>
         */
        private JavaFileObject productLandingFixture() {
            return JavaFileObjects.forSourceString(
                    "com.example.view.ProductLanding",
                    """
                    package com.example.view;

                    import eu.exeris.sdk.annotation.View;
                    import eu.exeris.sdk.annotation.Region;
                    import eu.exeris.sdk.annotation.Block;
                    import eu.exeris.sdk.annotation.Block.BlockType;
                    import eu.exeris.sdk.annotation.Bind;
                    import eu.exeris.sdk.annotation.Bind.Source;

                    @View(name = "ProductLanding", kind = View.Kind.PAGE,
                          route = "/products", title = "Products")
                    public final class ProductLanding {

                        // Region order is source declaration order: header, then body.
                        @Region(slot = "header")
                        HeaderRegion header;

                        // Blank slot → derived from the member name ("body").
                        @Region
                        BodyRegion body;

                        // A region class: its @Block members become the region's nodes.
                        static final class HeaderRegion {
                            @Block(type = BlockType.HERO)
                            @Bind(source = Source.STATIC)
                            String banner;
                        }

                        static final class BodyRegion {
                            // A @Block whose TYPE is itself block-shaped → children (recursion).
                            @Block(type = BlockType.GRID)
                            ProductCard grid;

                            // A @Block + @Bind(ENTITY) leaf-ish node (its String type
                            // has no @Block members, so no children).
                            @Block(type = BlockType.LIST)
                            @Bind(source = Source.ENTITY, ref = "Product", path = "tags")
                            String related;
                        }

                        static final class ProductCard {
                            @Block(type = BlockType.CARD)
                            @Bind(source = Source.ENTITY, ref = "Product", path = "name")
                            String title;
                        }
                    }
                    """
            );
        }

        @Test
        @DisplayName("@View PAGE emits view_*.json with the wrapper identity")
        void emitsViewJsonWithIdentity() throws IOException {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(productLandingFixture());

            assertThat(compilation).succeeded();
            Optional<JavaFileObject> file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/view_ProductLanding.json");
            assertThat(file).isPresent();

            String json = readContent(file.get());
            assertThat(json)
                    .contains("\"name\" : \"ProductLanding\"")
                    .contains("\"packageName\" : \"com.example.view\"")
                    .contains("\"qualifiedName\" : \"com.example.view.ProductLanding\"");
        }

        @Test
        @DisplayName("The emitted JSON deserializes to the expected ViewMetadata tree")
        void deserializesToExpectedTree() throws IOException {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(productLandingFixture());

            assertThat(compilation).succeeded();
            String json = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT,
                    "exeris-metadata/view_ProductLanding.json").orElseThrow());

            // Read the nested ViewMetadata out of the wrapper (the mapper ignores
            // the name/packageName/qualifiedName siblings).
            ViewMetadata view = mapper.readTree(json).get("view") != null
                    ? mapper.treeToValue(mapper.readTree(json).get("view"), ViewMetadata.class)
                    : mapper.readValue(json, ViewMetadata.class);

            // --- View root ---
            assertThat(view.name()).isEqualTo("ProductLanding");
            assertThat(view.effectiveKind()).isEqualTo(ViewKind.PAGE);
            assertThat(view.route()).isEqualTo("/products");
            assertThat(view.title()).isEqualTo("Products");

            // --- Regions in source declaration order: header, then body ---
            assertThat(view.regions()).hasSize(2);
            RegionMetadata header = view.regions().get(0);
            RegionMetadata body = view.regions().get(1);
            assertThat(header.slot()).isEqualTo("header");
            // Blank @Region.slot derives the slot from the member name.
            assertThat(body.slot()).isEqualTo("body");

            // --- header region: a single HERO block bound STATIC ---
            assertThat(header.components()).hasSize(1);
            ComponentNodeMetadata hero = header.components().get(0);
            assertThat(hero.effectiveType()).isEqualTo(BlockType.HERO);
            assertThat(hero.binding()).isNotNull();
            assertThat(hero.binding().effectiveSource()).isEqualTo(BindSource.STATIC);
            assertThat(hero.children()).isEmpty();

            // --- body region: a GRID (with children via recursion) then a LIST leaf ---
            assertThat(body.components()).hasSize(2);
            ComponentNodeMetadata grid = body.components().get(0);
            ComponentNodeMetadata related = body.components().get(1);

            assertThat(grid.effectiveType()).isEqualTo(BlockType.GRID);
            // The GRID's TYPE is ProductCard → its @Block member is a child node.
            assertThat(grid.children()).hasSize(1);
            ComponentNodeMetadata card = grid.children().get(0);
            assertThat(card.effectiveType()).isEqualTo(BlockType.CARD);
            BindingMetadata cardBinding = card.binding();
            assertThat(cardBinding).isNotNull();
            assertThat(cardBinding.effectiveSource()).isEqualTo(BindSource.ENTITY);
            assertThat(cardBinding.ref()).isEqualTo("Product");
            assertThat(cardBinding.path()).isEqualTo("name");

            assertThat(related.effectiveType()).isEqualTo(BlockType.LIST);
            assertThat(related.children()).isEmpty();
            BindingMetadata relatedBinding = related.binding();
            assertThat(relatedBinding).isNotNull();
            assertThat(relatedBinding.effectiveSource()).isEqualTo(BindSource.ENTITY);
            assertThat(relatedBinding.ref()).isEqualTo("Product");
            assertThat(relatedBinding.path()).isEqualTo("tags");
        }

        @Test
        @DisplayName("@View is consumed, so -Aexeris.strict emits NO inert warning for it (RFC-2026-06-28 §4)")
        void strictDoesNotFlagViewAsInert() {
            // The codegen-ts presentation-IR emitter (view-gen) now consumes
            // view_*.json, so @View is no longer inert (consumption = Java∪TS
            // union). Strict mode must therefore stay silent about @View — both
            // with strict unset (always quiet) and with strict enabled.
            Compilation quiet = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(productLandingFixture());
            assertThat(quiet).succeeded();
            long quietInert = quiet.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("no code generator consumes it"))
                    .count();
            assertThat(quietInert)
                    .as("inert warnings with strict unset")
                    .isZero();

            // Strict build: a @View-only compilation must produce ZERO inert
            // warnings naming @View (the INERT_ANNOTATIONS @View entry was removed
            // in lock-step with wiring the ViewGenerator).
            Compilation strict = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(productLandingFixture());
            assertThat(strict).succeeded();
            long viewInert = strict.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("no code generator consumes it")
                            && d.getMessage(null).contains("@View"))
                    .count();
            assertThat(viewInert)
                    .as("strict mode must NOT name @View as inert — it is now consumed by the codegen-ts emitter")
                    .isZero();
        }

        @Test
        @DisplayName("@Bind(STATIC/NONE) carrying ref/path/expression/language warns at the @Bind; a SLOT block's ref and a data source's expression do not")
        void staticBindWithDataAttributesWarnsAtTheDeclaration() {
            // STATIC / NONE draws from nothing, so an expression or a language on it is an author
            // mistake, not the G1 relational gap or a G2 stream — diagnosed here, where the author
            // can fix it, not only in a comment in the emitted template.
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.view.WrongAttrs",
                    """
                    package com.example.view;

                    import eu.exeris.sdk.annotation.View;
                    import eu.exeris.sdk.annotation.Region;
                    import eu.exeris.sdk.annotation.Block;
                    import eu.exeris.sdk.annotation.Block.BlockType;
                    import eu.exeris.sdk.annotation.Bind;
                    import eu.exeris.sdk.annotation.Bind.Source;

                    @View(name = "WrongAttrs")
                    public final class WrongAttrs {
                        @Region(slot = "main")
                        Main main;

                        static final class Main {
                            @Block(type = BlockType.HERO, props = "Welcome")
                            @Bind(source = Source.STATIC, expression = "greeting of user")
                            String staticWithExpression;

                            // source defaults to NONE: a forgotten source = ENTITY.
                            @Block(type = BlockType.CARD)
                            @Bind(ref = "Order", path = "total")
                            String noneWithRefAndPath;

                            // On a SLOT block the ref names the slot, whatever the source.
                            @Block(type = BlockType.SLOT)
                            @Bind(ref = "aside")
                            String slot;

                            // A data source with an expression is the G1 gap, not a mistake.
                            @Block(type = BlockType.LIST)
                            @Bind(source = Source.ENTITY, ref = "Order", expression = "lines of current")
                            String entityWithExpression;
                        }
                    }
                    """);

            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(source);

            assertThat(compilation).succeeded();
            java.util.List<String> wrongAttr = compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("draws from nothing"))
                    .toList();
            assertThat(wrongAttr).containsExactly(
                    "[Exeris] EXT-PROC-1106: @Bind(source = STATIC) draws from nothing, so its expression is ignored "
                            + "and this node renders no bound value. Put authored content in "
                            + "@Block(props), or bind data with source = ENTITY, PROJECTION or ACTION.",
                    "[Exeris] EXT-PROC-1106: @Bind(source = NONE) draws from nothing, so its ref, path are ignored "
                            + "and this node renders no bound value. Put authored content in "
                            + "@Block(props), or bind data with source = ENTITY, PROJECTION or ACTION.");

            // The well-formed fixture stays silent.
            Compilation clean = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(productLandingFixture());
            assertThat(clean.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("draws from nothing")))
                    .isEmpty();
        }
    }

    @Nested
    @DisplayName("System-field overrides (T5)")
    class SystemFieldOverrideTests {

        @Test
        @DisplayName("Explicit overrides reach the JSON under systemFields")
        void shouldEmitSystemFieldsWhenOverridden() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders",
                            updatedAtField = "modifiedAt", tenantIdField = "orgId")
                    public class Order { private java.util.UUID id;
                        private String name;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json");
            assertThat(metadataFile).isPresent();

            String metadata = readContent(metadataFile.get());
            assertThat(metadata)
                    .contains("\"systemFields\"")
                    .contains("\"updatedAtField\" : \"modifiedAt\"")
                    .contains("\"tenantIdField\" : \"orgId\"")
                    // Unset components fall back to the canonical defaults so the
                    // record is internally complete.
                    .contains("\"createdAtField\" : \"createdAt\"")
                    .contains("\"versionField\" : \"version\"");
        }

        @Test
        @DisplayName("No overrides → systemFields is absent (determinism / default-case)")
        void shouldOmitSystemFieldsWhenNoOverride() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        private String name;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow());
            assertThat(metadata).doesNotContain("\"systemFields\"");
        }

        @Test
        @DisplayName("primaryKeyField = \"id\" alone does not trigger systemFields (it is the annotation default)")
        void shouldNotTriggerOnDefaultPrimaryKey() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders", primaryKeyField = "id")
                    public class Order { private java.util.UUID id;
                        private String name;
                    }
                    """
            );

            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();

            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow());
            assertThat(metadata).doesNotContain("\"systemFields\"");
        }
    }

    @Nested
    @DisplayName("C1 — annotation.system.* on fields reaches systemFields")
    class SystemFieldAnnotationTests {

        private long inertWarnings(Compilation compilation) {
            return compilation.warnings().stream()
                    .filter(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("no code generator consumes it"))
                    .count();
        }

        @Test
        @DisplayName("All nine roles resolve from the field they are declared on")
        void shouldResolveEveryRoleFromItsField() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.TenantId;
                    import eu.exeris.sdk.annotation.system.Version;
                    import eu.exeris.sdk.annotation.system.SoftDelete;
                    import eu.exeris.sdk.annotation.system.SoftDeleteTimestamp;
                    import eu.exeris.sdk.annotation.system.SoftDeletedBy;
                    import eu.exeris.sdk.annotation.system.AuditCreatedAt;
                    import eu.exeris.sdk.annotation.system.AuditCreatedBy;
                    import eu.exeris.sdk.annotation.system.AuditUpdatedAt;
                    import eu.exeris.sdk.annotation.system.AuditUpdatedBy;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @TenantId private String orgId;
                        @Version private long rev;
                        @SoftDelete private boolean archived;
                        @SoftDeleteTimestamp private String archivedAt;
                        @SoftDeletedBy private String archivedBy;
                        @AuditCreatedAt private String bornAt;
                        @AuditCreatedBy private String bornBy;
                        @AuditUpdatedAt private String touchedAt;
                        @AuditUpdatedBy private String touchedBy;
                    }
                    """));

            assertThat(compilation).succeeded();
            String metadata = readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow());
            assertThat(metadata)
                    .contains("\"tenantIdField\" : \"orgId\"")
                    .contains("\"versionField\" : \"rev\"")
                    .contains("\"softDeleteField\" : \"archived\"")
                    .contains("\"softDeleteTimestampField\" : \"archivedAt\"")
                    .contains("\"softDeletedByField\" : \"archivedBy\"")
                    .contains("\"createdAtField\" : \"bornAt\"")
                    .contains("\"createdByField\" : \"bornBy\"")
                    .contains("\"updatedAtField\" : \"touchedAt\"")
                    .contains("\"updatedByField\" : \"touchedBy\"");
        }

        @Test
        @DisplayName("An annotation agreeing with its @ExerisDomain override is accepted")
        void shouldAcceptAgreeingOverride() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.TenantId;

                    @ExerisDomain(module = "sales", path = "/orders", tenantIdField = "orgId")
                    public class Order { private java.util.UUID id;
                        @TenantId private String orgId;
                    }
                    """));

            assertThat(compilation).succeeded();
            assertThat(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow()))
                    .contains("\"tenantIdField\" : \"orgId\"");
        }

        @Test
        @DisplayName("An override naming a different field than the annotation is refused")
        void shouldRefuseDisagreeingOverride() {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.TenantId;

                    @ExerisDomain(module = "sales", path = "/orders", tenantIdField = "somethingElse")
                    public class Order { private java.util.UUID id;
                        @TenantId private String orgId;
                    }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("names a different one");
        }

        @Test
        @DisplayName("Two fields carrying one role are refused, naming both")
        void shouldRefuseDuplicateRole() {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.TenantId;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @TenantId private String orgId;
                        @TenantId private String otherOrgId;
                    }
                    """));

            assertThat(compilation).failed();
            assertThat(compilation).hadErrorContaining("declared on 2 fields ('orgId', 'otherOrgId')");
        }

        @Test
        @DisplayName("Three fields carrying one role are refused once, naming all three")
        void shouldRefuseTriplicateRoleInOneDiagnostic() {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.system.TenantId;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        @TenantId private String orgId;
                        @TenantId private String otherOrgId;
                        @TenantId private String thirdOrgId;
                    }
                    """));

            assertThat(compilation).failed();
            // One diagnostic for the role, not one per field past the first: an author cannot
            // pick the single survivor from a list that repeats 'orgId' against every later field.
            assertThat(compilation)
                    .hadErrorContaining("declared on 3 fields ('orgId', 'otherOrgId', 'thirdOrgId')");
            assertThat(compilation.errors().stream()
                    .filter(d -> d.getMessage(null).contains("is declared on"))
                    .count())
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("No system annotation and no override → systemFields stays absent")
        void shouldStayAbsentWithoutEitherSource() throws IOException {
            Compilation compilation = compileWithProcessor(JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order { private java.util.UUID id;
                        private String name;
                    }
                    """));

            assertThat(compilation).succeededWithoutWarnings();
            assertThat(readContent(compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow()))
                    .doesNotContain("\"systemFields\"");
        }

        @Test
        @DisplayName("-Aexeris.strict reports neither @PrimaryKey nor the other system-field markers as never read")
        void strictDoesNotReportPrimaryKeyOrTheNine() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString(
                            "com.example.Order",
                            """
                            package com.example;

                            import eu.exeris.sdk.annotation.ExerisDomain;
                            import eu.exeris.sdk.annotation.system.PrimaryKey;
                            import eu.exeris.sdk.annotation.system.TenantId;

                            @ExerisDomain(module = "sales", path = "/orders")
                            public class Order {
                                @PrimaryKey private java.util.UUID id;
                                @TenantId private String orgId;
                            }
                            """));

            assertThat(compilation).succeeded();
            boolean primaryKeyReported = compilation.warnings().stream()
                    .anyMatch(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("PrimaryKey")
                            && d.getMessage(null).contains("never read"));
            boolean tenantIdReported = compilation.warnings().stream()
                    .anyMatch(d -> d.getMessage(null) != null
                            && d.getMessage(null).contains("@TenantId is set")
                            && d.getMessage(null).contains("never read"));
            assertThat(primaryKeyReported).as("@PrimaryKey no longer reported as never read").isFalse();
            assertThat(tenantIdReported).as("@TenantId no longer reported as never read").isFalse();
        }

        @Test
        @DisplayName("-Aexeris.strict reports an attribute the role extraction does not consume")
        void strictReportsUnconsumedRoleAttribute() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString(
                            "com.example.Order",
                            """
                            package com.example;

                            import eu.exeris.sdk.annotation.ExerisDomain;
                            import eu.exeris.sdk.annotation.system.SoftDelete;

                            @ExerisDomain(module = "sales", path = "/orders")
                            public class Order { private java.util.UUID id;
                                @SoftDelete(retentionPeriod = "P30D") private boolean archived;
                            }
                            """));

            assertThat(compilation).succeeded();
            assertThat(inertWarnings(compilation))
                    .as("@SoftDelete.retentionPeriod is extracted-but-unconsumed")
                    .isPositive();
        }

        @Test
        @DisplayName("-Aexeris.strict says clearOnRestore has no restore to govern, not that one is emitted")
        void strictSaysNoRestoreIsEmittedForClearOnRestore() {
            // Nothing emits a restore: no route, handler, repository method or client un-sets the
            // flag, so neither note may cite one.
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString(
                            "com.example.Order",
                            """
                            package com.example;

                            import eu.exeris.sdk.annotation.ExerisDomain;
                            import eu.exeris.sdk.annotation.system.SoftDelete;
                            import eu.exeris.sdk.annotation.system.SoftDeleteTimestamp;
                            import eu.exeris.sdk.annotation.system.SoftDeletedBy;

                            @ExerisDomain(module = "sales", path = "/orders")
                            public class Order { private java.util.UUID id;
                                @SoftDelete private boolean archived;
                                @SoftDeleteTimestamp(clearOnRestore = false) private String archivedAt;
                                @SoftDeletedBy(clearOnRestore = false) private String archivedBy;
                            }
                            """));

            assertThat(compilation).succeeded();
            List<String> restoreNotes = compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains("clearOnRestore"))
                    .toList();
            assertThat(restoreNotes).hasSize(2);
            assertThat(restoreNotes).allSatisfy(note -> assertThat(note)
                    .contains("no restore is emitted anywhere")
                    .doesNotContain("The emitted restore"));
        }
    }

    // Helper methods

    @Nested
    @DisplayName("EV1 — @DomainEvent payload-field resolution")
    class EventPayloadResolutionTests {

        private static final String ORDER = """
                package com.example;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.DomainEvent.Trigger;
                import eu.exeris.sdk.annotation.Field;

                @ExerisDomain(module = "sales", path = "/orders")
                @DomainEvent(name = "OrderCreated", trigger = Trigger.CREATE, topic = "orders.created")
                @DomainEvent(name = "OrderPicked", trigger = Trigger.ACTION, action = "pick",
                        topic = "orders.picked",
                        includeFields = {"amount", "orderNumber"}, sensitiveFields = "customerEmail")
                @DomainEvent(name = "OrderRedacted", trigger = Trigger.UPDATE, topic = "orders.redacted",
                        excludeFields = {"customerEmail"})
                @DomainEvent(name = "OrderBoth", trigger = Trigger.DELETE, topic = "orders.both",
                        includeFields = {"amount", "orderNumber", "customerEmail"},
                        excludeFields = {"customerEmail"})
                public class Order { private java.util.UUID id;
                    @Field(label = "Order Number", required = true) private String orderNumber;
                    @Field(label = "Amount") private java.math.BigDecimal amount;
                    @Field(label = "Customer Email") private String customerEmail;
                    // A field WITHOUT @Field must NOT enter the default payload universe.
                    private String internalNote;

                    // Legacy inner-class event form — must resolve EV1 payload/sensitive
                    // fields against the enclosing entity, not silently drop them.
                    @DomainEvent(name = "OrderArchived", trigger = Trigger.DELETE, topic = "orders.archived",
                            includeFields = {"amount"}, sensitiveFields = "customerEmail")
                    public static class OrderArchived {}
                }
                """;

        private DomainMetadata read() throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString("com.example.Order", ORDER);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeeded();
            Optional<JavaFileObject> metadataFile = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json");
            assertThat(metadataFile).isPresent();
            return new ObjectMapper()
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(readContent(metadataFile.get()), DomainMetadata.class);
        }

        @Test
        @DisplayName("EV2 (T48): the trigger triple reaches the AST, in both event forms")
        void extractsTheTriggerTriple() throws IOException {
            DomainMetadata dm = read();

            assertThat(event(dm, "OrderCreated").trigger())
                    .isEqualTo(eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata.Trigger.CREATE);
            assertThat(event(dm, "OrderRedacted").trigger())
                    .isEqualTo(eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata.Trigger.UPDATE);
            // The nested-class legacy form goes through a different extraction path and had to
            // be taught the triple separately.
            assertThat(event(dm, "OrderArchived").trigger())
                    .isEqualTo(eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata.Trigger.DELETE);

            assertThat(event(dm, "OrderPicked").trigger())
                    .isEqualTo(eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata.Trigger.ACTION);
            assertThat(event(dm, "OrderPicked").actionName()).isEqualTo("pick");
            // Unset @DomainEvent.action / .field are blank on the annotation and null in the
            // AST — "" would read as an action named the empty string when a generator matches.
            assertThat(event(dm, "OrderCreated").actionName()).isNull();
            assertThat(event(dm, "OrderCreated").fieldName()).isNull();
        }

        @Test
        @DisplayName("EV2 (T48): an explicit name no longer hides the trigger")
        void keepsTheTriggerWhenTheNameIsExplicit() throws IOException {
            // The defect the carrier exists to close: the processor read `trigger` only to
            // derive a name suffix, and only when no explicit name was given, so
            // @DomainEvent(name = "...", trigger = CREATE) left no trace of CREATE anywhere.
            // Every event in the fixture above declares an explicit name.
            DomainMetadata dm = read();

            assertThat(dm.events())
                    .allSatisfy(event -> assertThat(event.trigger()).isNotNull());
        }

        private eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata event(DomainMetadata dm, String name) {
            return dm.events().stream()
                    .filter(e -> name.equals(e.name()))
                    .findFirst()
                    .orElseThrow();
        }

        @Test
        @DisplayName("No include/exclude → ALL @Field names in declaration order (non-@Field excluded)")
        void defaultPayloadIsAllFieldNames() throws IOException {
            DomainMetadata dm = read();
            // internalNote has no @Field, so it is NOT in the payload universe.
            assertThat(event(dm, "OrderCreated").payloadFields())
                    .containsExactly("orderNumber", "amount", "customerEmail");
            assertThat(event(dm, "OrderCreated").sensitiveFields()).isEmpty();
        }

        @Test
        @DisplayName("includeFields non-empty → exactly those names (written order); sensitiveFields verbatim")
        void includeFieldsRestrictsPayload() throws IOException {
            DomainMetadata dm = read();
            assertThat(event(dm, "OrderPicked").payloadFields())
                    .containsExactly("amount", "orderNumber");
            assertThat(event(dm, "OrderPicked").sensitiveFields())
                    .containsExactly("customerEmail");
        }

        @Test
        @DisplayName("excludeFields removes a name from the default (all-fields) payload")
        void excludeFieldsRemovedFromDefault() throws IOException {
            DomainMetadata dm = read();
            assertThat(event(dm, "OrderRedacted").payloadFields())
                    .containsExactly("orderNumber", "amount");
        }

        @Test
        @DisplayName("includeFields AND excludeFields → exclusion runs on the narrowed include set")
        void includeAndExcludeBothApplied() throws IOException {
            DomainMetadata dm = read();
            // base = include {amount, orderNumber, customerEmail} (written order),
            // then minus exclude {customerEmail} → [amount, orderNumber].
            assertThat(event(dm, "OrderBoth").payloadFields())
                    .containsExactly("amount", "orderNumber");
        }

        @Test
        @DisplayName("Legacy inner-class @DomainEvent resolves EV1 payload/sensitive fields (not dropped)")
        void nestedClassEventResolvesPayload() throws IOException {
            DomainMetadata dm = read();
            assertThat(event(dm, "OrderArchived").payloadFields())
                    .containsExactly("amount");
            assertThat(event(dm, "OrderArchived").sensitiveFields())
                    .containsExactly("customerEmail");
        }
    }

    private Compilation compileWithProcessor(JavaFileObject... sources) {
        return javac()
                .withOptions(METADATA_ONLY)
                .withProcessors(new ExerisDomainProcessor())
                .compile(sources);
    }

    /**
     * The emitted metadata document for {@code entity}, parsed.
     *
     * <p>Outer-class rather than nested: the graph tests need the same reader the event tests
     * already had, and a second copy of five lines is how two readers of one document drift.
     */
    private JsonNode readMetadataRoot(Compilation compilation, String entity) throws IOException {
        JavaFileObject metadataFile = compilation.generatedFile(
                StandardLocation.CLASS_OUTPUT, "exeris-metadata/" + entity + ".json")
                .orElseThrow();
        return new ObjectMapper().readTree(readContent(metadataFile));
    }

    private String readContent(JavaFileObject file) throws IOException {
        try (var inputStream = file.openInputStream()) {
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Nested
    @DisplayName("-Aexeris.strict on presentation attributes: @UI by element kind, @Field, @Tab, @UIGroup")
    class StrictModePresentationAuditTests {

        private static final String INERT = "no code generator consumes it";
        private static final String UNREAD = "this processor never reads it";

        private List<String> warnings(Compilation compilation, String pass) {
            return compilation.warnings().stream()
                    .map(d -> d.getMessage(null))
                    .filter(m -> m != null && m.contains(pass))
                    .toList();
        }

        private Compilation strictCompile(String className, String source) {
            return javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example." + className, source));
        }

        @Test
        @DisplayName("field-level @UI is reported as never read, and names the @View field facet")
        void fieldLevelUiIsReportedAsUnread() {
            Compilation compilation = strictCompile("Widget", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.UI;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name")
                        @UI(placeholder = "Your name", gridSpan = 6)
                        private String name;
                    }
                    """);

            assertThat(compilation).succeeded();
            List<String> unread = warnings(compilation, UNREAD);
            assertThat(unread).hasSize(1);
            assertThat(unread.get(0))
                    .contains("@UI")
                    .contains("reads @UI on a type only")
                    .contains("@View's field facet");
            // No type-level @UI attribute entry answers for a field-level @UI.
            assertThat(warnings(compilation, INERT)).isEmpty();
        }

        @Test
        @DisplayName("type-level @UI: the view switches are quiet, each unconsumed attribute is reported, nothing as unread")
        void typeLevelUiReportsOnlyUnconsumedAttributes() {
            Compilation compilation = strictCompile("Widget", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.UI;

                    @ExerisDomain(module = "core", path = "/widgets")
                    @UI(listView = false, detailView = false, createForm = false, editForm = false,
                        searchable = false, filterable = false,
                        exportable = true, icon = "box", placeholder = "x")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name")
                        private String name;
                    }
                    """);

            assertThat(compilation).succeeded();
            // The six switches decide which pages, routes and list controls the TS emitter writes.
            List<String> inert = warnings(compilation, INERT);
            assertThat(inert).hasSize(3);
            assertThat(inert).anySatisfy(m -> assertThat(m).contains("@UI.exportable is set"));
            assertThat(inert).anySatisfy(m -> assertThat(m).contains("@UI.icon is set").contains("UIMetadata"));
            assertThat(inert).anySatisfy(m -> assertThat(m).contains("@UI.placeholder is set")
                    .contains("@View's field facet"));
            for (String flag : List.of("listView", "detailView", "createForm", "editForm", "searchable", "filterable")) {
                assertThat(inert).noneSatisfy(m -> assertThat(m).contains("@UI." + flag));
            }
            assertThat(warnings(compilation, UNREAD)).isEmpty();
        }

        @Test
        @DisplayName("type-level @UI setting only view switches draws no warning")
        void typeLevelUiViewSwitchesAreQuiet() {
            Compilation compilation = strictCompile("Widget", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.UI;

                    @ExerisDomain(module = "core", path = "/widgets")
                    @UI(listView = false, searchable = false)
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name")
                        private String name;
                    }
                    """);

            assertThat(compilation).succeeded();
            assertThat(warnings(compilation, INERT)).isEmpty();
            assertThat(warnings(compilation, UNREAD)).isEmpty();
        }

        @Test
        @DisplayName("default build stays quiet about @UI at either level")
        void defaultBuildIsQuietAboutUi() {
            Compilation compilation = javac()
                    .withOptions(METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example.Widget", """
                            package com.example;

                            import eu.exeris.sdk.annotation.ExerisDomain;
                            import eu.exeris.sdk.annotation.Field;
                            import eu.exeris.sdk.annotation.UI;

                            @ExerisDomain(module = "core", path = "/widgets")
                            @UI(listView = false)
                            public class Widget { private java.util.UUID id;
                                @Field(label = "Name", inList = true)
                                @UI(placeholder = "x")
                                private String name;
                            }
                            """));

            assertThat(compilation).succeeded();
            assertThat(warnings(compilation, INERT)).isEmpty();
            assertThat(warnings(compilation, UNREAD)).isEmpty();
        }

        @ParameterizedTest(name = "@Field.{0}")
        @MethodSource("eu.exeris.tooling.processor.ExerisDomainProcessorTest#inertFieldAttributes")
        @DisplayName("each @Field attribute no generator consumes is reported as inert")
        void inertFieldAttributeWarns(String attribute, String assignment) {
            Compilation compilation = strictCompile("Widget", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.UI;
                    import eu.exeris.sdk.annotation.Validation;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name", %s)
                        private String name;
                    }
                    """.formatted(assignment));

            assertThat(compilation).succeeded();
            assertThat(warnings(compilation, INERT))
                    .singleElement()
                    .satisfies(m -> assertThat(m).contains("@Field." + attribute + " is set"));
        }

        @Test
        @DisplayName("the @Field attributes generators do consume draw no inert warning")
        void consumedFieldAttributesAreQuiet() {
            Compilation compilation = strictCompile("Widget", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name", description = "d", required = true, unique = true,
                               searchable = true, sortable = true, filterable = true,
                               readOnly = true, inCreate = false, inUpdate = false,
                               dataType = "text")
                        private String name;

                        @Field(label = "Total", computed = true, computedFrom = {"name"})
                        private String total;
                    }
                    """);

            assertThat(compilation).succeeded();
            assertThat(warnings(compilation, INERT)).isEmpty();
        }

        @Test
        @DisplayName("@Tab is extracted and its unconsumed attributes are reported as inert under strict mode")
        void tabUnconsumedAttributesReportedAsInert() {
            Compilation compilation = strictCompile("Widget", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Tab;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name")
                        @Tab(name = "general", visibleWhen = "status == 1")
                        private String name;
                    }
                    """);

            assertThat(compilation).succeeded();
            assertThat(warnings(compilation, UNREAD)).isEmpty();
            assertThat(warnings(compilation, INERT))
                    .singleElement()
                    .satisfies(m -> assertThat(m).contains("@Tab.visibleWhen is set")
                            .contains("no code generator consumes it"));
        }

        @Test
        @DisplayName("@UIGroup is extracted and its unconsumed attributes are reported as inert under strict mode")
        void uiGroupAttributesAuditedUnderStrictMode() {
            Compilation compilation = strictCompile("Widget", """
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.UIGroup;

                    @ExerisDomain(module = "core", path = "/widgets")
                    public class Widget { private java.util.UUID id;
                        @Field(label = "Name")
                        @UIGroup(name = "general", label = "General", columns = 2, cssClass = "wide", visibleWhen = "true")
                        private String name;
                    }
                    """);

            assertThat(compilation).succeeded();
            assertThat(warnings(compilation, UNREAD)).isEmpty();
            List<String> inert = warnings(compilation, INERT);
            assertThat(inert).hasSize(3);
            assertThat(inert).anySatisfy(m -> assertThat(m).contains("@UIGroup.columns is set"));
            assertThat(inert).anySatisfy(m -> assertThat(m).contains("@UIGroup.cssClass is set"));
            assertThat(inert).anySatisfy(m -> assertThat(m).contains("@UIGroup.visibleWhen is set"));
        }
    }

    static Stream<Arguments> inertFieldAttributes() {
        return Stream.of(
                Arguments.of("labelKey", "labelKey = \"widget.name\""),
                Arguments.of("descriptionKey", "descriptionKey = \"widget.name.help\""),
                Arguments.of("inList", "inList = true"),
                Arguments.of("inDetail", "inDetail = false"),
                Arguments.of("order", "order = 1"),
                Arguments.of("ui", "ui = @UI(placeholder = \"x\")"),
                Arguments.of("validation", "validation = @Validation(maxLength = 10)"),
                Arguments.of("defaultValue", "defaultValue = \"x\""),
                Arguments.of("cssClass", "cssClass = \"wide\""),
                Arguments.of("group", "group = \"general\""),
                Arguments.of("sensitive", "sensitive = true"),
                Arguments.of("encrypted", "encrypted = true"),
                Arguments.of("maskPattern", "maskPattern = \"***\""),
                Arguments.of("writeOnly", "writeOnly = true"),
                Arguments.of("compositeUnique", "compositeUnique = \"g\""));
    }

    @Nested
    @DisplayName("Extraction of @NavMenu and @Tab")
    class NavMenuAndTabExtractionTests {

        private DomainMetadata compile(String code) throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString("com.example.Order", code);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
            JavaFileObject file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow();
            return new ObjectMapper()
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(readContent(file), DomainMetadata.class);
        }

        @Test
        @DisplayName("All @NavMenu attributes are extracted present-only")
        void allNavMenuAttributesExtracted() throws IOException {
            DomainMetadata dm = compile("""
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.NavMenu;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @NavMenu(
                            group = "Sales",
                            parent = "Orders",
                            label = "All Orders",
                            icon = "shopping_cart",
                            order = 1,
                            groupOrder = 2,
                            groupIcon = "store",
                            hidden = true,
                            roles = {"ADMIN", "SALES"},
                            permissions = {"orders:read"},
                            badge = "NEW",
                            badgeColor = "accent",
                            tooltip = "View orders",
                            openInNewTab = true,
                            routePath = "/custom/orders",
                            queryParams = "status=open",
                            expanded = true,
                            divider = NavMenu.Divider.BEFORE
                    )
                    public class Order {
                        private java.util.UUID id;
                    }
                    """);

            NavMenuMetadata nav = dm.navMenu();
            assertThat(nav).isNotNull();
            assertThat(nav.group()).isEqualTo("Sales");
            assertThat(nav.parent()).isEqualTo("Orders");
            assertThat(nav.label()).isEqualTo("All Orders");
            assertThat(nav.icon()).isEqualTo("shopping_cart");
            assertThat(nav.order()).isEqualTo(1);
            assertThat(nav.groupOrder()).isEqualTo(2);
            assertThat(nav.groupIcon()).isEqualTo("store");
            assertThat(nav.hidden()).isTrue();
            assertThat(nav.roles()).containsExactly("ADMIN", "SALES");
            assertThat(nav.permissions()).containsExactly("orders:read");
            assertThat(nav.badge()).isEqualTo("NEW");
            assertThat(nav.badgeColor()).isEqualTo("accent");
            assertThat(nav.tooltip()).isEqualTo("View orders");
            assertThat(nav.openInNewTab()).isTrue();
            assertThat(nav.routePath()).isEqualTo("/custom/orders");
            assertThat(nav.queryParams()).isEqualTo("status=open");
            assertThat(nav.expanded()).isTrue();
            assertThat(nav.divider()).isEqualTo(NavMenuMetadata.Divider.BEFORE);
        }

        @Test
        @DisplayName("@NavMenu defaults and signed order 0 preservation")
        void navMenuDefaultsAndOrderZero() throws IOException {
            DomainMetadata dm = compile("""
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.NavMenu;

                    @ExerisDomain(module = "sales", path = "/orders")
                    @NavMenu(order = 0)
                    public class Order {
                        private java.util.UUID id;
                    }
                    """);

            NavMenuMetadata nav = dm.navMenu();
            assertThat(nav).isNotNull();
            assertThat(nav.order()).isEqualTo(0);
            assertThat(nav.effectiveOrder()).isEqualTo(0);
            assertThat(nav.label()).isNull();
            assertThat(nav.group()).isNull();
            assertThat(nav.parent()).isNull();
            assertThat(nav.groupOrder()).isNull();
            assertThat(nav.effectiveGroupOrder()).isEqualTo(999);
            assertThat(nav.hidden()).isFalse();
            assertThat(nav.openInNewTab()).isFalse();
            assertThat(nav.expanded()).isFalse();
            assertThat(nav.roles()).isEmpty();
            assertThat(nav.permissions()).isEmpty();
            assertThat(nav.divider()).isNull();
            assertThat(nav.effectiveDivider()).isEqualTo(NavMenuMetadata.Divider.NONE);
        }

        @Test
        @DisplayName("@NavMenu divider constants map correctly")
        void navMenuDividerVariants() throws IOException {
            for (String div : List.of("NONE", "BEFORE", "AFTER")) {
                DomainMetadata dm = compile("""
                        package com.example;

                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.NavMenu;

                        @ExerisDomain(module = "sales", path = "/orders")
                        @NavMenu(divider = NavMenu.Divider.%s)
                        public class Order {
                            private java.util.UUID id;
                        }
                        """.formatted(div));
                assertThat(dm.navMenu().divider())
                        .isEqualTo(NavMenuMetadata.Divider.valueOf(div));
            }
        }

        @Test
        @DisplayName("@Tab attributes, ordering, and first-declaration absorption rule")
        void tabAttributesAndFolding() throws IOException {
            DomainMetadata dm = compile("""
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Tab;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        private java.util.UUID id;

                        @Field(label = "Field A")
                        @Tab(
                                name = "main",
                                label = "Main Tab",
                                order = 0,
                                icon = "info",
                                lazy = true,
                                badgeField = "badgeCount",
                                badgeColor = "accent",
                                disabled = true,
                                disabledWhen = "locked",
                                visibleWhen = "active",
                                cssClass = "main-tab"
                        )
                        private String fieldA;

                        @Field(label = "Field B")
                        @Tab(
                                name = "main",
                                label = "Overwritten Label",
                                order = 5,
                                icon = "other",
                                lazy = false,
                                disabled = false
                        )
                        private String fieldB;

                        @Field(label = "Field C")
                        @Tab(name = "secondary", label = "Secondary Tab", order = 2)
                        private String fieldC;
                    }
                    """);

            assertThat(dm.uiMetadata()).isNotNull();
            List<UIMetadata.UITabMetadata> tabs = dm.uiMetadata().tabs();
            assertThat(tabs).hasSize(2);

            UIMetadata.UITabMetadata mainTab = tabs.get(0);
            assertThat(mainTab.name()).isEqualTo("main");
            assertThat(mainTab.label()).isEqualTo("Main Tab");
            assertThat(mainTab.order()).isEqualTo(0);
            assertThat(mainTab.icon()).isEqualTo("info");
            assertThat(mainTab.lazy()).isTrue();
            assertThat(mainTab.badgeField()).isEqualTo("badgeCount");
            assertThat(mainTab.badgeColor()).isEqualTo("accent");
            assertThat(mainTab.disabled()).isTrue();
            assertThat(mainTab.disabledWhen()).isEqualTo("locked");
            assertThat(mainTab.visibleWhen()).isEqualTo("active");
            assertThat(mainTab.cssClass()).isEqualTo("main-tab");
            assertThat(mainTab.fields()).containsExactly("fieldA", "fieldB");

            UIMetadata.UITabMetadata secondaryTab = tabs.get(1);
            assertThat(secondaryTab.name()).isEqualTo("secondary");
            assertThat(secondaryTab.label()).isEqualTo("Secondary Tab");
            assertThat(secondaryTab.order()).isEqualTo(2);
            assertThat(secondaryTab.fields()).containsExactly("fieldC");
        }

        @Test
        @DisplayName("@Tab on entity without @UI creates UIMetadata with builder defaults and tabs")
        void tabsWithoutUIProducesUIMetadataWithDefaults() throws IOException {
            DomainMetadata dm = compile("""
                    package com.example;

                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;
                    import eu.exeris.sdk.annotation.Tab;

                    @ExerisDomain(module = "sales", path = "/orders")
                    public class Order {
                        private java.util.UUID id;

                        @Field(label = "Name")
                        @Tab(name = "general")
                        private String name;
                    }
                    """);

            assertThat(dm.uiMetadata()).isNotNull();
            assertThat(dm.uiMetadata().listView()).isTrue();
            assertThat(dm.uiMetadata().detailView()).isTrue();
            assertThat(dm.uiMetadata().createForm()).isTrue();
            assertThat(dm.uiMetadata().editForm()).isTrue();
            assertThat(dm.uiMetadata().searchable()).isTrue();
            assertThat(dm.uiMetadata().filterable()).isTrue();
            assertThat(dm.uiMetadata().exportable()).isFalse();
            assertThat(dm.uiMetadata().tabs()).singleElement().satisfies(t -> {
                assertThat(t.name()).isEqualTo("general");
                assertThat(t.fields()).containsExactly("name");
            });
        }

        @Test
        @DisplayName("Strict mode reports inert attributes for @NavMenu and @Tab")
        void strictModeReportsInertAttributes() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example.Order", """
                            package com.example;

                            import eu.exeris.sdk.annotation.ExerisDomain;
                            import eu.exeris.sdk.annotation.Field;
                            import eu.exeris.sdk.annotation.NavMenu;
                            import eu.exeris.sdk.annotation.Tab;

                            @ExerisDomain(module = "sales", path = "/orders")
                            @NavMenu(roles = {"ADMIN"})
                            public class Order {
                                private java.util.UUID id;

                                @Field(label = "Name")
                                @Tab(name = "general", visibleWhen = "status == 1")
                                private String name;
                            }
                            """));

            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningContaining("@NavMenu.roles is set but no code generator consumes it");
            assertThat(compilation).hadWarningContaining("@Tab.visibleWhen is set but no code generator consumes it");
        }

        @Test
        @DisplayName("Strict mode does not report the @NavMenu and @Tab attributes the TS emitter consumes")
        void strictModeIsSilentOnConsumedAttributes() {
            Compilation compilation = javac()
                    .withOptions("-Aexeris.strict=true", METADATA_ONLY)
                    .withProcessors(new ExerisDomainProcessor())
                    .compile(JavaFileObjects.forSourceString("com.example.Order", """
                            package com.example;

                            import eu.exeris.sdk.annotation.ExerisDomain;
                            import eu.exeris.sdk.annotation.Field;
                            import eu.exeris.sdk.annotation.NavMenu;
                            import eu.exeris.sdk.annotation.Tab;

                            @ExerisDomain(module = "sales", path = "/orders")
                            @NavMenu(parent = "Billing", permissions = {"order:read"}, badge = "NEW",
                                    badgeColor = "warn", tooltip = "Orders", openInNewTab = true,
                                    routePath = "/orders/open", queryParams = "a=1", expanded = true,
                                    divider = NavMenu.Divider.AFTER)
                            public class Order {
                                private java.util.UUID id;

                                @Field(label = "Name")
                                @Tab(name = "general", lazy = true, badgeField = "name", badgeColor = "accent",
                                        disabled = true, cssClass = "p-2")
                                private String name;
                            }
                            """));

            assertThat(compilation).succeeded();
            assertThat(compilation).hadWarningCount(0);
        }
    }

    @Nested
    @DisplayName("Extraction and validation of @Blob")
    class BlobTests {

        private DomainMetadata compile(String code) throws IOException {
            JavaFileObject source = JavaFileObjects.forSourceString("com.example.Order", code);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).succeededWithoutWarnings();
            JavaFileObject file = compilation.generatedFile(
                    StandardLocation.CLASS_OUTPUT, "exeris-metadata/Order.json").orElseThrow();
            return new ObjectMapper()
                    .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(readContent(file), DomainMetadata.class);
        }

        @Test
        @DisplayName("@Blob with container and contentTypes is extracted into FieldMetadata")
        void blobWithContainerAndContentTypesExtracted() throws IOException {
            DomainMetadata dm = compile("""
                    package com.example;

                    import eu.exeris.kernel.spi.storage.blob.BlobRef;
                    import eu.exeris.sdk.annotation.Blob;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "sales", path = "/orders", dataScope = ExerisDomain.DataScope.TENANT)
                    public class Order {
                        private java.util.UUID id;

                        @Field(label = "Statement")
                        @Blob(container = "statements", contentTypes = {"application/pdf", "image/png"})
                        private BlobRef statement;
                    }
                    """);

            FieldMetadata field = dm.findField("statement").orElseThrow();
            assertThat(field.blob()).isNotNull();
            assertThat(field.blob().container()).isEqualTo("statements");
            assertThat(field.blob().contentTypes()).containsExactly("application/pdf", "image/png");
        }

        @Test
        @DisplayName("@Blob with blank container normalises container to null")
        void blobWithBlankContainerNormalisesToNull() throws IOException {
            DomainMetadata dm = compile("""
                    package com.example;

                    import eu.exeris.kernel.spi.storage.blob.BlobRef;
                    import eu.exeris.sdk.annotation.Blob;
                    import eu.exeris.sdk.annotation.ExerisDomain;
                    import eu.exeris.sdk.annotation.Field;

                    @ExerisDomain(module = "sales", path = "/orders", dataScope = ExerisDomain.DataScope.TENANT)
                    public class Order {
                        private java.util.UUID id;

                        @Field(label = "Attachment")
                        @Blob(container = "   ", contentTypes = {"text/plain"})
                        private BlobRef attachment;
                    }
                    """);

            FieldMetadata field = dm.findField("attachment").orElseThrow();
            assertThat(field.blob()).isNotNull();
            assertThat(field.blob().container()).isNull();
            assertThat(field.blob().contentTypes()).containsExactly("text/plain");
        }

        @Test
        @DisplayName("@Blob on field without @Field is extracted into FieldMetadata")
        void blobWithoutFieldAnnotationExtracted() throws IOException {
            DomainMetadata dm = compile("""
                    package com.example;

                    import eu.exeris.kernel.spi.storage.blob.BlobRef;
                    import eu.exeris.sdk.annotation.Blob;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders", dataScope = ExerisDomain.DataScope.TENANT)
                    public class Order {
                        private java.util.UUID id;

                        @Blob(container = "contracts")
                        private BlobRef contract;
                    }
                    """);

            FieldMetadata field = dm.findField("contract").orElseThrow();
            assertThat(field.name()).isEqualTo("contract");
            assertThat(field.type()).isEqualTo("eu.exeris.kernel.spi.storage.blob.BlobRef");
            assertThat(field.searchable()).isTrue();
            assertThat(field.sortable()).isTrue();
            assertThat(field.filterable()).isTrue();
            assertThat(field.blob()).isNotNull();
            assertThat(field.blob().container()).isEqualTo("contracts");
            assertThat(field.blob().contentTypes()).isEmpty();
        }

        @Test
        @DisplayName("@Blob on entity with dataScope = GLOBAL is refused with EXT-PROC-1031")
        void blobOnGlobalEntityRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.kernel.spi.storage.blob.BlobRef;
                    import eu.exeris.sdk.annotation.Blob;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders", dataScope = ExerisDomain.DataScope.GLOBAL)
                    public class Order {
                        private java.util.UUID id;

                        @Blob(container = "documents")
                        private BlobRef document;
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1031: @Blob on field 'document' "
                    + "of @ExerisDomain entity 'Order' whose dataScope is GLOBAL");
        }

        @Test
        @DisplayName("@Blob on field with non-BlobRef type is refused with EXT-PROC-1032")
        void blobOnNonBlobRefFieldRefused() {
            JavaFileObject source = JavaFileObjects.forSourceString(
                    "com.example.Order",
                    """
                    package com.example;

                    import eu.exeris.sdk.annotation.Blob;
                    import eu.exeris.sdk.annotation.ExerisDomain;

                    @ExerisDomain(module = "sales", path = "/orders", dataScope = ExerisDomain.DataScope.TENANT)
                    public class Order {
                        private java.util.UUID id;

                        @Blob(container = "documents")
                        private String document;
                    }
                    """);
            Compilation compilation = compileWithProcessor(source);
            assertThat(compilation).failed();
            assertThat(compilation).hadErrorCount(1);
            assertThat(compilation).hadErrorContaining("[Exeris] EXT-PROC-1032: @Blob on field 'document' "
                    + "of entity 'Order' has type 'java.lang.String'; it must be "
                    + "eu.exeris.kernel.spi.storage.blob.BlobRef");
        }
    }
}
