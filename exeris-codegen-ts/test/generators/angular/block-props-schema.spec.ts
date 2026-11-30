/**
 * The Zod schemas of the typed block props and the published schemas/block-props.schema.json derived
 * from them (ADR-111 obligations 11 and 13).
 */

import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import {
  BLOCK_PROPS_SCHEMAS,
  blockPropsJsonSchema,
  blockPropsJsonSchemaText,
} from '../../../src/generators/angular/block-props-schema.js';
import { BLOCK_PROPS_SCHEMA_URL } from '../../../src/generators/angular/view-blocks.js';

type Block = keyof typeof BLOCK_PROPS_SCHEMAS;
type Definition = { additionalProperties?: unknown; dependentRequired?: unknown; pattern?: string; allOf?: unknown };

const published = JSON.parse(readFileSync(BLOCK_PROPS_SCHEMA_URL, 'utf8')) as { $defs: Record<string, Definition> };

describe('block-props.schema.json', () => {
  it('is the text the Zod schemas produce', () => {
    expect(readFileSync(BLOCK_PROPS_SCHEMA_URL, 'utf8')).toBe(blockPropsJsonSchemaText());
  });

  it('has the same bytes twice', () => {
    expect(blockPropsJsonSchemaText()).toBe(blockPropsJsonSchemaText());
  });

  it('defines Link, Image, Url and each typed block', () => {
    expect(Object.keys(published.$defs)).toEqual(['Link', 'Image', 'Url', 'HERO', 'CARD', 'IMAGE', 'RICH_TEXT', 'NAV']);
  });

  it('closes every flat definition with additionalProperties false and composes nothing', () => {
    const text = JSON.stringify(blockPropsJsonSchema());
    expect(text).not.toMatch(/unevaluatedProperties|allOf|anyOf|oneOf/);
    for (const name of ['Link', 'Image', 'HERO', 'CARD', 'IMAGE', 'RICH_TEXT', 'NAV']) {
      expect(published.$defs[name].additionalProperties).toBe(false);
    }
  });

  it('states width and height both or neither as dependentRequired on Image and IMAGE', () => {
    const both = { width: ['height'], height: ['width'] };
    expect(published.$defs.Image.dependentRequired).toEqual(both);
    expect(published.$defs.IMAGE.dependentRequired).toEqual(both);
  });

  it('states the url rule as a pattern on Url', () => {
    expect(published.$defs.Url.pattern).toBe('^(\\/(?!\\/)|#|https?:|mailto:|tel:)[^\\\\\\u0000-\\u001f]*$');
  });
});

describe('the Zod validators', () => {
  const image = { src: '/a.png', alt: 'a' };
  const link = { label: 'L', href: '/l' };
  const cases: Array<[Block, unknown, boolean]> = [
    ['HERO', { title: 'T' }, true],
    ['HERO', { title: 'T', eyebrow: 'e', lede: 'l', image, links: [link, { ...link, variant: 'primary' }] }, true],
    ['HERO', {}, false],
    ['HERO', { title: 1 }, false],
    ['HERO', { title: 'T', colour: 'red' }, false],
    ['HERO', { title: 'T', image: { ...image, extra: 1 } }, false],
    ['HERO', { title: 'T', links: [{ ...link, variant: 'big' }] }, false],
    ['CARD', {}, true],
    ['CARD', { title: 'T', body: 'b', eyebrow: 'e', href: 'https://example.org', image }, true],
    ['CARD', { href: 'javascript:alert(1)' }, false],
    ['IMAGE', image, true],
    ['IMAGE', { ...image, caption: 'c', loading: 'lazy', width: 10, height: 20 }, true],
    ['IMAGE', { ...image, loading: 'sometimes' }, false],
    ['IMAGE', { ...image, width: 10 }, false],
    ['IMAGE', { ...image, height: 10 }, false],
    ['IMAGE', { ...image, width: 1.5, height: 2 }, false],
    ['IMAGE', { alt: 'a' }, false],
    ['RICH_TEXT', { markdown: '## a' }, true],
    ['RICH_TEXT', { markdown: 1 }, false],
    ['RICH_TEXT', { markdown: 'a', html: 'b' }, false],
    ['NAV', { links: [] }, true],
    ['NAV', { label: 'Main', links: [link] }, true],
    ['NAV', { label: 'Main' }, false],
    ['NAV', { links: [{ label: 'a' }] }, false],
    ['NAV', { links: [{ label: 'a', href: '/a', extra: 1 }] }, false],
  ];

  it.each(cases)('%s %j is accepted: %s', (block, props, accepted) => {
    expect(BLOCK_PROPS_SCHEMAS[block].safeParse(props).success).toBe(accepted);
  });

  const urls: Array<[string, boolean]> = [
    ['/', true],
    ['/a/b?x=1', true],
    ['#top', true],
    ['http://example.org', true],
    ['https://example.org', true],
    ['mailto:a@example.org', true],
    ['tel:+48123', true],
    ['//evil.example', false],
    ['/\\evil.example', false],
    ['/a\tb', false],
    ['/a\nb', false],
    ['javascript:alert(1)', false],
    ['data:text/html,x', false],
    ['a.png', false],
    ['', false],
  ];

  it.each(urls)('the url %j is accepted: %s', (url, accepted) => {
    expect(BLOCK_PROPS_SCHEMAS.CARD.safeParse({ href: url }).success).toBe(accepted);
    expect(new RegExp(published.$defs.Url.pattern as string).test(url)).toBe(accepted);
  });
});
