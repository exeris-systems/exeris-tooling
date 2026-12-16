---
title: "0.12.0 migration step: the generated publisher states when an event is published"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### The Javadoc of `<Entity>EventPublisher` states what the publisher does

The Javadoc said that publishing was transactional and went through an outbox. The generated
code does neither. The Javadoc states what the code does: the event is published after
the write commits and not in its transaction, so a crash between the two loses it; on a brokered bus
a return from `publish` means the event was accepted and not acknowledged; the Kafka binding runs no
outbox.

Only Javadoc changes. A consumer that compares generated sources byte for byte sees the new text in
every `*EventPublisher.java`.
