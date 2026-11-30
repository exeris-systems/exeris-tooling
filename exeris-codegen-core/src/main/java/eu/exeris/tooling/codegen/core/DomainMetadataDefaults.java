package eu.exeris.tooling.codegen.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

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
 * @since 0.12
 */
public final class DomainMetadataDefaults {

    private static final String REST_API = "restApi";

    private DomainMetadataDefaults() {
    }

    /**
     * Writes {@code "restApi": true} into a domain metadata tree that has no such key.
     *
     * @param domain the tree of one entity's metadata file; anything but an object is left alone
     */
    public static void applyAbsentKeyDefaults(JsonNode domain) {
        if (domain instanceof ObjectNode object && !object.has(REST_API)) {
            object.put(REST_API, true);
        }
    }
}
