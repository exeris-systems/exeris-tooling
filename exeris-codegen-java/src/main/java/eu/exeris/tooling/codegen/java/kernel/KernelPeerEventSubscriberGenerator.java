package eu.exeris.tooling.codegen.java.kernel;

import com.palantir.javapoet.ClassName;
import com.palantir.javapoet.CodeBlock;
import com.palantir.javapoet.FieldSpec;
import com.palantir.javapoet.MethodSpec;
import com.palantir.javapoet.ParameterSpec;
import com.palantir.javapoet.ParameterizedTypeName;
import com.palantir.javapoet.TypeName;
import com.palantir.javapoet.TypeSpec;
import eu.exeris.sdk.sourcemodel.ast.FieldMetadata;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.core.generator.KernelArtifactGenerator.ArtifactType;
import eu.exeris.tooling.codegen.java.support.KernelEventSupport;
import eu.exeris.tooling.codegen.java.support.KernelScaffold;
import eu.exeris.tooling.codegen.java.support.PeerEventSubscriber;
import eu.exeris.tooling.codegen.java.support.PeerEvents;
import eu.exeris.tooling.codegen.java.support.PeerModel;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Writes one subscriber per peer entity whose events the consumer lists (ADR-115 obligations 5 to
 * 11 and 16), in the peer's own package.
 *
 * <p>The subscriber registers the name, ordinal, flags and topic the peer's {@code events.json}
 * records, so its registration equals the producer's and names a topic whatever the producer
 * declared. Per event it declares a payload record typed from the peer's entity, a method the
 * application overrides, and a private handler that decodes, checks the owner and calls it. The
 * handler closes the payload on every path.
 *
 * <p>An entity with a {@code GLOBAL} data scope is subscribed once. A {@code TENANT} or
 * {@code UNIVERSE} entity is subscribed once per isolation key, inside a bound storage context,
 * through {@code subscribeScoped}; the handler rebinds that context around the application method,
 * because a brokered bus delivers on a thread that holds none of the publisher's bindings.
 *
 * <p>The files name only {@code java.*}, {@code eu.exeris.kernel.spi.*} and the build's own
 * packages. The generator shares the SPI names with {@link KernelEventGenerator} and
 * {@link KernelEventHandlerGenerator} through {@link KernelEventSupport}, and the payload record
 * with the publisher.
 *
 * @implNote Emission is JavaPoet-based (ADR-015).
 * @since 0.12
 */
public final class KernelPeerEventSubscriberGenerator {

    private static final String JAVA_LANG = "java.lang";
    private static final String JAVA_UTIL = "java.util";
    private static final String RETURN = "return";
    private static final String THROW_NEW = "throw new $T($S)";
    private static final String LOG_DROPPED = "LOG.log($T.ERROR, $S, descriptor.toEventUuid())";
    private static final String PAYLOAD_OF = "Payload of ";

    private static final ClassName EVENT_ENGINE = KernelEventSupport.EVENT_ENGINE;
    private static final ClassName EVENT_DESCRIPTOR = KernelEventSupport.EVENT_DESCRIPTOR;
    private static final ClassName EVENT_PAYLOAD = KernelEventSupport.EVENT_PAYLOAD;
    private static final ClassName EVENT_TYPE_SPEC = KernelEventSupport.EVENT_TYPE_SPEC;
    private static final ClassName SUBSCRIPTION_TOKEN = KernelEventSupport.SUBSCRIPTION_TOKEN;
    private static final ClassName KERNEL_PROVIDERS = KernelEventSupport.KERNEL_PROVIDERS;
    private static final ClassName CODEC = KernelEventSupport.EVENT_PAYLOAD_CODEC;
    private static final ClassName CODEC_REGISTRY = KernelEventSupport.EVENT_PAYLOAD_CODEC_REGISTRY;
    private static final ClassName CODEC_CONTEXT = KernelEventSupport.EVENT_CODEC_CONTEXT;
    private static final ClassName STORAGE_CONTEXT = ClassName.get("eu.exeris.kernel.spi.security", "StorageContext");
    private static final String STORAGE_CONTEXT_MISSING =
            "eu.exeris.kernel.spi.exceptions.security.StorageContextMissingException";
    private static final String EVENT_BUS_EXCEPTION = "eu.exeris.kernel.spi.exceptions.events.EventBusException";
    private static final ClassName SCOPED_VALUE = ClassName.get(JAVA_LANG, "ScopedValue");
    private static final ClassName STATE_EXCEPTION = ClassName.get(JAVA_LANG, "IllegalStateException");
    private static final ClassName RUNTIME_EXCEPTION = ClassName.get(JAVA_LANG, "RuntimeException");
    private static final ClassName LIST = ClassName.get(JAVA_UTIL, "List");
    private static final ClassName ARRAY_LIST = ClassName.get(JAVA_UTIL, "ArrayList");
    private static final ClassName MAP = ClassName.get(JAVA_UTIL, "Map");
    private static final ClassName LINKED_HASH_MAP = ClassName.get(JAVA_UTIL, "LinkedHashMap");

