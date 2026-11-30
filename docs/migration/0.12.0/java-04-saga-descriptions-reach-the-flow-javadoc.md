---
title: "0.12.0 migration step: a saga and a saga step carry their description in the Javadoc of the flow"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### A saga and a saga step carry their description in the Javadoc of the flow

`@Saga.description` and `@SagaStep.description` reach the Javadoc of the emitted `<Saga>Flow` class
and of the step method. The description follows the first line as a paragraph. For
`@Saga(name = "OrderFulfilment", description = "Fulfils an order")` and a `reserve` step described as
`Holds stock`:

```java
/**
 * Generated saga skeleton for Order.
 * <p>Fulfils an order
 * <p>Subclass and override the {@code protected} step methods to
 ...
 */
public class OrderFulfilmentFlow {

    /**
     * Action for saga step {@code reserve}.
     * <p>Holds stock
     * <p>Default implementation logs and returns {@link FlowOutcome#CONTINUE};
     * override in a subclass to add real business logic.
     */
    protected FlowOutcome reserve(FlowContext context) {
```

The text is one line of Javadoc prose: whitespace collapses, and `&`, `<`, `>`, `@`, `{`, `}`, `\`
and a `/` after `*` are written as character references, so a description cannot close the comment
or open a tag. A description of `Holds stock */ for @author x` is written
`Holds stock *&#47; for &#64;author x`.

This does not apply to a saga or step without a description, whose Javadoc is as before, or to the
compensation method, whose Javadoc is unchanged. The strict audit no longer reports either
attribute as unread. No signature changes.
