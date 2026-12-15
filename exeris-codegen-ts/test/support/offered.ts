import { DomainMetadataSchema, type DomainMetadata } from '../../src/models/domain-model.js';

/**
 * Parses hand-written domain metadata whose fields the create and update bodies offer: it names
 * `true` for each of `inCreate` and `inUpdate` that a fixture omits, so the fixture reaches the
 * schema with both keys named, and a key the fixture names itself is kept. The schema on its own
 * reads an absent key as ABSENT_LIFECYCLE_FLAG.
 */
export function parseOffered(domain: Record<string, unknown>): DomainMetadata {
  const fields = Array.isArray(domain.fields)
    ? domain.fields.map((f) => ({ inCreate: true, inUpdate: true, ...(f as Record<string, unknown>) }))
    : domain.fields;
  return DomainMetadataSchema.parse({ ...domain, fields });
}