    private static final String SUBSCRIPTIONS = "subscriptions";
    private static final String CODEC_REGISTRY_FIELD = "codecRegistry";
    private static final String ISOLATION_KEY = "isolationKey";
    private static final TypeName LIST_OF_TOKENS = ParameterizedTypeName.get(LIST, SUBSCRIPTION_TOKEN);

    /**
     * Creates the generator. It keeps no state, so one instance serves every peer.
     */
    public KernelPeerEventSubscriberGenerator() {
        // no state to initialise
    }

    /**
     * Generates the subscribers of one peer.
     *
     * @param model       the bound contract
     * @param packageName the peer's package, from {@code PeerPackages.packageName}
     * @return one file per subscriber, sorted by the entity's qualified name; none when the consumer
     *         lists no event of the peer
     */
    public List<GeneratedFile> generate(PeerModel model, String packageName) {
        KernelPeerTypeGenerator.Resolver resolver = KernelPeerTypeGenerator.resolverFor(model, packageName);
        List<GeneratedFile> files = new ArrayList<>();
        for (PeerEventSubscriber subscriber : model.subscribers()) {
            TypeSpec type = subscriberType(model.peer(), subscriber, packageName, resolver);
            files.add(new GeneratedFile(packageName, type.name(), KernelScaffold.render(packageName, type),
                    ArtifactType.PEER_CONTRACT));
        }
        return files;
    }

    private static TypeSpec subscriberType(String peer, PeerEventSubscriber subscriber, String packageName,
                                           KernelPeerTypeGenerator.Resolver resolver) {
        String className = subscriber.className();
        ClassName selfType = ClassName.get(packageName, className);
        TypeSpec.Builder type = KernelScaffold.publicClass(className)
                .addField(KernelScaffold.loggerField(selfType));
        addClassJavadoc(type, peer, subscriber);

        for (PeerEventSubscriber.Event event : subscriber.events()) {
            type.addField(specConstant(event.entry()));
        }
        type.addField(FieldSpec.builder(EVENT_ENGINE, "eventEngine", Modifier.PRIVATE, Modifier.FINAL).build());
        type.addField(FieldSpec.builder(CODEC_REGISTRY, CODEC_REGISTRY_FIELD, Modifier.PRIVATE, Modifier.FINAL)
                .build());
        type.addField(subscriber.scoped() ? scopedSubscriptionsField() : globalSubscriptionsField());

        type.addMethod(constructor(subscriber));
        type.addMethod(subscribe(subscriber));
        type.addMethod(unsubscribe(subscriber));
        type.addMethod(release());
        if (subscriber.needsCodec()) {
            type.addMethod(requireCodec(subscriber));
        }
        for (PeerEventSubscriber.Event event : subscriber.events()) {
            if (event.hasRecord()) {
                type.addType(payloadRecord(event, resolver));
            }
            type.addMethod(applicationMethod(peer, event, selfType));
            type.addMethod(handler(subscriber, event, selfType));
        }
        return type.build();
    }

