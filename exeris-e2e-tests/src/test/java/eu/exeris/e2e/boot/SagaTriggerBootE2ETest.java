package eu.exeris.e2e.boot;

import eu.exeris.e2e.codegen.compile.GeneratedTree;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A saga's trigger starts an instance on a <b>real</b> kernel boot (ADR-113).
 *
 * <p>Emitted text and a compiled test double cannot show that the kernel's flow engine accepts the
 * mapper {@code registerTrigger} hands it, that the {@code Start} it returns runs the plan, or that
 * a repeated trigger names an instance the engine already holds. So the emitted application boots on
 * an in-memory H2 database, with a hand-written subclass of each flow whose first step records the
 * aggregate it runs for, recovered through {@code correlationId(context)}:
 *
 * <pre>
 *   Order    @Saga(trigger = EVENT, sourceName = "OrderPlacedEvent")
 *              → the application publishes OrderPlacedEvent for an order id
 *              → the flow engine starts the instance of that id, masked per definition
 *   Shipment @Saga(trigger = API)
 *              → POST /shipments/{id}/saga answers 202 with the instance and the shipment's ids
 * </pre>
 *
 * <p>A repeated trigger, an event published twice or a request sent twice, starts nothing: the step
 * ran once. A request for an absent row answers 404 and for a malformed id 400, and neither starts
 * an instance.
 */
@Tag("e2e")
@Tag("boot")
@DisplayName("A saga's EVENT and API triggers start one instance per aggregate on a real kernel boot")
class SagaTriggerBootE2ETest {

    private static final String BASE_PACKAGE = "eu.exeris.e2e.sagaboot";
    private static final String SHIPMENT_ID = "00000000-0000-4000-8000-0000000005a1";
    private static final String ORDER_ID = "00000000-0000-4000-8000-0000000005b2";
    private static final String ABSENT_ID = "00000000-0000-4000-8000-0000000005c3";
    private static final String STARTED = "HTTP/1.1 202";
    private static final String NO_CONTENT = "HTTP/1.1 204";
    private static final String POST = "POST";
    private static final String SAGA_ROUTE = "/saga";
    private static final String SHIPMENTS = "/shipments/";
    private static final String SHIPMENT_RUN = "shipment:";
    private static final String ORDER_RUN = "order:";
    private static final Duration AWAIT = Duration.ofSeconds(20);
    /** Long enough for a start the engine did not discard to have run its first step. */
    private static final Duration QUIET = Duration.ofMillis(1500);
    /** The interval between two checks of an awaited condition. */
    private static final Duration POLL_INTERVAL = Duration.ofMillis(25);

    @TempDir
    static Path workspace;

    private static GeneratedTree app;
    private static BootedApplication booted;

    @BeforeAll
    static void boot() throws IOException {
        app = GeneratedTree.build(workspace, BASE_PACKAGE, domainSources(), harnessSources());
        booted = BootedApplication.start(app.loader(), BASE_PACKAGE + ".TriggerApplication");
        assertThat(RawHttp.request(booted.port(), POST, "/seed")).startsWith(NO_CONTENT);
    }

    @AfterAll
    static void stop() throws Exception {
        if (booted != null) {
            booted.close();
        }
        if (app != null) {
            app.close();
        }
    }

    @Test
    @DisplayName("POST {base}/{id}/saga answers 202 with the masked instance id and the row's, and runs the saga for the row")
    void apiTriggerStartsTheSaga() throws Exception {
        String response = RawHttp.request(booted.port(), POST, SHIPMENTS + SHIPMENT_ID + SAGA_ROUTE);

        assertThat(response)
                .startsWith(STARTED)
                .contains("\"instanceId\":\"" + instanceId("ShipmentDispatch", SHIPMENT_ID) + "\"")
                .contains("\"correlationId\":\"" + SHIPMENT_ID + "\"");
        awaitRun(SHIPMENT_RUN + SHIPMENT_ID);
    }

    @Test
    @DisplayName("a repeated request answers 202 with the same ids and starts nothing")
    void repeatedRequestIsANoOp() throws Exception {
        String first = RawHttp.request(booted.port(), POST, SHIPMENTS + SHIPMENT_ID + SAGA_ROUTE);
        awaitRun(SHIPMENT_RUN + SHIPMENT_ID);
        int runs = runs(SHIPMENT_RUN + SHIPMENT_ID);

        String again = RawHttp.request(booted.port(), POST, SHIPMENTS + SHIPMENT_ID + SAGA_ROUTE);
        observeQuietWindow();

        assertThat(again)
                .startsWith(STARTED)
                .contains("\"instanceId\":\"" + instanceId("ShipmentDispatch", SHIPMENT_ID) + "\"");
        assertThat(first).startsWith(STARTED);
        assertThat(runs(SHIPMENT_RUN + SHIPMENT_ID)).as("runs of the shipment's saga").isEqualTo(runs).isEqualTo(1);
    }

