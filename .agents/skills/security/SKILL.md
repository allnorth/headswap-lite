---
name: security
description: Audit Android permissions, network endpoints, exported components and dependencies.
---
Run dev/scripts/audit.sh. Inspect merged manifests for all variants, dependency trees, dynamic command execution, network clients and logging of personal data. Ensure release has no debug transport or updater. Report evidence by file and line, distinguish findings from hypotheses. Never upload secrets or APKs to external services without consent.
