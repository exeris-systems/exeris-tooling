/**
 * `DomainMetadataSchema` and the Zod schemas it nests, against the SDK AST they mirror.
 *
 * `sdk-ast-projection.json` is the committed projection of the `ast-schema.json` that the pinned
 * `exeris-sdk-source-model` ships; `SdkAstProjectionTest` in `exeris-processor` rebuilds it from the
 * jar and fails when it differs, so the file is the SDK as far as this build can see it. This spec
 * holds the Zod schemas to it in both directions: an SDK component the schema lacks or reads as
 * another kind, and a schema key the SDK does not declare, each fails unless an explicit entry
 * below gives the reason. An entry that no longer describes a difference fails too, so the lists
 * cannot outlive the difference they excuse.
 *
 * Presence and kind are compared; defaults and optionality are not. The SDK serialises with
 * NON_NULL or NON_DEFAULT inclusion, so an absent key is a normal wire shape and each schema chooses
 * its own default. The one requiredness statement the SDK makes, a primitive component that is never
 * null, is held: such a key must not be nullable here.
 */

import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';
import type { ZodType } from 'zod';
import {
  ActionMetadataSchema,
  ActionParamMetadataSchema,
  BindingMetadataSchema,
  BlobMetadataSchema,
  ComponentNodeMetadataSchema,
  DomainEventMetadataSchema,
  DomainMetadataSchema,
  EventSourcedMetadataSchema,
  FieldMetadataSchema,
  GraphEdgeMetadataSchema,
  GraphMetadataSchema,
  GraphPropertyMetadataSchema,
  GraphQueryMetadataSchema,
  InternalApiMetadataSchema,
  NavMenuMetadataSchema,
  ProjectionMetadataSchema,
  RegionMetadataSchema,
  RelationshipMetadataSchema,
  SagaMetadataSchema,
  SagaStepMetadataSchema,
  SagaTriggerSchema,
  SystemFieldsMetadataSchema,
  UIGroupMetadataSchema,
  UIMetadataSchema,
  UITabMetadataSchema,
  ViewMetadataSchema,
} from '../../src/models/domain-model.js';

interface Property {
  kind: string;
  primitive?: true;
}

interface Projection {
  enums: Record<string, string[]>;
  records: Record<string, Record<string, Property>>;
}

// A missing file must fail the suite, not skip it: a check that cannot find its contract proves nothing.
const PROJECTION = JSON.parse(
  readFileSync(fileURLToPath(new URL('sdk-ast-projection.json', import.meta.url)), 'utf8'),
) as Projection;

/** The SDK record each Zod object schema mirrors. */
const MIRRORS: ReadonlyArray<readonly [string, ZodType]> = [
  ['ActionMetadata', ActionMetadataSchema],
  ['ActionParamMetadata', ActionParamMetadataSchema],
  ['BindingMetadata', BindingMetadataSchema],
  ['BlobMetadata', BlobMetadataSchema],
  ['ComponentNodeMetadata', ComponentNodeMetadataSchema],
  ['DomainEventMetadata', DomainEventMetadataSchema],
  ['DomainMetadata', DomainMetadataSchema],
  ['EventSourcedMetadata', EventSourcedMetadataSchema],
  ['FieldMetadata', FieldMetadataSchema],
  ['GraphEdgeMetadata', GraphEdgeMetadataSchema],
  ['GraphMetadata', GraphMetadataSchema],
  ['GraphPropertyMetadata', GraphPropertyMetadataSchema],
  ['GraphQueryMetadata', GraphQueryMetadataSchema],
  ['InternalApiMetadata', InternalApiMetadataSchema],
  ['NavMenuMetadata', NavMenuMetadataSchema],
  ['ProjectionMetadata', ProjectionMetadataSchema],
  ['RegionMetadata', RegionMetadataSchema],
  ['RelationshipMetadata', RelationshipMetadataSchema],
  ['SagaMetadata', SagaMetadataSchema],
  ['SagaMetadata.SagaTrigger', SagaTriggerSchema],
  ['SagaStepMetadata', SagaStepMetadataSchema],
  ['SystemFieldsMetadata', SystemFieldsMetadataSchema],
  ['UIMetadata', UIMetadataSchema],
  ['UIMetadata.UIGroupMetadata', UIGroupMetadataSchema],
  ['UIMetadata.UITabMetadata', UITabMetadataSchema],
  ['ViewMetadata', ViewMetadataSchema],
];