    @Test
    @DisplayName("an absent row answers 404 and a malformed id 400, and neither starts an instance")
    void absentAndMalformed() throws Exception {
        assertThat(RawHttp.request(booted.port(), POST, SHIPMENTS + ABSENT_ID + SAGA_ROUTE))
                .startsWith("HTTP/1.1 404");
        assertThat(RawHttp.request(booted.port(), POST, "/shipments/not-a-uuid/saga"))
                .startsWith("HTTP/1.1 400");
        observeQuietWindow();

        assertThat(runs(SHIPMENT_RUN + ABSENT_ID)).isZero();
    }

    @Test
    @DisplayName("the event starts the saga of the aggregate whose stream it was published on, once")
    void eventTriggerStartsOneInstancePerAggregate() throws Exception {
        assertThat(RawHttp.request(booted.port(), POST, "/publish/" + ORDER_ID)).startsWith(NO_CONTENT);
        awaitRun(ORDER_RUN + ORDER_ID);

        assertThat(RawHttp.request(booted.port(), POST, "/publish/" + ORDER_ID)).startsWith(NO_CONTENT);
        observeQuietWindow();

        assertThat(runs(ORDER_RUN + ORDER_ID)).as("runs of the order's saga").isEqualTo(1);
    }

    private static String instanceId(String definitionName, String aggregate) {
        UUID seed = UUID.nameUUIDFromBytes(("exeris-saga:" + definitionName).getBytes(StandardCharsets.UTF_8));
        UUID id = UUID.fromString(aggregate);
        return new UUID(id.getMostSignificantBits() ^ (seed.getMostSignificantBits() & ~0xF000L),
                id.getLeastSignificantBits() ^ (seed.getLeastSignificantBits() & 0x3FFF_FFFF_FFFF_FFFFL)).toString();
    }

    @SuppressWarnings("unchecked")
    private static List<String> recorded() throws ReflectiveOperationException {
        return (List<String>) app.loader().loadClass(BASE_PACKAGE + ".TriggerComponents")
                .getField("RUNS").get(null);
    }

    private static int runs(String entry) throws ReflectiveOperationException {
        return (int) recorded().stream().filter(entry::equals).count();
    }

    private static void awaitRun(String entry) {
        await(() -> {
            try {
                return runs(entry) > 0;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }, "the saga to run " + entry);
    }

    /**
     * Lets the application run for {@link #QUIET} so that a start which should not happen has the
     * time to show itself; the assertion that follows observes the run counter once the window has
     * elapsed.
     */
    private static void observeQuietWindow() {
        long deadline = System.nanoTime() + QUIET.toNanos();
        long remaining = QUIET.toNanos();
        while (remaining > 0) {
            LockSupport.parkNanos(remaining);
            remaining = deadline - System.nanoTime();
        }
    }

    private static void await(Supplier<Boolean> condition, String what) {
        long deadline = System.nanoTime() + AWAIT.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.get()) {
                return;
            }
            LockSupport.parkNanos(POLL_INTERVAL.toNanos());
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    private static Map<String, String> domainSources() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("eu/exeris/e2e/sagaboot/domain/Order.java", """
                package eu.exeris.e2e.sagaboot.domain;

                import eu.exeris.sdk.annotation.DomainEvent;
                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                import java.util.UUID;

                @ExerisDomain(module = "orders", path = "/orders")
                @DomainEvent(name = "OrderPlaced", trigger = DomainEvent.Trigger.MANUAL, topic = "orders.placed")
                @Saga(name = "OrderFulfilment", trigger = @Saga.SagaTrigger(
                        type = Saga.SagaTrigger.TriggerType.EVENT, sourceName = "OrderPlacedEvent"))
                public class Order {

                    private UUID id;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }

                    @SagaStep(order = 1, name = "reserve", service = "inventory", command = "Reserve")
                    public void reserve() {}
                }
                """);
        sources.put("eu/exeris/e2e/sagaboot/domain/Shipment.java", """
                package eu.exeris.e2e.sagaboot.domain;

                import eu.exeris.sdk.annotation.ExerisDomain;
                import eu.exeris.sdk.annotation.Field;
                import eu.exeris.sdk.annotation.Saga;
                import eu.exeris.sdk.annotation.SagaStep;

                import java.util.UUID;

                @ExerisDomain(module = "shipping", path = "/shipments")
                @Saga(name = "ShipmentDispatch", trigger = @Saga.SagaTrigger(
                        type = Saga.SagaTrigger.TriggerType.API))
                public class Shipment {

                    private UUID id;
                    public UUID getId() { return id; }
                    public void setId(UUID id) { this.id = id; }

                    @Field(label = "Title")
                    private String title;
                    public String getTitle() { return title; }
                    public void setTitle(String title) { this.title = title; }

                    @SagaStep(order = 1, name = "pack", service = "warehouse", command = "Pack")
                    public void pack() {}
                }
                """);
        return sources;
    }

