---
title: "0.12.0 migration step: the versions an application inherits move"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-22
---

### The versions an application inherits move

Three sets of versions an application gets from exeris-tooling change.

- **`exeris-app-parent` pins newer Maven plugins**, in `pluginManagement` and, for the jar and
  dependency plugins, in the parent's build block:

  | Plugin | 0.11.0 | 0.12.0 |
  |:--|:--|:--|
  | `maven-enforcer-plugin` | 3.5.0 | 3.7.0 |
  | `maven-compiler-plugin` | 3.14.1 | 3.16.0 |
  | `maven-surefire-plugin` | 3.2.5 | 3.7.0 |
  | `maven-failsafe-plugin` (`exeris-integration-tests` profile) | 3.2.5 | 3.7.0 |
  | `maven-jar-plugin` | 3.4.2 | 3.5.1 |
  | `maven-dependency-plugin` | 3.8.1 | 3.11.0 |

  The application's jar and `target/lib/` are written as before, and a jar with no
  `exeris.mainClass` still carries no `Main-Class`. An application that declares one of these
  plugins with its own version in its own `<build><plugins>` keeps that version. A script that
  reads Maven's console output for a plugin line, such as `--- failsafe:3.2.5:...`, reads the new
  version after this step; match the goal and the execution id, not the version. `-DskipTests` and `-DskipITs`
  skip the integration tests as before: failsafe 3.7.0 reads only `skipITs`, and the parent sets
  it from `skipTests`. An application
  that copied the build block (route 2 of the README) moves the same entries in its own POM.
- **`exeris-app-bom` manages H2 2.5.252** (was 2.3.232), the version `exeris-kernel-community`
  0.13.2 runs its own tests on. The generated integration tests boot on it. An application that
  sets `h2.version` or declares H2 with its own version keeps it.
- **A project written by `exeris-initializr` declares JUnit 6.1.3** (was 5.11.4), the version the
  kernel BOM manages, and H2 2.5.252. A project scaffolded earlier keeps its own `pom.xml`:
  nothing changes in it until its owner edits the file. To follow, set the `junit-jupiter`
  version to 6.1.3 and the H2 version to 2.5.252 in that POM.

Nothing the build writes into `src/main/generated` changes.
