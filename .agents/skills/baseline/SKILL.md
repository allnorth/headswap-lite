---
name: baseline
description: Establish reproducible Android and Python build baseline before modifications.
---
Record git rev-parse HEAD; inspect Gradle SDK versions and tasks; read upstream README and CLAUDE.md. Run dev/scripts/check.sh and record failures. Inspect missing certificate assets without downloading keys. Inventory smoke tasks and emulator CLI using --help. Stop before pruning if baseline is unexplained.
