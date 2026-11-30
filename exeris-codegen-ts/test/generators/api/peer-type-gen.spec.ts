/**
 * Coverage for src/generators/api/peer-type-gen.ts — peer DTOs (T42, ADR-048).
 *
 * The compile-level guarantees live in `scripts/verify-generated-frontend.mjs`
 * (`two-peers-same-entity`) and in the CI `ng build`; a unit test asserting on emitted
 * strings cannot prove that an emitted app compiles — T40 is this repository's record of
 * exactly that. What is asserted here is the shape those gates depend on: one tree per
 * peer, its own enum module, its own barrel, and no edge to the app's own types.
 */

import { describe, expect, it } from 'vitest';
import { generatePeerTypes, peerRoot, servedEntities } from '../../../src/generators/api/peer-type-gen.js';
import { DEFAULT_CONFIG } from '../../../src/config.js';
import type { PeerContract } from '../../../src/peers/peer-contract.js';
import { parseOffered } from '../../support/offered.js';

const order = parseOffered({
  packageName: 'com.billing',
  entityName: 'Order',
  displayName: 'Billing Order',
  fields: [
    { name: 'id', type: 'java.util.UUID' },
    { name: 'invoiceNo', type: 'String', required: true, description: 'Human-readable number' },
    { name: 'status', type: 'com.billing.OrderStatus', enumType: 'com.billing.OrderStatus' },
    { name: 'version', type: 'java.lang.Long' },
  ],
});

const billing: PeerContract = {
  name: 'billing',
  domains: [order],
  enums: [{
    name: 'OrderStatus',
    qualifiedName: 'com.billing.OrderStatus',
    packageName: 'com.billing',
    values: [{ name: 'DRAFT', displayName: 'Draft', ordinal: 0 }],
  }],
};

const byPath = (files: { path: string; content: string }[], suffix: string) =>
  files.find((f) => f.path.endsWith(suffix))?.content ?? '';