    private static void addClassJavadoc(TypeSpec.Builder type, String peer, PeerEventSubscriber subscriber) {
        type.addJavadoc("Generated subscriber for the events of $L that peer '$L' publishes and this build lists.\n",
                subscriber.entity().entityName(), peer);
        type.addJavadoc("<p>Each event registers the name, ordinal, flags and topic the peer's contract records,\n");
        type.addJavadoc("so the registration equals the producer's. Override an {@code on<Event>} method to act on\n");
        type.addJavadoc("an event; the default logs it. The payload is decoded before the method is called, and\n");
        type.addJavadoc("released on every path.\n");
        type.addJavadoc("<p>An event whose payload is empty, whose codec does not resolve, or that does not\n");
        type.addJavadoc("decode is logged and dropped. An exception from an {@code on<Event>} method propagates\n");
        type.addJavadoc("to the bus.\n");
        type.addJavadoc("<p><b>Delivery.</b>\n");
        type.addJavadoc("<ul>\n");
        type.addJavadoc("<li>Under auto commit, consumption is at-most-once.</li>\n");
        type.addJavadoc("<li>Under manual commit, an exception from an {@code on<Event>} method ends the consumer\n");
        type.addJavadoc("loop without committing. Every event type of the engine stops with it, and a restart\n");
        type.addJavadoc("redelivers the batch.</li>\n");
        type.addJavadoc("<li>There is no dead-letter topic. Deduplication on {@code descriptor.toEventUuid()} is\n");
        type.addJavadoc("the application's. No order is promised. A new consumer group reads each topic from its\n");
        type.addJavadoc("start.</li>\n");
        type.addJavadoc("<li>{@code processingGuarantee}, {@code requiresIdempotency} and {@code useOutbox} do not\n");
        type.addJavadoc("reach the generated code, so this delivery holds whatever the producer declares.</li>\n");
        type.addJavadoc("</ul>\n");
        if (subscriber.scoped()) {
            type.addJavadoc("<p><b>Scope.</b> The entity's data scope is $L, so {@link #subscribe()} must run\n",
                    subscriber.dataScope().name());
            type.addJavadoc("inside a bound storage context. It subscribes under that context's isolation key,\n");
            type.addJavadoc("once per key. An application subscribes each tenant from an override of\n");
            type.addJavadoc("{@code RuntimeComponents.decorate(HttpRouter)}. An event consumed before its tenant\n");
            type.addJavadoc("subscribes is not delivered, and under manual commit it is committed. Delivery\n");
            type.addJavadoc("compares isolation ordinals only, so the events of a {@code TENANT} or\n");
            type.addJavadoc("{@code UNIVERSE} entity reach only the subscription whose key carries the event's own\n");
            type.addJavadoc("ordinal. Both services register every tenant key with the same ordinal. The\n");
            type.addJavadoc("application method runs inside the subscription's storage context.\n");
        }
        List<String> left = new ArrayList<>();
        for (PeerEventSubscriber.Event event : subscriber.events()) {
            if (!event.leftOut().isEmpty()) {
                left.add(event.entry().name() + ": " + event.leftOut().stream().map(PeerEvents.Element::describe)
                        .collect(Collectors.joining(", ")));
            }
        }
        if (!left.isEmpty()) {
            type.addJavadoc("<p><b>Payload elements left out.</b> The contract records these elements, and the\n");
            type.addJavadoc("entity has no field of that name and type to give them a type. The record omits\n");
            type.addJavadoc("them, and the codec ignores them on decode.\n");
            type.addJavadoc("<ul>\n");
            for (String line : left) {
                type.addJavadoc("<li>$L</li>\n", KernelScaffold.javadocText(line));
            }
            type.addJavadoc("</ul>\n");
        }
        type.addJavadoc("<p><b>DO NOT EDIT</b> - Regenerate from the peer's contract.\n");
    }

    private static FieldSpec specConstant(PeerEvents.Entry entry) {
        return FieldSpec.builder(EVENT_TYPE_SPEC, KernelEventSupport.toConstantCase(entry.name()),
                        Modifier.PRIVATE, Modifier.STATIC, Modifier.FINAL)
                .initializer("new $T($S, $L, $L, $L, $S)", EVENT_TYPE_SPEC, entry.name(), entry.ordinal(),
                        entry.persistent(), entry.ordered(), entry.topic())
                .build();
    }

    private static FieldSpec globalSubscriptionsField() {
        return FieldSpec.builder(LIST_OF_TOKENS, SUBSCRIPTIONS, Modifier.PRIVATE, Modifier.FINAL)
                .initializer("new $T<>()", ARRAY_LIST)
                .build();
    }

