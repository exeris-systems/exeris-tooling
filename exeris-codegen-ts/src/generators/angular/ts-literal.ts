/**
 * Escaping helper shared by the Angular emitters.
 *
 * Strong-default #2 (shared scaffold, not copy-paste) applies to the TS side.
 */

/**
 * A TS single-quoted string literal body. The input is metadata — entity, event, step and app
 * names authored by a downstream consumer — so a quote or a backslash in it must not be able to
 * close or escape the literal the emitter is building.
 *
 * Newlines collapse to a space: a raw newline inside a single-quoted TS literal is a syntax
 * error, and every current caller emits a one-line label.
 */
export function tsSingleQuoted(s: string): string {
  return s.replace(/\\/g, '\\\\').replace(/'/g, "\\'").replace(/\r?\n/g, ' ');
}

/**
 * Author text as one line of a TSDoc comment. Whitespace collapses to single spaces, so no line of
 * it can begin a block tag. A backslash, `@`, braces and angle brackets take TSDoc's backslash
 * escape, so the text opens no tag and no markup, and a comment terminator is split.
 */
export function tsDocText(text: string): string {
  return text
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/\*\//g, '* /')
    .replace(/[\\@{}<>]/g, (c) => `\\${c}`);
}

/**
 * Text placed between tags of a component template that is itself a TypeScript template literal:
 * the characters that would close the literal, open an interpolation or a tag are dropped.
 */
export function tsTemplateText(text: string): string {
  return text.replace(/[`$\\{}<>]/g, '');
}

/** Text placed in a double-quoted attribute of the emitted template: template text with its quotes encoded. */
export function attributeText(text: string): string {
  return tsTemplateText(text).replace(/"/g, '&quot;');
}

/** A declared name as one segment of a `data-testid`: anything but letters, digits, `_` and `-` becomes `-`. */
export function testIdSegment(name: string): string {
  return name.replace(/[^A-Za-z0-9_-]/g, '-');
}