/** What a component the schema omits is, when nothing more specific is known about it. */
const UNREAD =
  'The schema omits it, so a parse strips it and no TS generator can read it; it is not classified for the front.';
const NO_EVENT_SOURCING = 'Event-sourced aggregates need a kernel SPI that no emitter targets.';
const NO_PROJECTIONS = 'No projection read model or endpoint is emitted on either side.';

/** One entry per component, all with the same reason. */
const entries = (record: string, components: readonly string[], reason: string): Record<string, string> =>
  Object.fromEntries(components.map((component) => [`${record}.${component}`, reason]));

const through = (owner: string): string =>
  `Reachable only through ${owner}, which the schema omits (see NOT_MODELLED).`;

/** SDK records no schema mirrors, each with the reason a reader of the TS side never meets it. */
const UNMIRRORED_RECORDS: Readonly<Record<string, string>> = {
  CapabilityModuleMetadata: 'A capability module is written to its own file, which loadMetadataFamilies does not read.',
  ProvidesMetadata: through('CapabilityModuleMetadata, whose file loadMetadataFamilies does not read'),
  RequiresMetadata: through('CapabilityModuleMetadata, whose file loadMetadataFamilies does not read'),
  ChannelMetadata: through('DomainMetadata.channel'),
  DerivedMetadata: through('FieldMetadata.derived'),
  EnumMetadata:
    'Read from enum_*.json as the EnumMetadataForGen interface, which is not a Zod schema, so this spec does not hold it.',
  'EnumMetadata.EnumValueMetadata': through('EnumMetadata, which is read as a plain interface'),
  EventHandlerMetadata: through('DomainMetadata.eventHandlers'),
  'EventSourcedMetadata.ProjectionConfig': through('EventSourcedMetadata.projections'),
  RuleMetadata: through('DomainMetadata.rules'),
  'SagaMetadata.MonitoringConfig': through('SagaMetadata.monitoring'),
  'SagaMetadata.SagaTransition': through('SagaMetadata.transitions'),
  'SagaStepMetadata.FieldMapping': through('SagaStepMetadata.inputMapping and outputMapping'),
  'SagaStepMetadata.InputMapping': through('SagaStepMetadata.inputMapping'),
  'SagaStepMetadata.OutputMapping': through('SagaStepMetadata.outputMapping'),
  ScheduleMetadata: through('ActionMetadata.schedule'),
  'UIMetadata.AutocompleteConfig': through('UIMetadata.UIFieldMetadata'),
  'UIMetadata.SelectConfig': through('UIMetadata.UIFieldMetadata'),
  'UIMetadata.SelectOption': through('UIMetadata.UIFieldMetadata'),
  'UIMetadata.UIFieldMetadata':
    'Reachable only through UIMetadata.fieldOverrides, which the schema omits, and ComponentNodeMetadata.field,'
    + ' which it reads as an opaque record.',
};