    private static FieldSpec scopedSubscriptionsField() {
        return FieldSpec.builder(ParameterizedTypeName.get(MAP, ClassName.get(String.class), LIST_OF_TOKENS),
                        SUBSCRIPTIONS, Modifier.PRIVATE, Modifier.FINAL)
                .addJavadoc("One set of subscriptions per isolation key.\n")
                .initializer("new $T<>()", LINKED_HASH_MAP)
                .build();
    }

    private static MethodSpec constructor(PeerEventSubscriber subscriber) {
        MethodSpec.Builder ctor = MethodSpec.constructorBuilder()
                .addModifiers(Modifier.PUBLIC)
                .addParameter(EVENT_ENGINE, "eventEngine")
                .addParameter(CODEC_REGISTRY, CODEC_REGISTRY_FIELD)
                .addJavadoc("Registers each listed event type with the engine's registry.\n")
                .addJavadoc("@param eventEngine the engine to register event types with and subscribe on\n")
                .addJavadoc("@param $L the codec registry payloads are decoded with; {@code null} refuses\n",
                        CODEC_REGISTRY_FIELD)
                .addJavadoc("       {@link #subscribe()} while an event has a payload record\n")
                .addStatement("this.eventEngine = eventEngine")
                .addStatement("this.$L = $L", CODEC_REGISTRY_FIELD, CODEC_REGISTRY_FIELD);
        for (PeerEventSubscriber.Event event : subscriber.events()) {
            ctor.addStatement("eventEngine.registry().register($L)",
                    KernelEventSupport.toConstantCase(event.entry().name()));
        }
        return ctor.build();
    }