describe('generatePeerTypes', () => {
  it('roots every file under the peer name', () => {
    const files = generatePeerTypes(billing, DEFAULT_CONFIG);
    expect(files.length).toBeGreaterThan(0);
    for (const f of files) expect(f.path.startsWith('peers/billing/')).toBe(true);
  });

  it('emits the entity interface, its Create shape and its Update alias', () => {
    const types = byPath(generatePeerTypes(billing, DEFAULT_CONFIG), 'types/order.types.ts');
    expect(types).toContain('export interface Order {');
    expect(types).toContain('export interface OrderCreate {');
    expect(types).toContain("export type OrderUpdate = Omit<Order, 'id'>;");
  });

  // Filter and ListResponse describe THIS app's list/query surface, which the peer client does
  // not offer.
  it('emits no Filter or ListResponse shape', () => {
    const types = byPath(generatePeerTypes(billing, DEFAULT_CONFIG), 'types/order.types.ts');
    expect(types).not.toContain('OrderFilter');
    expect(types).not.toContain('OrderListResponse');
  });

  it('drops the key from the Create shape, keeping it on the entity, and keeps a declared version in it', () => {
    const types = byPath(generatePeerTypes(billing, DEFAULT_CONFIG), 'types/order.types.ts');
    const create = types.slice(types.indexOf('export interface OrderCreate'));
    expect(types).toContain('  id?: string;');
    expect(create).not.toContain('id?:');
    expect(create).toContain('version?: number | null;');
    expect(create).toContain('invoiceNo: string;');
  });

  // A peer is a generated app too: its server owns the owner exactly as ours does, so the
  // peer's Create shape and create schema omit it, like the local DTO.
  it('omits a tenant-partitioned peer\'s owner from the Create shape and create schema', () => {
    const fleet = parseOffered({
      packageName: 'com.billing',
      entityName: 'Fleet',
      dataScope: 'TENANT',
      fields: [
        { name: 'id', type: 'java.util.UUID' },
        { name: 'tenantId', type: 'java.util.UUID' },
      ],
    });
    const files = generatePeerTypes({ ...billing, domains: [fleet] }, { ...DEFAULT_CONFIG, generateZod: true });
    const types = byPath(files, 'types/fleet.types.ts');
    const schema = byPath(files, 'schemas/fleet.schema.ts');
    const createStart = types.indexOf('export interface FleetCreate');
    const create = types.slice(createStart, types.indexOf('}', createStart));
    expect(create).not.toContain('tenantId');
    expect(types).toContain("export type FleetUpdate = Omit<Fleet, 'id' | 'tenantId'>;");
    expect(types).not.toContain('@deprecated');
    expect(types.slice(0, types.indexOf('export interface FleetCreate'))).toContain('tenantId?: string;');
    expect(schema.slice(schema.indexOf('FleetCreateSchema'))).toContain('  tenantId: true,');
  });

  // A GLOBAL entity has no owner, so a tenantId field is an ordinary field whether or not a
  // systemFields block names it.
  it('keeps the tenantId of a GLOBAL peer entity in the create, named by its block or not', () => {
    const fleet = parseOffered({
      packageName: 'com.billing',
      entityName: 'Fleet',
      dataScope: 'GLOBAL',
      systemFields: { primaryKeyField: 'id', tenantIdField: 'tenantId' },
      fields: [
        { name: 'id', type: 'java.util.UUID' },
        { name: 'tenantId', type: 'java.util.UUID' },
      ],
    });
    for (const entity of [fleet, parseOffered({ ...fleet, systemFields: undefined })]) {
      const files = generatePeerTypes({ ...billing, domains: [entity] }, { ...DEFAULT_CONFIG, generateZod: true });
      const types = byPath(files, 'types/fleet.types.ts');
      const schema = byPath(files, 'schemas/fleet.schema.ts');
      expect(types.slice(types.indexOf('export interface FleetCreate'))).toContain('tenantId?: string;');
      expect(schema.slice(schema.indexOf('FleetCreateSchema'), schema.indexOf('FleetUpdateSchema'))).not.toContain('tenantId: true');
    }
  });

  it('carries the peer name and the field description into the emitted text', () => {
    const types = byPath(generatePeerTypes(billing, DEFAULT_CONFIG), 'types/order.types.ts');
    expect(types).toContain("Peer contract: 'billing'");
    expect(types).toContain('// Human-readable number');
    expect(types).toContain('Billing Order — peer DTO');
  });

  it('gives the peer its own enum module and imports the enum from it', () => {
    const files = generatePeerTypes(billing, DEFAULT_CONFIG);
    expect(byPath(files, 'peers/billing/types/enums.ts')).toContain('export const OrderStatus = {');
    expect(byPath(files, 'types/order.types.ts')).toContain("import { OrderStatus } from './enums';");
  });

  it('emits a valid empty enum module for a peer with no enums, so its barrel resolves', () => {
    const files = generatePeerTypes({ name: 'shipping', domains: [order], enums: [] }, DEFAULT_CONFIG);
    expect(byPath(files, 'types/enums.ts')).toContain('export {};');
    expect(byPath(files, 'peers/shipping/index.ts')).toContain("export * from './types/enums';");
  });

  it('emits Zod schemas that read the peer\'s own enum module', () => {
    const schema = byPath(generatePeerTypes(billing, DEFAULT_CONFIG), 'schemas/order.schema.ts');
    expect(schema).toContain("import { OrderStatusSchema } from '../types/enums';");
    expect(schema).toContain('export const OrderSchema = z.object({');
    expect(schema).toContain('export const OrderCreateSchema = OrderSchema.omit({');
    expect(schema).toContain('  id: true,');
    expect(schema).toContain('export const OrderUpdateSchema = OrderSchema.omit({ id: true });');
  });

  it('omits schemas and their barrel lines under --no-zod', () => {
    const files = generatePeerTypes(billing, { ...DEFAULT_CONFIG, generateZod: false });
    expect(files.some((f) => f.path.includes('/schemas/'))).toBe(false);
    expect(byPath(files, 'peers/billing/index.ts')).not.toContain('schema');
  });

  it('barrels only its own files — every specifier is peer-relative', () => {
    const barrel = byPath(generatePeerTypes(billing, DEFAULT_CONFIG), 'peers/billing/index.ts');
    const specifiers = [...barrel.matchAll(/from '([^']+)'/g)].map((m) => m[1]);
    expect(specifiers.length).toBeGreaterThan(0);
    for (const spec of specifiers) expect(spec.startsWith('./')).toBe(true);
  });

  it('renames an entity that collides with what an emitted module already binds (T40)', () => {
    const peer: PeerContract = {
      name: 'shipping',
      domains: [parseOffered({ packageName: 'com.shipping', entityName: 'Component', fields: [{ name: 'id', type: 'java.util.UUID' }] })],
      enums: [],
    };
    const types = byPath(generatePeerTypes(peer, DEFAULT_CONFIG), 'types/component.types.ts');
    expect(types).toContain('export interface ComponentModel {');
    expect(types).not.toContain('export interface Component {');
  });

  it('is deterministic — same contract in, byte-identical output', () => {
    expect(generatePeerTypes(billing, DEFAULT_CONFIG)).toEqual(generatePeerTypes(billing, DEFAULT_CONFIG));
  });
});

describe('peerRoot', () => {
  it('is POSIX-separated so emitted paths do not depend on the generating OS', () => {
    expect(peerRoot('billing')).toBe('peers/billing');
  });
});