/** SDK components a mirrored schema does not carry (`Record.component`), each with its reason. */
const NOT_MODELLED: Readonly<Record<string, string>> = {
  ...entries('ActionMetadata', ['dangerous', 'idempotent', 'realTimeUpdates', 'requiresConfirmation', 'schedule'], UNREAD),
  ...entries(
    'ActionParamMetadata',
    ['displayName', 'max', 'maxLength', 'min', 'minLength', 'pattern'],
    UNREAD,
  ),
  ...entries('DomainMetadata', ['aggregate', 'channel', 'eventHandlers', 'roles', 'rules', 'sensitive', 'tags'], UNREAD),
  ...entries(
    'EventSourcedMetadata',
    [
      'archiveAfterDays', 'compactEvents', 'conflictResolution', 'enabled', 'eventHandlers', 'projections',
      'retentionPolicy', 'snapshotStrategy', 'versionField',
    ],
    NO_EVENT_SOURCING,
  ),
  ...entries('FieldMetadata', ['derived', 'descriptionKey', 'displayNameKey'], UNREAD),
  ...entries('InternalApiMetadata', ['hidden'], UNREAD),
  ...entries(
    'ProjectionMetadata',
    ['aggregateTypes', 'cacheable', 'eventClassNames', 'events', 'model', 'schema', 'topicPattern'],
    NO_PROJECTIONS,
  ),
  ...entries('RelationshipMetadata', ['searchEndpoint'], UNREAD),
  ...entries('SagaMetadata', ['monitoring', 'stateClass', 'transitions'], UNREAD),
  ...entries(
    'SagaStepMetadata',
    [
      'errorHandler', 'inputMapping', 'kind', 'outputMapping', 'producesEvents', 'required', 'retryBackoff',
      'skipOnConditionFalse',
    ],
    UNREAD,
  ),
  ...entries('UIMetadata', ['bulkActions', 'columns', 'defaultLayout', 'fieldOverrides'], UNREAD),
};

/** Schema keys the SDK record does not declare (`Record.key`), each with its reason. */
const NOT_IN_SDK: Readonly<Record<string, string>> = {
  'DomainMetadata.displayName': 'Not a component of the SDK record, so only hand-written metadata carries it.',
  'DomainMetadata.pluralName': 'Not a component of the SDK record, so only hand-written metadata carries it.',
  'DomainMetadata.apiPath': 'A full-path override that is not a component of the SDK record, so only hand-written metadata carries it.',
  'DomainMetadata.multiTenant': 'Not a component of the SDK record, whose dataScope carries the tenancy; no TS generator reads it.',
  'DomainMetadata.cacheSeconds': 'Cache configuration the SDK record does not carry; inert while cacheable is.',
  'DomainMetadata.standaloneSaga': "Tooling's own key: the processor writes it for a saga type that is not an entity.",
};

/** Keys present on both sides whose kinds differ on purpose (`Record.key`), each with its reason. */
const KIND_DIFFERENCES: Readonly<Record<string, string>> = {
  'ComponentNodeMetadata.field': 'Read as an opaque record; no TS generator reads the render facet.',
  'DomainEventMetadata.trigger': 'An open string: no TS emitter reads it, so narrowing it would only make parsing stricter.',
  'RelationshipMetadata.cascade':
    'Accepts a string or a list of strings where the SDK writes one constant; no TS generator reads cascade.',
};

interface Shape {
  kind: 'string' | 'boolean' | 'number' | 'integer' | 'array' | 'object' | 'enum' | 'other';
  nullable: boolean;
  element?: Shape;
  constants?: string[];
  target?: ZodType;
}

interface Def {
  type: string;
  innerType?: ZodType;
  element?: ZodType;
  entries?: Record<string, string>;
  shape?: Record<string, ZodType>;
  getter?: () => ZodType;
}

const defOf = (schema: ZodType): Def => (schema as unknown as { _zod: { def: Def } })._zod.def;

/**
 * Strips the wrappers that change optionality, never the kind, and resolves a lazy schema.
 * `identity` is what a reference to the same schema yields again: the first lazy wrapper, else the
 * object itself.
 */
function unwrap(schema: ZodType): { schema: ZodType; identity: ZodType; nullable: boolean } {
  let current = schema;
  let identity: ZodType | undefined;
  let nullable = false;
  for (;;) {
    const def = defOf(current);
    if (def.type === 'nullable') nullable = true;
    if (def.type === 'optional' || def.type === 'nullable' || def.type === 'default') {
      current = def.innerType!;
    } else if (def.type === 'lazy') {
      // A lazy schema builds a new object per call, so the lazy wrapper is the stable identity.
      identity ??= current;
      current = def.getter!();
    } else {
      return { schema: current, identity: identity ?? current, nullable };
    }
  }
}