    private static MethodSpec subscribe(PeerEventSubscriber subscriber) {
        MethodSpec.Builder method = MethodSpec.methodBuilder("subscribe")
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeName.VOID);
        if (subscriber.needsCodec()) {
            method.addStatement("requireCodec()");
        }
        if (subscriber.scoped()) {
            method.addJavadoc("Subscribes every listed event under the isolation key of the bound storage context.\n")
                    .addJavadoc("@throws $L {@code EX-SEC-2004} if no storage context is bound\n",
                            STORAGE_CONTEXT_MISSING)
                    .addJavadoc("@throws $T if the bound context carries no isolation key, or that key is already\n",
                            STATE_EXCEPTION)
                    .addJavadoc("        subscribed; or if an event has a payload record and no codec registry was\n")
                    .addJavadoc("        passed\n")
                    .addJavadoc("@throws $L {@code EX-EVENT-6011} if the bound isolation key is not registered in\n",
                            EVENT_BUS_EXCEPTION)
                    .addJavadoc("        {@code engine.isolationRegistry()}\n")
                    .addStatement("$T context = $T.storageContext()", STORAGE_CONTEXT, KERNEL_PROVIDERS)
                    .addStatement("$T $L = context.isolationKey().orElseThrow(() -> new $T($S))", String.class,
                            ISOLATION_KEY, STATE_EXCEPTION, "The bound storage context carries no isolation key")
                    .beginControlFlow("if ($L.containsKey($L))", SUBSCRIPTIONS, ISOLATION_KEY)
                    .addStatement(THROW_NEW, STATE_EXCEPTION,
                            "Already subscribed under the bound isolation key; call unsubscribe() first")
                    .endControlFlow();
        } else {
            method.addJavadoc("Subscribes every listed event.\n")
                    .addJavadoc("@throws $T if already subscribed, or if an event has a payload record and no\n",
                            STATE_EXCEPTION)
                    .addJavadoc("        codec registry was passed\n")
                    .beginControlFlow("if (!$L.isEmpty())", SUBSCRIPTIONS)
                    .addStatement(THROW_NEW, STATE_EXCEPTION,
                            "Already subscribed; call unsubscribe() before subscribing again")
                    .endControlFlow();
        }
        method.addStatement("$T tokens = new $T<>()", LIST_OF_TOKENS, ARRAY_LIST)
                .beginControlFlow("try");
        for (PeerEventSubscriber.Event event : subscriber.events()) {
            String name = event.entry().name();
            String constant = KernelEventSupport.toConstantCase(name);
            if (subscriber.scoped()) {
                method.addStatement("""
                                tokens.add(eventEngine.bus().subscribeScoped($L.name(), (descriptor, payload) ->
                                $T.where($T.STORAGE_CONTEXT, context)
                                .run(() -> handle$L($Ldescriptor, payload))))""",
                        constant, SCOPED_VALUE, KERNEL_PROVIDERS, name,
                        checksOwner(subscriber, event) ? ISOLATION_KEY + ", " : "");
            } else {
                method.addStatement("tokens.add(eventEngine.bus().subscribe($L.name(), this::handle$L))",
                        constant, name);
            }
        }
        method.nextControlFlow("catch ($T e)", RUNTIME_EXCEPTION)
                .addStatement("release(tokens)")
                .addStatement("throw e")
                .endControlFlow();
        if (subscriber.scoped()) {
            method.addStatement("$L.put($L, tokens)", SUBSCRIPTIONS, ISOLATION_KEY);
        } else {
            method.addStatement("$L.addAll(tokens)", SUBSCRIPTIONS);
        }
        return method.build();
    }

    private static MethodSpec unsubscribe(PeerEventSubscriber subscriber) {
        MethodSpec.Builder method = MethodSpec.methodBuilder("unsubscribe")
                .addModifiers(Modifier.PUBLIC)
                .returns(TypeName.VOID);
        if (subscriber.scoped()) {
            method.addJavadoc("Releases the subscriptions of every isolation key. A no-op when none is held.\n")
                    .beginControlFlow("for ($T tokens : $L.values())", LIST_OF_TOKENS, SUBSCRIPTIONS)
                    .addStatement("release(tokens)")
                    .endControlFlow();
        } else {
            method.addJavadoc("Releases every subscription. A no-op when none is held.\n")
                    .addStatement("release($L)", SUBSCRIPTIONS);
        }
        return method.addStatement("$L.clear()", SUBSCRIPTIONS).build();
    }

    private static MethodSpec release() {
        return MethodSpec.methodBuilder("release")
                .addModifiers(Modifier.PRIVATE)
                .returns(TypeName.VOID)
                .addParameter(LIST_OF_TOKENS, "tokens")
                .beginControlFlow("for ($T token : tokens)", SUBSCRIPTION_TOKEN)
                .addStatement("eventEngine.bus().unsubscribe(token)")
                .endControlFlow()
                .build();
    }

    private static MethodSpec requireCodec(PeerEventSubscriber subscriber) {
        String names = subscriber.events().stream().filter(PeerEventSubscriber.Event::hasRecord)
                .map(e -> e.entry().name()).collect(Collectors.joining(", "));
        return MethodSpec.methodBuilder("requireCodec")
                .addModifiers(Modifier.PRIVATE)
                .returns(TypeName.VOID)
                .beginControlFlow("if ($L == null)", CODEC_REGISTRY_FIELD)
                .addStatement(THROW_NEW, STATE_EXCEPTION, "No event-payload codec registry was passed, "
                        + "and these events decode a payload: " + names + ". Override "
                        + "RuntimeComponents.eventPayloadCodecRegistry() to supply one")
                .endControlFlow()
                .build();
    }

    private static TypeSpec payloadRecord(PeerEventSubscriber.Event event,
                                          KernelPeerTypeGenerator.Resolver resolver) {
        List<ParameterSpec> components = new ArrayList<>();
        StringBuilder params = new StringBuilder();
        for (PeerEventSubscriber.Component component : event.components()) {
            FieldMetadata field = component.field();
            components.add(ParameterSpec.builder(resolver.resolve(field), component.element().name()).build());
            params.append("@param ").append(component.element().name()).append(' ')
                    .append(KernelPeerTypeGenerator.componentDoc(field, resolver)).append('\n');
        }
        return KernelEventGenerator.payloadRecordBuilder(event.entry().name(), components)
                .addJavadoc("The payload of {@code $L}, typed from the peer's entity.\n", event.entry().name())
                .addJavadoc("\n")
                .addJavadoc("$L", params.toString())
                .build();
    }

    private static MethodSpec applicationMethod(String peer, PeerEventSubscriber.Event event,
                                                ClassName selfType) {
        String name = event.entry().name();
        MethodSpec.Builder method = MethodSpec.methodBuilder("on" + name)
                .addModifiers(Modifier.PROTECTED)
                .returns(TypeName.VOID)
                .addParameter(EVENT_DESCRIPTOR, "descriptor")
                .addJavadoc("Called with each {@code $L} event of peer '$L'. The default logs it; override it to\n",
                        name, peer)
                .addJavadoc("act on the event.\n")
                .addJavadoc("<p>Deduplicate on {@code descriptor.toEventUuid()}; the aggregate is\n")
                .addJavadoc("{@code descriptor.toStreamUuid()}.\n")
                .addJavadoc("@param descriptor routing metadata: event id, aggregate id, ordinal, flags, time\n");
        if (event.hasRecord()) {
            method.addParameter(selfType.nestedClass(KernelEventGenerator.payloadRecordName(name)), "payload")
                    .addJavadoc("@param payload the decoded payload\n");
        }
        return method.addStatement("LOG.log($T.DEBUG, $S, descriptor.toEventUuid(), descriptor.toStreamUuid())",
                        KernelScaffold.LOGGER_LEVEL, "Received " + name + ": eventId={0} streamId={1}")
                .build();
    }

    private static MethodSpec handler(PeerEventSubscriber subscriber, PeerEventSubscriber.Event event,
                                      ClassName selfType) {
        String name = event.entry().name();
        MethodSpec.Builder method = MethodSpec.methodBuilder("handle" + name)
                .addModifiers(Modifier.PRIVATE)
                .returns(TypeName.VOID);
        if (checksOwner(subscriber, event)) {
            method.addParameter(String.class, ISOLATION_KEY);
        }
        method.addParameter(EVENT_DESCRIPTOR, "descriptor").addParameter(EVENT_PAYLOAD, "payload");
        method.beginControlFlow("try (payload)");
        if (!event.hasRecord()) {
            method.addStatement("on$L(descriptor)", name);
            return method.endControlFlow().build();
        }
        ClassName recordType = selfType.nestedClass(KernelEventGenerator.payloadRecordName(name));
        method.addStatement("$T codec = $L.resolve($T.class, $T.JSON)", CODEC, CODEC_REGISTRY_FIELD, recordType,
                        CODEC_CONTEXT)
                .beginControlFlow("if (codec == null)")
                .addStatement(LOG_DROPPED, KernelScaffold.LOGGER_LEVEL,
                        "No event-payload codec resolved for " + name + "; dropped: eventId={0}")
                .addStatement(RETURN)
                .endControlFlow()
                .addStatement("$T decoded", recordType)
                .beginControlFlow("try")
                .addStatement("decoded = ($T) codec.decode(payload, $T.class, $T.json($S))", recordType, recordType,
                        CODEC_CONTEXT, name)
                .nextControlFlow("catch ($T e)", RUNTIME_EXCEPTION)
                .addStatement("LOG.log($T.ERROR, $S, e.getClass().getName(), descriptor.toEventUuid())",
                        KernelScaffold.LOGGER_LEVEL,
                        PAYLOAD_OF + name + " could not be decoded ({0}); dropped: eventId={1}")
                .addStatement(RETURN)
                .endControlFlow()
                .beginControlFlow("if (decoded == null)")
                .addStatement(LOG_DROPPED, KernelScaffold.LOGGER_LEVEL,
                        PAYLOAD_OF + name + " is empty; dropped: eventId={0}")
                .addStatement(RETURN)
                .endControlFlow();
        if (checksOwner(subscriber, event)) {
            method.addCode(ownerCheck(subscriber.ownerField(), name));
        }
        return method.addStatement("on$L(descriptor, decoded)", name).endControlFlow().build();
    }

    /** Whether the payload record carries the entity's owner field, which is then held to the subscription's key. */
    private static boolean checksOwner(PeerEventSubscriber subscriber, PeerEventSubscriber.Event event) {
        return subscriber.scoped() && subscriber.ownerField() != null
                && event.components().stream().anyMatch(c -> c.element().name().equals(subscriber.ownerField()));
    }

    private static CodeBlock ownerCheck(String ownerField, String eventName) {
        return CodeBlock.builder()
                .beginControlFlow("if (!$L.equalsIgnoreCase(String.valueOf(decoded.$L())))", ISOLATION_KEY, ownerField)
                .addStatement(LOG_DROPPED, KernelScaffold.LOGGER_LEVEL,
                        PAYLOAD_OF + eventName + " names an owner other than the isolation key of the subscription; "
                                + "dropped: eventId={0}")
                .addStatement(RETURN)
                .endControlFlow()
                .build();
    }
}