describe('generatePeerTypes — versioned peer entity', () => {
  const versioned: PeerContract = { ...billing, domains: [parseOffered({ ...order, versioned: true })] };

  it('the peer Update type and schema carry the version, as the local emitter does', () => {
    const files = generatePeerTypes(versioned, { ...DEFAULT_CONFIG, generateZod: true });
    expect(byPath(files, 'types/order.types.ts'))
      .toContain("export type OrderUpdate = Omit<Order, 'id'> & { version: number | null };");
    expect(byPath(files, 'schemas/order.schema.ts'))
      .toContain('export const OrderUpdateSchema = OrderSchema.omit({ id: true }).extend({ version: z.number().nullable() });');
  });
});

describe('generatePeerTypes — the peer client', () => {
  const hidden = parseOffered({
    packageName: 'com.billing',
    entityName: 'Audit',
    restApi: false,
    fields: [{ name: 'id', type: 'java.util.UUID' }],
  });
  const mixed: PeerContract = { ...billing, domains: [order, hidden] };
  const paths = (files: { path: string }[]) => files.map((f) => f.path);

  it('emits one client per entity that serves an HTTP API, with the page module they share', () => {
    const files = generatePeerTypes(mixed, DEFAULT_CONFIG);
    expect(paths(files)).toContain('peers/billing/client/order.client.ts');
    expect(paths(files)).toContain('peers/billing/client/page.ts');
    expect(paths(files)).not.toContain('peers/billing/client/audit.client.ts');
  });

  it('keeps the types of an entity with restApi = false', () => {
    const files = generatePeerTypes(mixed, DEFAULT_CONFIG);
    expect(paths(files)).toContain('peers/billing/types/audit.types.ts');
    expect(servedEntities(mixed).map((d) => d.entityName)).toEqual(['Order']);
  });

  it('takes the origin, requests the local service path and sends the verbs the local service sends', () => {
    const client = byPath(generatePeerTypes(mixed, DEFAULT_CONFIG), 'client/order.client.ts');
    expect(client).toContain('export class OrderClient {');
    expect(client).toContain('constructor(http: HttpClient, origin: string) {');
    expect(client).toContain("origin.replace(/\\/+$/, '')}/orders`");
    expect(client).toContain('this.http.get<PeerPage<Order>>(this.baseUrl, { params })');
    expect(client).toContain('this.http.get<Order>(`${this.baseUrl}/${id}`)');
    expect(client).toContain('this.http.post<Order>(this.baseUrl, data)');
    expect(client).toContain('this.http.put<Order>(`${this.baseUrl}/${id}`, data)');
    expect(client).toContain('this.http.delete<void>(`${this.baseUrl}/${id}`)');
  });

  it('defines no resolver', () => {
    const client = byPath(generatePeerTypes(mixed, DEFAULT_CONFIG), 'client/order.client.ts');
    expect(client).not.toMatch(/resolver/i);
  });

  it('exports the clients from the peer barrel and nowhere else', () => {
    const files = generatePeerTypes(mixed, DEFAULT_CONFIG);
    const barrel = byPath(files, 'peers/billing/index.ts');
    expect(barrel).toContain("export * from './client/page';");
    expect(barrel).toContain("export * from './client/order.client';");
    expect(barrel).not.toContain('audit.client');
    for (const file of files.filter((f) => !f.path.endsWith('index.ts'))) {
      expect(file.content).not.toContain('.client');
    }
  });

  it('writes no client when the consumer is not an Angular app, or services are off', () => {
    expect(paths(generatePeerTypes(mixed, DEFAULT_CONFIG, { client: false })).some((p) => p.includes('/client/'))).toBe(false);
    expect(paths(generatePeerTypes(mixed, { ...DEFAULT_CONFIG, generateServices: false })).some((p) => p.includes('/client/'))).toBe(false);
    expect(byPath(generatePeerTypes(mixed, { ...DEFAULT_CONFIG, generateServices: false }), 'peers/billing/index.ts'))
      .not.toContain('client');
  });

  it('writes no client for a peer none of whose entities serves an HTTP API', () => {
    const files = generatePeerTypes({ ...billing, domains: [hidden] }, DEFAULT_CONFIG);
    expect(paths(files).some((p) => p.includes('/client/'))).toBe(false);
  });

  it('reads an absent restApi as true', () => {
    expect(parseOffered({ packageName: 'com.billing', entityName: 'Plain', fields: [] }).restApi).toBe(true);
  });

  it('is deterministic — same contract in, byte-identical output', () => {
    expect(generatePeerTypes(mixed, DEFAULT_CONFIG)).toEqual(generatePeerTypes(mixed, DEFAULT_CONFIG));
  });
});
