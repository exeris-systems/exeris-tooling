/**
 * Finding and parsing the processor's `exeris-metadata/*.json` corpus.
 *
 * The metadata loader handles both local and peer metadata (ADR-048 §1): a published
 * contract artifact and the degenerate same-build case. The same directory shape is
 * read by the same loader function.
 */

import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { basename, join } from 'node:path';
import {
  parseDomainMetadata,
  parseExerisMetadata,
  parseViewJson,
  type DomainMetadata,
  type ViewMetadata,
} from './domain-model.js';
import { refuseScheduledSagas } from './saga-trigger.js';
import type { EnumMetadataForGen } from '../generators/api/enum-module-gen.js';

/** The three parallel JSON families the processor writes into one directory. */
export interface MetadataFamilies {
  domains: DomainMetadata[];
  enums: EnumMetadataForGen[];
  views: ViewMetadata[];
}

/** Called once per file as it is read, for the CLI's `--verbose` chatter. */
export type OnMetadataFile = (family: 'domain' | 'enum' | 'view', file: string) => void;

/**
 * Every `*.json` under `inputPath`, recursively. A file path is returned as-is when it
 * is itself a `.json`; a non-JSON file and a missing path both yield none.
 *
 * Sorted by path, comparing UTF-16 code units, so the order is the same on every filesystem
 * and locale. In one directory that is file-name order: for the processor's `<Entity>.json`
 * files of one package, the order the Java pipeline loads the same entities in.
 */
export function findMetadataFiles(inputPath: string): string[] {
  if (!existsSync(inputPath)) {
    return [];
  }

  const files: string[] = [];

  const stat = statSync(inputPath);
  if (stat.isFile()) {
    return inputPath.endsWith('.json') ? [inputPath] : [];
  }

  for (const entry of readdirSync(inputPath, { withFileTypes: true })) {
    const fullPath = join(inputPath, entry.name);
    if (entry.isFile() && entry.name.endsWith('.json')) {
      files.push(fullPath);
    } else if (entry.isDirectory()) {
      files.push(...findMetadataFiles(fullPath));
    }
  }

  // Array.prototype.sort without a comparator compares UTF-16 code units, not the locale.
  return files.sort();
}

/**
 * Splits the corpus by basename prefix and parses each family: `enum_*` are enum
 * modules, `view_*` the presentation IR (RFC-2026-06-28), and everything else a domain —
 * either a single entity (`entityName`) or a multi-domain wrapper (`domains: []`). A JSON
 * file that is neither is ignored, which is what lets a directory hold a peer's
 * `cap-manifest.json` next to its entities.
 */
export function loadMetadataFamilies(files: string[], onFile?: OnMetadataFile): MetadataFamilies {
  const out: MetadataFamilies = { domains: [], enums: [], views: [] };
  for (const file of files) {
    collectMetadataFile(basename(file), readFileSync(file, 'utf-8'), out, (family) =>
      onFile?.(family, file),
    );
  }
  return out;
}

/**
 * The same split as {@link loadMetadataFamilies} over files already held in memory — a peer's
 * contract read out of a jar, where there is no path to read from. `name` is the file name inside
 * its directory.
 */
export function loadMetadataFamiliesFromContents(
  files: ReadonlyArray<{ name: string; content: string }>,
): MetadataFamilies {
  const out: MetadataFamilies = { domains: [], enums: [], views: [] };
  for (const file of files) {
    collectMetadataFile(file.name, file.content, out);
  }
  return out;
}

function collectMetadataFile(
  name: string,
  content: string,
  out: MetadataFamilies,
  onFamily?: (family: 'domain' | 'enum' | 'view') => void,
): void {
  if (name.startsWith('enum_')) {
    onFamily?.('enum');
    out.enums.push(JSON.parse(content) as EnumMetadataForGen);
    return;
  }
  if (name.startsWith('view_')) {
    onFamily?.('view');
    out.views.push(parseViewJson(JSON.parse(content)));
    return;
  }

  onFamily?.('domain');
  const json = JSON.parse(content) as unknown;
  if (typeof json === 'object' && json !== null) {
    const obj = json as Record<string, unknown>;
    if (Array.isArray(obj.domains)) {
      const parsed = parseExerisMetadata(json).domains;
      refuseScheduledSagas(parsed);
      out.domains.push(...parsed);
    } else if (typeof obj.entityName === 'string') {
      const parsed = parseDomainMetadata(json);
      refuseScheduledSagas([parsed]);
      out.domains.push(parsed);
    }
  }
}
