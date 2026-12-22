---
name: prune
description: Remove Desktop, embedded ADB and updater while preserving the bridge.
---
Map references across manifest, Kotlin, Gradle, resources and tests. Remove one feature at a time; compile and test after each. Preserve debug-only external ADB test entrypoints. Verify merged release manifest and runtime dependency graph. Do not remove phone permissions until call/audio dependencies are understood.