function shapeOf(schema: ZodType): Shape {
  const { schema: bare, identity, nullable } = unwrap(schema);
  const def = defOf(bare);
  switch (def.type) {
    case 'string':
    case 'boolean':
      return { kind: def.type, nullable };
    case 'number':
      return { kind: (bare as unknown as { isInt: boolean }).isInt ? 'integer' : 'number', nullable };
    case 'array':
      return { kind: 'array', nullable, element: shapeOf(def.element!) };
    case 'object':
      return { kind: 'object', nullable, target: identity };
    case 'enum':
      return { kind: 'enum', nullable, constants: Object.values(def.entries!) };
    default:
      return { kind: 'other', nullable };
  }
}

const MIRRORED_NAME = new Map<ZodType, string>(MIRRORS.map(([name, schema]) => [unwrap(schema).identity, name]));

const SDK_NAMES = (kind: string): string => kind.replace(/^(record|enum):/, '');

/** Says how the schema's shape differs from the SDK kind, or returns undefined when they agree. */
function difference(sdkKind: string, shape: Shape): string | undefined {
  const array = /^array<(.*)>$/.exec(sdkKind);
  if (array) {
    if (shape.kind !== 'array') return `the SDK declares ${sdkKind}, the schema is ${shape.kind}`;
    return difference(array[1]!, shape.element!);
  }
  if (sdkKind.startsWith('enum:')) {
    const sdk = PROJECTION.enums[SDK_NAMES(sdkKind)]!;
    if (shape.kind !== 'enum') return `the SDK declares ${sdkKind}, the schema is ${shape.kind}`;
    const missing = sdk.filter((c) => !shape.constants!.includes(c));
    const extra = shape.constants!.filter((c) => !sdk.includes(c));
    return missing.length === 0 && extra.length === 0
      ? undefined
      : `${sdkKind} constants differ: the schema lacks [${missing}] and adds [${extra}]`;
  }
  if (sdkKind.startsWith('record:')) {
    if (shape.kind !== 'object') return `the SDK declares ${sdkKind}, the schema is ${shape.kind}`;
    const mirrors = MIRRORED_NAME.get(shape.target!);
    return mirrors === SDK_NAMES(sdkKind)
      ? undefined
      : `the SDK declares ${sdkKind}, the schema is ${mirrors ? `the mirror of ${mirrors}` : 'an unmapped object'}`;
  }
  if (sdkKind === 'integer') {
    return shape.kind === 'integer' || shape.kind === 'number'
      ? undefined
      : `the SDK declares integer, the schema is ${shape.kind}`;
  }
  return shape.kind === sdkKind ? undefined : `the SDK declares ${sdkKind}, the schema is ${shape.kind}`;
}

const keysOf = (schema: ZodType): string[] => Object.keys(defOf(unwrap(schema).schema).shape!);

const found = (list: Readonly<Record<string, string>>, key: string): boolean => key in list;

