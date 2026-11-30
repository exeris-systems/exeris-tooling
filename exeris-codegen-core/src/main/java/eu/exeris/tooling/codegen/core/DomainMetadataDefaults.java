package eu.exeris.tooling.codegen.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;

/**
 * The SDK defaults of the {@code @ExerisDomain} switches that the {@code DomainMetadata} record
 * cannot express, applied to a metadata tree before it is bound.
 *
 * <p>The record carries a primitive {@code boolean} for {@code restApi}, which Jackson reads as
 * {@code false} when the key is absent, while the annotation declares {@code true} and the
 * TypeScript schema reads an absent key as {@code true}. Putting the default into the tree makes
 * every reader of the metadata files agree with the annotation. {@code internalClient} defaults to
 * {@code false} in both, so an absent key needs no entry.
 *
 * <p>A field that carries no {@code inCreate} or {@code inUpdate} key reads as
 * {@link #ABSENT_LIFECYCLE_FLAG}: a file means the same whether an earlier SDK wrote it, omitting a
 * {@code false}, or the pinned one wrote both keys. A hand-written file names both keys for a field
 * the create and update bodies offer. The TypeScript loader states the same rule as
 * {@code ABSENT_LIFECYCLE_FLAG} in {@code domain-model.ts}.
 *
 * <p>The class also holds the reading rule of {@code standaloneSaga}, a key of tooling's own that
 * is read from the tree beside the bound record: see {@link #isStandaloneSaga}.
 *
 * @since 0.12
 */
public final class DomainMetadataDefaults {

    /** What an absent {@code inCreate} or {@code inUpdate} key reads as. */
    public static final boolean ABSENT_LIFECYCLE_FLAG = false;

    /**
     * The key the processor writes into the metadata file of a {@code @Saga} type that carries no
     * {@code @ExerisDomain}. Tooling's own key, not a member of the SDK record.
     */
    public static final String STANDALONE_SAGA = "standaloneSaga";

    private static final String REST_API = "restApi";
    private static final String FIELDS = "fields";
    private static final List<String> LIFECYCLE_FLAGS = List.of("inCreate", "inUpdate");

    private DomainMetadataDefaults() {
    }

    /**
     * Writes {@code "restApi": true} into a domain metadata tree that has no such key, and
     * {@link #ABSENT_LIFECYCLE_FLAG} for each {@code inCreate} and {@code inUpdate} key a field lacks.
     *
     * @param domain the tree of one entity's metadata file; anything but an object is left alone
     */
    public static void applyAbsentKeyDefaults(JsonNode domain) {
        if (domain instanceof ObjectNode object && !object.has(REST_API)) {
            object.put(REST_API, true);
        }
        if (domain != null && domain.path(FIELDS).isArray()) {
            for (JsonNode field : domain.path(FIELDS)) {
                if (field instanceof ObjectNode fieldObject) {
                    for (String flag : LIFECYCLE_FLAGS) {
                        if (!fieldObject.has(flag)) {
                            fieldObject.put(flag, ABSENT_LIFECYCLE_FLAG);
                        }
                    }
                }
            }
        }
    }

    /**
     * Reads the {@value #STANDALONE_SAGA} key of a domain metadata tree. An absent key, and any
     * value but the boolean {@code true}, reads as {@code false}: a file written by a processor
     * that did not write the key describes an entity.
     *
     * @param domain the tree of one metadata file
     * @return {@code true} when the file describes a standalone saga, which is a saga flow and not
     *         an entity
     */
    public static boolean isStandaloneSaga(JsonNode domain) {
        return domain != null && domain.path(STANDALONE_SAGA).isBoolean()
                && domain.path(STANDALONE_SAGA).asBoolean();
    }
}
