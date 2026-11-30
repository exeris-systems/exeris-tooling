package eu.exeris.tooling.codegen.java.kernel;

import static eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator.ASSERTIONS;
import static eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator.FIXED_ID;
import static eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator.HTTP_STATUS;
import static eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator.OPTIONAL;
import static eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator.UUID;
import static eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator.invoke;
import static eu.exeris.tooling.codegen.java.kernel.KernelHandlerTestGenerator.test;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.TypeSpec;

import java.util.List;

/**
 * Emits the generated handler test cases for the saga start route (ADR-058, ADR-113): {@code 202}
 * with the ids, the same ids on a repeated start, {@code 404} for an absent row, {@code 400} for
 * a malformed id and {@code 503} when the flow engine refuses.
 */
final class KernelHandlerSagaStartTests {

    private static final String HANDLER_METHOD = "handleStartSaga";
    private static final String ASSERT_STATUS = "$T.assertThat(exchange.status()).isEqualTo($T.$L)";
    private static final String ASSERT_NOT_SCHEDULED = "$T.assertThat(engine.scheduled).isNull()";

    private KernelHandlerSagaStartTests() {
    }

    /** What every case shares: the types it names and the request it sends. */
    record StartCase(ClassName entityType, ClassName handlerType, ClassName exchangeType,
                     ClassName recordingFlow, ClassName bodyType, ClassName stubType,
                     ClassName flowType, String url, boolean tenantScoped) {
    }

    /**
     * The url a start request is sent to.
     *
     * @param basePath the entity's path
     * @return the start route of the fixture row
     */
    static String startUrl(String basePath) {
        return basePath + "/" + FIXED_ID + "/saga";
    }

    static List<MethodSpec> cases(StartCase c) {
        return List.of(acceptedTest(c), repeatedStartTest(c), absentTest(c), malformedIdTest(c),
                refusedTest(c));
    }

    /** The service holding the row, the flow over a recording engine, and the handler over both. */
    private static void arrange(MethodSpec.Builder m, StartCase c) {
        m.addStatement("$T service = new $T()", c.stubType(), c.stubType())
                .addStatement("service.byId = $T.of(new $T())", OPTIONAL, c.entityType())
                .addStatement("$T engine = new $T()", c.recordingFlow(), c.recordingFlow())
                .addStatement("$T saga = new $T(engine)", c.flowType(), c.flowType())
                .addStatement("$T handler = newHandler(service, new $T(), saga)", c.handlerType(), c.bodyType());
    }

    private static void post(MethodSpec.Builder m, StartCase c, String url, String id) {
        m.addStatement("$T exchange = $T.post($S).withPathParam($S, $S)",
                c.exchangeType(), c.exchangeType(), url, "id", id);
        m.addStatement(invoke(HANDLER_METHOD, c.tenantScoped()));
    }

    private static MethodSpec acceptedTest(StartCase c) {
        MethodSpec.Builder m = test(HANDLER_METHOD + "RespondsAcceptedWithTheInstanceAndTheCorrelationId");
        m.addJavadoc("A start for an existing row schedules the saga under the row's instance id and\n")
                .addJavadoc("answers 202 with that id and the row's.\n");
        arrange(m, c);
        post(m, c, c.url(), FIXED_ID);
        m.addStatement(ASSERT_STATUS, ASSERTIONS, HTTP_STATUS, "ACCEPTED")
                .addStatement("$T started = ($T) exchange.body()", c.handlerType().nestedClass("SagaStart"),
                        c.handlerType().nestedClass("SagaStart"))
                .addStatement("$T.assertThat(started.correlationId()).isEqualTo($T.fromString($S))",
                        ASSERTIONS, UUID, FIXED_ID)
                .addStatement("$T.assertThat(started.instanceId()).isEqualTo($T.instanceId($T.fromString($S)))",
                        ASSERTIONS, c.flowType(), UUID, FIXED_ID)
                .addStatement("$T.assertThat(engine.scheduled).isSameAs(saga.initialize())", ASSERTIONS);
        return m.build();
    }