describe('the Zod schemas mirror the SDK AST projection', () => {
  it('every SDK record is mirrored by a schema or listed as unmirrored with a reason', () => {
    const mirrored = new Set(MIRRORS.map(([name]) => name));
    const unlisted = Object.keys(PROJECTION.records).filter((r) => !mirrored.has(r) && !found(UNMIRRORED_RECORDS, r));
    expect(unlisted, 'SDK records with neither a mirror nor an UNMIRRORED_RECORDS reason').toEqual([]);
  });

  it('every mirrored record exists in the SDK and no unmirrored entry names a mirrored or absent record', () => {
    const mirrored = new Set(MIRRORS.map(([name]) => name));
    const absent = [...mirrored].filter((name) => !(name in PROJECTION.records));
    const stale = Object.keys(UNMIRRORED_RECORDS).filter((r) => mirrored.has(r) || !(r in PROJECTION.records));
    expect(absent, 'mirrored names the SDK does not declare').toEqual([]);
    expect(stale, 'stale UNMIRRORED_RECORDS entries').toEqual([]);
  });

  describe.each(MIRRORS)('%s', (record, schema) => {
    const sdk = PROJECTION.records[record] ?? {};
    const keys = keysOf(schema);

    it('carries every SDK component or lists it with a reason', () => {
      const missing = Object.keys(sdk).filter((c) => !keys.includes(c) && !found(NOT_MODELLED, `${record}.${c}`));
      expect(missing, `components of ${record} that the schema lacks and NOT_MODELLED does not excuse`).toEqual([]);
    });

    it('carries no key the SDK record lacks unless NOT_IN_SDK gives the reason', () => {
      const extra = keys.filter((k) => !(k in sdk) && !found(NOT_IN_SDK, `${record}.${k}`));
      expect(extra, `keys of the ${record} schema that the SDK does not declare`).toEqual([]);
    });

    it('reads every shared key as the kind the SDK declares, or lists the difference', () => {
      const shape = defOf(unwrap(schema).schema).shape!;
      const problems = keys
        .filter((k) => k in sdk)
        .flatMap((k) => {
          const found = shapeOf(shape[k]!);
          const why = difference(sdk[k]!.kind, found);
          const nullablePrimitive = sdk[k]!.primitive && found.nullable ? 'a primitive SDK component is nullable' : undefined;
          const problem = why ?? nullablePrimitive;
          return problem && !(`${record}.${k}` in KIND_DIFFERENCES) ? [`${record}.${k}: ${problem}`] : [];
        });
      expect(problems).toEqual([]);
    });
  });

  it('no NOT_MODELLED entry names a component the schema carries or the SDK lacks', () => {
    const stale = Object.keys(NOT_MODELLED).filter((entry) => {
      const [record, component] = splitEntry(entry);
      const schema = MIRRORS.find(([name]) => name === record)?.[1];
      return !schema || keysOf(schema).includes(component) || !(component in (PROJECTION.records[record] ?? {}));
    });
    expect(stale, 'stale NOT_MODELLED entries').toEqual([]);
  });

  it('no NOT_IN_SDK entry names a key the SDK declares or the schema lacks', () => {
    const stale = Object.keys(NOT_IN_SDK).filter((entry) => {
      const [record, key] = splitEntry(entry);
      const schema = MIRRORS.find(([name]) => name === record)?.[1];
      return !schema || !keysOf(schema).includes(key) || key in (PROJECTION.records[record] ?? {});
    });
    expect(stale, 'stale NOT_IN_SDK entries').toEqual([]);
  });

  it('every KIND_DIFFERENCES entry still names a key whose kinds differ', () => {
    const stale = Object.keys(KIND_DIFFERENCES).filter((entry) => {
      const [record, key] = splitEntry(entry);
      const schema = MIRRORS.find(([name]) => name === record)?.[1];
      const sdk = PROJECTION.records[record]?.[key];
      if (!schema || !sdk || !keysOf(schema).includes(key)) return true;
      const found = shapeOf(defOf(unwrap(schema).schema).shape![key]!);
      return difference(sdk.kind, found) === undefined && !(sdk.primitive && found.nullable);
    });
    expect(stale, 'stale KIND_DIFFERENCES entries').toEqual([]);
  });

  it('every reason is a sentence of substance', () => {
    const reasons = [UNMIRRORED_RECORDS, NOT_MODELLED, NOT_IN_SDK, KIND_DIFFERENCES].flatMap((list) =>
      Object.entries(list).filter(([, reason]) => reason.trim().length < 20).map(([key]) => key),
    );
    expect(reasons, 'entries whose reason is missing or too short to be one').toEqual([]);
  });
});

function splitEntry(entry: string): [string, string] {
  const at = entry.lastIndexOf('.');
  return [entry.slice(0, at), entry.slice(at + 1)];
}
