/**
 * A reader for the entries of a ZIP archive held in memory, using only `node:zlib`.
 *
 * The central directory is parsed, STORED and DEFLATE entries are read, and nothing is written
 * to disk: an entry is a name and a buffer, never a path. It reads what a contract jar is —
 * a small archive of metadata — and refuses what it does not read (ZIP64, encryption, other
 * compression methods) instead of guessing.
 */

import { inflateRawSync } from 'node:zlib';

const END_OF_CENTRAL_DIRECTORY = 0x06054b50;
const CENTRAL_FILE_HEADER = 0x02014b50;
const LOCAL_FILE_HEADER = 0x04034b50;
const END_RECORD_BYTES = 22;
const MAX_COMMENT_BYTES = 0xffff;

const METHOD_STORED = 0;
const METHOD_DEFLATED = 8;

/** Raised for an archive that is malformed, unsupported, or larger than the caller allows. */
export class ZipFormatError extends Error {
  constructor(message: string) {
    super(message);
    this.name = 'ZipFormatError';
  }
}

interface CentralEntry {
  name: string;
  method: number;
  crc: number;
  compressedSize: number;
  size: number;
  localOffset: number;
}

/**
 * The entry names of the archive, in central-directory order, with directory entries (a name
 * ending in `/`) left out.
 */
export function listZipEntries(zip: Buffer): string[] {
  return centralDirectory(zip)
    .filter((entry) => !entry.name.endsWith('/'))
    .map((entry) => entry.name);
}

/**
 * The bytes of one entry, inflated and checked against the size and CRC-32 the archive records.
 *
 * @param maxBytes - the most one entry may inflate to; a larger one is refused before it is held.
 */
export function readZipEntry(zip: Buffer, name: string, maxBytes: number): Buffer {
  const entry = centralDirectory(zip).find((e) => e.name === name);
  if (entry === undefined) {
    throw new ZipFormatError(`no entry ${name}`);
  }
  return extract(zip, entry, maxBytes);
}

function centralDirectory(zip: Buffer): CentralEntry[] {
  const end = findEndRecord(zip);
  const count = zip.readUInt16LE(end + 10);
  const size = zip.readUInt32LE(end + 12);
  const offset = zip.readUInt32LE(end + 16);
  if (count === 0xffff || size === 0xffffffff || offset === 0xffffffff) {
    throw new ZipFormatError('ZIP64 archives are not read');
  }
  if (offset + size > end) {
    throw new ZipFormatError('the central directory lies outside the archive');
  }

  const entries: CentralEntry[] = [];
  let at = offset;
  for (let i = 0; i < count; i++) {
    if (at + 46 > end || zip.readUInt32LE(at) !== CENTRAL_FILE_HEADER) {
      throw new ZipFormatError(`central directory entry ${i} is malformed`);
    }
    const flags = zip.readUInt16LE(at + 8);
    if ((flags & 0x1) !== 0) {
      throw new ZipFormatError('encrypted entries are not read');
    }
    const nameLength = zip.readUInt16LE(at + 28);
    const extraLength = zip.readUInt16LE(at + 30);
    const commentLength = zip.readUInt16LE(at + 32);
    const next = at + 46 + nameLength + extraLength + commentLength;
    if (next > end) {
      throw new ZipFormatError(`central directory entry ${i} runs past the directory`);
    }
    const compressedSize = zip.readUInt32LE(at + 20);
    const sizeField = zip.readUInt32LE(at + 24);
    const localOffset = zip.readUInt32LE(at + 42);
    if (compressedSize === 0xffffffff || sizeField === 0xffffffff || localOffset === 0xffffffff) {
      throw new ZipFormatError('ZIP64 entries are not read');
    }
    entries.push({
      name: zip.toString((flags & 0x800) !== 0 ? 'utf8' : 'latin1', at + 46, at + 46 + nameLength),
      method: zip.readUInt16LE(at + 10),
      crc: zip.readUInt32LE(at + 16),
      compressedSize,
      size: sizeField,
      localOffset,
    });
    at = next;
  }
  return entries;
}

function findEndRecord(zip: Buffer): number {
  const lowest = Math.max(0, zip.length - END_RECORD_BYTES - MAX_COMMENT_BYTES);
  for (let at = zip.length - END_RECORD_BYTES; at >= lowest; at--) {
    if (zip.readUInt32LE(at) === END_OF_CENTRAL_DIRECTORY) {
      return at;
    }
  }
  throw new ZipFormatError('not a ZIP archive: no end-of-central-directory record');
}

function extract(zip: Buffer, entry: CentralEntry, maxBytes: number): Buffer {
  if (entry.size > maxBytes) {
    throw new ZipFormatError(`${entry.name} is ${entry.size} bytes, over the limit of ${maxBytes}`);
  }
  const at = entry.localOffset;
  if (at + 30 > zip.length || zip.readUInt32LE(at) !== LOCAL_FILE_HEADER) {
    throw new ZipFormatError(`the local header of ${entry.name} is malformed`);
  }
  const start = at + 30 + zip.readUInt16LE(at + 26) + zip.readUInt16LE(at + 28);
  const stop = start + entry.compressedSize;
  if (stop > zip.length) {
    throw new ZipFormatError(`the data of ${entry.name} runs past the end of the archive`);
  }
  const raw = zip.subarray(start, stop);

  let data: Buffer;
  if (entry.method === METHOD_STORED) {
    data = Buffer.from(raw);
  } else if (entry.method === METHOD_DEFLATED) {
    try {
      data = inflateRawSync(raw, { maxOutputLength: Math.max(1, maxBytes) });
    } catch (error) {
      throw new ZipFormatError(
        `${entry.name} does not inflate: ${error instanceof Error ? error.message : String(error)}`,
      );
    }
  } else {
    throw new ZipFormatError(`${entry.name} uses compression method ${entry.method}, which is not read`);
  }

  if (data.length !== entry.size) {
    throw new ZipFormatError(`${entry.name} is ${data.length} bytes, the archive records ${entry.size}`);
  }
  if (crc32(data) !== entry.crc) {
    throw new ZipFormatError(`${entry.name} fails its CRC-32 check`);
  }
  return data;
}

const CRC_TABLE = ((): Uint32Array => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function crc32(data: Buffer): number {
  let crc = 0xffffffff;
  for (const byte of data) {
    crc = CRC_TABLE[(crc ^ byte) & 0xff]! ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
}