    private static MethodSpec repeatedStartTest(StartCase c) {
        MethodSpec.Builder m = test(HANDLER_METHOD + "RespondsWithTheSameIdsOnARepeatedStart");
        m.addJavadoc("The instance id is derived from the row's id, so a retried request names the\n")
                .addJavadoc("instance the first one started.\n");
        arrange(m, c);
        post(m, c, c.url(), FIXED_ID);
        m.addStatement("$T first = exchange.body()", Object.class);
        m.addStatement("$T again = $T.post($S).withPathParam($S, $S)", c.exchangeType(), c.exchangeType(),
                c.url(), "id", FIXED_ID);
        m.addStatement(invoke(HANDLER_METHOD, c.tenantScoped()).replace("exchange", "again"));
        m.addStatement(ASSERT_STATUS.replace("exchange", "again"), ASSERTIONS, HTTP_STATUS, "ACCEPTED")
                .addStatement("$T.assertThat(again.body()).isEqualTo(first)", ASSERTIONS);
        return m.build();
    }

    private static MethodSpec absentTest(StartCase c) {
        MethodSpec.Builder m = test(HANDLER_METHOD + "RespondsNotFoundWhenTheEntityIsAbsent");
        m.addJavadoc("No row, no instance: nothing reaches the scheduler.\n");
        arrange(m, c);
        m.addStatement("service.byId = $T.empty()", OPTIONAL);
        post(m, c, c.url(), FIXED_ID);
        m.addStatement(ASSERT_STATUS, ASSERTIONS, HTTP_STATUS, "NOT_FOUND")
                .addStatement(ASSERT_NOT_SCHEDULED, ASSERTIONS);
        return m.build();
    }

    private static MethodSpec malformedIdTest(StartCase c) {
        MethodSpec.Builder m = test(HANDLER_METHOD + "RespondsBadRequestOnAMalformedId");
        m.addJavadoc("The id guard runs before the service is consulted, so a malformed path\n")
                .addJavadoc("parameter reaches neither it nor the scheduler.\n");
        arrange(m, c);
        post(m, c, c.url().replace(FIXED_ID, "not-a-uuid"), "not-a-uuid");
        m.addStatement(ASSERT_STATUS, ASSERTIONS, HTTP_STATUS, "BAD_REQUEST")
                .addStatement("$T.assertThat(service.lookedUp).isNull()", ASSERTIONS)
                .addStatement(ASSERT_NOT_SCHEDULED, ASSERTIONS);
        return m.build();
    }

    private static MethodSpec refusedTest(StartCase c) {
        MethodSpec.Builder m = test(HANDLER_METHOD + "RespondsServiceUnavailableWhenTheFlowEngineRefuses");
        m.addJavadoc("A flow engine that cannot take the start is a condition of the deployment, not\n")
                .addJavadoc("of the request, so it answers 503 and not 500.\n");
        TypeSpec refusing = TypeSpec.anonymousClassBuilder("new $T()", c.recordingFlow())
                .superclass(c.flowType())
                .addMethod(MethodSpec.methodBuilder("start")
                        .addAnnotation(Override.class)
                        .addModifiers(javax.lang.model.element.Modifier.PUBLIC)
                        .returns(UUID)
                        .addParameter(UUID, "correlationId")
                        .addStatement("throw new $T($S)",
                                ClassName.get("eu.exeris.kernel.spi.exceptions.flow", "FlowEngineException"),
                                "scheduler is full")
                        .build())
                .build();
        m.addStatement("$T service = new $T()", c.stubType(), c.stubType())
                .addStatement("service.byId = $T.of(new $T())", OPTIONAL, c.entityType())
                .addStatement("$T handler = newHandler(service, new $T(), $L)", c.handlerType(), c.bodyType(),
                        refusing);
        post(m, c, c.url(), FIXED_ID);
        m.addStatement(ASSERT_STATUS, ASSERTIONS, HTTP_STATUS, "SERVICE_UNAVAILABLE");
        return m.build();
    }
}
