---
name: consumer-build-contract-audit
description: Audit emitted code for consumer-build requirements across logging, testing, and capability verification.
argument-hint: Modified generators, scaffold, or PR diff
steps:
  - {skill: exeris-tooling-consumer-build-contracts}
  - {agent: exeris-tooling-architect}
  - {agent: exeris-tooling-codegen-verification}
gates:
  - test:eu.exeris.tooling.e2e.KernelCodegenCompileTest
  - hook:guardrails-gate-on-stop
  - ci:mvn verify
---

Review emitted code against downstream consumer build constraints.

Priorities:
1. Logging facade (ADR-060): verify `System.Logger` usage, `{0}` / `{1}` placeholders, and quote escaping via `KernelScaffold.escapeQuotes`. Ensure no slf4j dependencies are required.
2. Generated tests (ADR-058): verify generated test sources land in `src/test/generated/java`, import only JUnit 5 and AssertJ, use emitted doubles rather than mock frameworks, and are guarded by the `exeris.tests` flag. Generated integration tests (ADR-058 Amendment 1) land in `src/test/generated-it/java` behind `exeris.integrationTests`, import only JUnit 5, AssertJ, the JDK set the policy names and the generated main code, need a database (H2, or PostgreSQL for a tenant-partitioned build) and a kernel driver at test runtime only, allow Testcontainers in the PostgreSQL `ApplicationUnderTest` alone (the policy's PostgreSQL exception), and name every test class `*IT`.
3. Cap-tier Wall (ADR-055): verify `CapTierWall` uses the JDK Class-File API without third-party dependencies, preserving the full five-source extraction union.
4. Constructor contracts: verify emitted service constructors remain public, non-final, and assignment-only for test subclassing.

Changed scope:
$ARGUMENTS

Please produce:
- Affected generator / verification components
- ADR-055 / ADR-058 / ADR-060 compliance check
- Consumer build impact analysis
- Final verdict: APPROVE / CONDITIONAL / REJECT
