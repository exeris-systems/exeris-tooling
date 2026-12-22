---
title: "0.12.0 migration step: exeris-app-parent writes a launchable jar"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### `exeris-app-parent` writes a launchable jar

An application on `exeris-app-parent` writes two things at `package`, and `exeris:verify-runtime`
gains one check.

- **`target/lib/`** holds the application's runtime dependencies, one jar each, written by
  `maven-dependency-plugin:copy-dependencies` (runtime scope, `pom`-type artefacts excluded, so the
  starter leaves no file). `-Dmdep.skip=true` leaves the directory unwritten. It costs build time and
  disk for an application that is never started from `target/`.
- **`target/<finalName>.jar`** carries three more manifest attributes, from `maven-jar-plugin`:
  `Class-Path` (every jar in `lib/`, with the prefix `lib/` and a SNAPSHOT named by its base
  version), `Enable-Native-Access: ALL-UNNAMED`, and, when `exeris.mainClass` is set, `Main-Class`.

`exeris.mainClass` is a property the parent declares empty. An empty value writes no `Main-Class`,
so an application that sets nothing gets the jar it got before, plus `Class-Path` and the grant. Set
it to the generated entry point, `<base package>.Application`, and `java -jar target/<finalName>.jar`
starts the application from any directory, configured through `-Dexeris.<key>` or `EXERIS_<KEY>`.
The kernel's `eu.exeris` jars are not preview-compiled, so no JVM flag is needed; an application on
the `eu.exeris.preview` line adds `--enable-preview` itself.

```xml
<properties>
    <exeris.mainClass>com.example.orders.Application</exeris.mainClass>
</properties>
```

`exeris:verify-runtime` fails the build with `EXT-PLUG-2303` when `exeris.mainClass` names a class
the build did not compile. `-Dexeris.verifyRuntime.skip=true` reports it as a warning and does not
fail the build.

The parent's `pluginManagement` pins `maven-jar-plugin` 3.5.1 and `maven-dependency-plugin` 3.11.0,
and so does its build block, which neither plugin had before. An application that declares
either plugin with its own version in its own `<build><plugins>` keeps that version. A version set
only in the application's `<pluginManagement>` is replaced by the parent's, because the parent's
build block spells its version; an application that declares neither takes these.

An application with its own `maven-jar-plugin` `<archive>` configuration sees Maven's merge of it
with the parent's, element by element: a value the application sets, such as its own `<mainClass>`
or `<addClasspath>`, wins; a value it leaves unset, such as `<classpathPrefix>` or the
`Enable-Native-Access` entry, is inherited; and its own `<manifestEntries>` are added to the
parent's. Mark an element `combine.self="override"` to replace the parent's block instead.

An application that copied the build block (route 2 of the README) adds the two plugin entries and
`<exeris.mainClass/>` to its own POM. The README's quick start carries the current block.