    /**
     * The consumer's side: the first step of each flow records the aggregate it runs for, and two
     * routes, {@code POST /seed} for the one shipment row and {@code POST /publish/{id}} for the
     * order event.
     */
    private static Map<String, String> harnessSources() {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("eu/exeris/e2e/sagaboot/TriggerApplication.java", """
                package eu.exeris.e2e.sagaboot;

                import eu.exeris.kernel.spi.persistence.TransactionalExecutor;

                public class TriggerApplication extends Application {

                    @Override
                    protected String subsystems() {
                        return "http,persistence,events,flow";
                    }

                    @Override
                    protected RuntimeComponents components(TransactionalExecutor transactionalExecutor) {
                        return new TriggerComponents(transactionalExecutor);
                    }
                }
                """);
        sources.put("eu/exeris/e2e/sagaboot/TriggerComponents.java", """
                package eu.exeris.e2e.sagaboot;

                import eu.exeris.e2e.sagaboot.domain.Shipment;
                import eu.exeris.e2e.sagaboot.saga.OrderFulfilmentFlow;
                import eu.exeris.e2e.sagaboot.saga.ShipmentDispatchFlow;
                import eu.exeris.kernel.core.http.routing.HttpRouter;
                import eu.exeris.kernel.spi.context.KernelProviders;
                import eu.exeris.kernel.spi.flow.model.FlowContext;
                import eu.exeris.kernel.spi.flow.model.FlowOutcome;
                import eu.exeris.kernel.spi.http.HttpMethod;
                import eu.exeris.kernel.spi.http.HttpStatus;
                import eu.exeris.kernel.spi.persistence.TransactionalExecutor;

                import java.util.List;
                import java.util.UUID;
                import java.util.concurrent.CopyOnWriteArrayList;

                public class TriggerComponents extends RuntimeComponents {

                    /** The aggregate each saga ran for, as "order:id" and "shipment:id". */
                    public static final List<String> RUNS = new CopyOnWriteArrayList<>();

                    private final TransactionalExecutor executor;

                    public TriggerComponents(TransactionalExecutor transactionalExecutor) {
                        super(transactionalExecutor);
                        this.executor = transactionalExecutor;
                    }

                    @Override
                    public void configureRoutes(HttpRouter.Builder routes) {
                        routes.route(HttpMethod.GET, "/probe", exchange -> exchange.respond(HttpStatus.OK));
                        routes.route(HttpMethod.POST, "/seed", exchange -> {
                            executor.executeManaged(conn -> conn.executeUpdate(
                                    "CREATE TABLE shipments (id UUID PRIMARY KEY, title VARCHAR(255))"));
                            Shipment shipment = new Shipment();
                            shipment.setId(UUID.fromString("00000000-0000-4000-8000-0000000005a1"));
                            shipment.setTitle("first");
                            shipmentRepository().save(shipment);
                            exchange.respond(HttpStatus.NO_CONTENT);
                        });
                        routes.route(HttpMethod.POST, "/publish/{id}", exchange -> {
                            orderEventPublisher().publishOrderPlacedEvent(
                                    UUID.fromString(exchange.pathParams().get("id")));
                            exchange.respond(HttpStatus.NO_CONTENT);
                        });
                    }

                    @Override
                    protected OrderFulfilmentFlow createOrderFulfilmentFlow() {
                        return new OrderFulfilmentFlow(KernelProviders.flowEngine()) {
                            @Override
                            protected FlowOutcome reserve(FlowContext context) {
                                RUNS.add("order:" + correlationId(context));
                                return super.reserve(context);
                            }
                        };
                    }

                    @Override
                    protected ShipmentDispatchFlow createShipmentDispatchFlow() {
                        return new ShipmentDispatchFlow(KernelProviders.flowEngine()) {
                            @Override
                            protected FlowOutcome pack(FlowContext context) {
                                RUNS.add("shipment:" + correlationId(context));
                                return super.pack(context);
                            }
                        };
                    }
                }
                """);
        return sources;
    }
}
