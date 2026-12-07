# ADR-001 — Runtime Strategy Decision Record

## Context and Problem Statement

Homedroid must integrate Kiri container runtime into its Android-based home server platform. The challenge is that Kiri was designed for desktop Linux/macOS/Windows, not Android. Android's security model, kernel restrictions, and application sandbox present fundamental blocker to native Kiri execution.

## Decision Drivers

| Driver | Evaluation |
|--------|------------|
| **Native Kiri daemon on Android** | ❌ Not viable: clone3, namespaces, cgroups all restricted by Android UID model; SELinux blocks most container ops; no CAP_SYS_ADMIN for apps |
| **Linux VM via AVF** | ⚠️ Conditional: only on devices with AVF support; memory/CPU/storage overhead significant; not general-purpose |
| **Root-enabled execution** | 🟡 Possible on rooted devices only; clear security tradeoffs; minority of users |
| **Existing PRoot+Alpine** | ✅ Works: 25+ services functional, no modifications needed |

## Decision Outcome

**Selected strategy**: **Strategy C — Root-enabled as optional advanced mode, with full PRoot+Alpine preservation.**

### Rationale

1. **Standard Android apps cannot create namespaces or cgroups** required by Kiri — this is a fundamental Android security design, not a temporary limitation
2. **Rooted devices represent a small minority** of Homedroid's user base; full integration would benefit few while risking breakage for many
3. **Existing PRoot+Alpine workflow is deeply integrated** with 25+ services (Home Assistant, Jellyfin, Immich, etc.); replacing it risks breaking installed user systems
4. **Kiri's value (Docker API compatibility)** can be added as an opt-in enhancement without replacing the core architecture
5. **Clear documentation of limitations** protects users from false expectations; informed decision-making
6. **Backward compatibility**: All changes opt-in; existing installations completely unaffected until user enables Kiri

### Consequences

| Consequence | Assessment |
|-------------|------------|
| Kiri not available on standard unrooted Android devices | ✅ Acceptable — documented, user informed |
| Kiri available as optional mode on rooted devices | ✅ Acceptable — clear opt-in, security notice |
| Existing Homedroid functionality unchanged | ✅ Critical — no regression risk |
| Dashboard shows "Kiri not available" when incompatible | ✅ Good UX — honest, no fake RUNNING status |
| Users with root can enable full Kiri features | ✅ Niche but valuable for power users |

### Acceptance Criteria

This decision is accepted when:

- [ ] Technical audit complete (docs/01_HOMEDROID_ARCHITECTURE.md, docs/02_KIRI_ARCHITECTURE.md, docs/03_ANDROID_COMPATIBILITY.md)
- [ ] All known limitations documented (docs/08_KNOWN_LIMITATIONS.md)
- [ ] Integration code opt-in only (no automatic enabling)
- [ ] Dashboard clearly indicates Kiri availability status
- [ ] Users with root can enable Kiri; others see limited/unsupported message
- [ ] All existing tests pass (no regression)
- [ ] Documentation complete (all 01-08 files + ADR)

### Status

**Accepted** — This ADR guides the Kiri integration implementation. All code changes follow the optional/opt-in model described herein.

---

## ADR-001 — Revision History

| Date | Version | Author | Change |
|------|---------|--------|--------|
| 2026-12-07 | 1.0 | Senior Systems Engineer | Initial decision record |

---
*Architecture Decision Record. Current as of 7 December 2026.*