/**
 * The saga state machine of an entity written by the real processor, against the descriptions it
 * declares. `exeris-e2e-tests/src/test/resources/contract/saga-descriptions/` holds the saga the
 * processor writes for a `@Saga(description)` and a `@SagaStep(description)` carrying text that needs
 * escaping, and the Javadoc lines of the Java flow; `SagaDescriptionsContractE2ETest` holds the Java
 * side to the same files.
 */

import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import { createGeneratorContext } from '../../src/core/generator-registry.js';
import { SagaGenerator } from '../../src/generators/angular/saga-gen.js';
import { DomainMetadataSchema } from '../../src/models/domain-model.js';

// A missing file must fail the suite, not skip it: a check that cannot find its contract proves nothing.
const CONTRACT = new URL('../../../exeris-e2e-tests/src/test/resources/contract/saga-descriptions/', import.meta.url);
const read = (file: string): unknown => JSON.parse(readFileSync(fileURLToPath(new URL(file, CONTRACT)), 'utf8'));
const metadata = DomainMetadataSchema.parse(read('exeris-metadata/Order.json'));
const saga = metadata.sagaMetadata!;
const content = new SagaGenerator().generate(metadata, createGeneratorContext({}))!.content;

/** The descriptions as TSDoc writes them: one line, with a backslash before each character that opens a tag. */
const tsDoc = (text: string): string => text.replace(/[\\@{}<>]/g, (c) => `\\${c}`);

describe('the processor-written Order: @Saga.description and @SagaStep.description', () => {
  it('reads both descriptions from the metadata', () => {
    expect(saga.description).toContain('Fulfils an order */');
    expect(saga.steps[0]!.description).toContain('Holds stock */');
    expect(saga.steps[1]!.description).toBeUndefined();
  });

  it('documents the state machine with the saga description, escaped', () => {
    const doc = `/** ${tsDoc(saga.description!).replace('*/', '* /')} */\n@Injectable`;
    expect(content).toContain(doc);
    expect(content).toContain('\\{\\@link Hack\\}');
    expect(content).not.toContain('Fulfils an order */');
  });

  it('documents the described step, escaped, and leaves the other step undocumented', () => {
    const doc = `  /** ${tsDoc(saga.steps[0]!.description!).replace('*/', '* /')} */\n  {\n    name: 'reserve',`;
    expect(content).toContain(doc);
    expect(content).toContain("  },\n  {\n    name: 'charge',");
    expect(content).not.toContain('Holds stock */');
  });
});
