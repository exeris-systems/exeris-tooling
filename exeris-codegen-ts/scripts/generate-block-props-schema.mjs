#!/usr/bin/env node
/**
 * Writes schemas/block-props.schema.json from the Zod schemas in
 * src/generators/angular/block-props-schema.ts. Run after `npm run build`; `npm run generate:schema`
 * does both.
 */
import { writeFileSync } from 'node:fs';
import { blockPropsJsonSchemaText } from '../dist/generators/angular/block-props-schema.js';

const target = new URL('../schemas/block-props.schema.json', import.meta.url);
writeFileSync(target, blockPropsJsonSchemaText());
console.log(`wrote ${target.pathname}`);
