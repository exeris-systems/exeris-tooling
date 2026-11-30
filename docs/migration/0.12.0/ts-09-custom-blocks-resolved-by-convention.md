---
title: "0.12.0 migration step: `exeris-codegen-ts`: a CUSTOM block's component is found by its selector, and `customBlocks` is an override"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: a CUSTOM block's component is found by its selector, and `customBlocks` is an override

No action is needed: a configuration whose `customBlocks` names every `customType` its views use generates the same output and reads no directory. What is new is that the map no longer has to list them.

For a CUSTOM block with `customType` `StatTile` and no `customBlocks` entry, the CLI reads `customBlocksDir`, which defaults to `src/app/blocks` under the app root (`outputPath` with `scaffold: true`, the working directory with `scaffold: false`). The component is the one `*.ts` file directly in that directory, not `*.spec.ts`, that declares `selector: 'stat-tile'`, the element the page emits. Its class is the first `export class` after the literal. This file:

```ts
@Component({
  selector: 'stat-tile',
  template: `<p>{{ props().label }}</p>`,
})
export class StatTileComponent {
  readonly props = input<{ label?: string }>({});
}
```

at `src/app/blocks/stat-tile.component.ts` gives the page `src/app/pages/home.component.ts` the import it had from the map entry `{ "import": "../blocks/stat-tile.component", "symbol": "StatTileComponent" }`:

```ts
import { StatTileComponent } from '../blocks/stat-tile.component';
```

`exeris-gen init` writes `"customBlocksDir": "src/app/blocks"` in both presets. The key is relative to the app root, so what it resolves to depends on the scaffold:

| Preset | `outputPath` | `scaffold` | Block directory read | Pages written to |
|---|---|---|---|---|
| default | `src/app/generated` | `true` | `<project>/src/app/generated/src/app/blocks` | `<project>/src/app/generated/src/app/pages` |
| `--views-only` | `src/app/generated` | `false` | `<project>/src/app/blocks` | `<project>/src/app/generated/pages` |

With the scaffold on, put the components under the output directory's own `src/app/blocks`, or set `customBlocksDir` to the path under the output directory where they live. A symbolic link in the directory counts when it resolves to a regular file inside the app root; any other link is ignored. A `selector` literal inside a comment or inside another string is not a match.

An entry in `customBlocks` still wins, and its `customType` is not looked up; keep one when the file's selector is not the kebab-cased `customType`, or the file is outside `customBlocksDir`.

A `customType` that has no entry and no matching file still fails generation, and the message names the directory read:

```text
CUSTOM block customType 'StatTile' has no customBlocks entry, and no *.ts file directly in /work/app/src/app/blocks/ declares the selector 'stat-tile' (the directory has no component files or does not exist); add the component there, or set customBlocksDir, or add a customBlocks entry
```

Two files declaring the selector fail with `matches 2 files in …: a.ts, b.ts`. A run in a directory that has no block directory, a preview in a scratch directory for one, fails on every CUSTOM block without an entry.

The lookup does not apply to a run that calls `buildGeneratedFiles` itself: it reads no file, and takes the map in `config.customBlocks`. `resolveCustomBlocks` in `custom-blocks.ts` is the function the CLI calls to build it. `customBlocksDir` must stay inside the app root; an absolute path, a `..` that leaves it and a symbolic link that resolves outside are refused. Nothing is written into the directory.
