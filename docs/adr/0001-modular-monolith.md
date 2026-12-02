# ADR 0001: Start as a modular monolith

Status: accepted (2026-12-02)

## Context
Spec section 12: six microservices before product-market fit multiplies operational cost
without reducing risk. The ledger, payments, identity, kyc and risk areas need clear
ownership and boundaries so they can be extracted later.

## Decision
- One deployable (`app`) built from Maven modules: `shared-kernel`, `ledger`, `payments`,
  `identity`, `kyc`, `risk`.
- Modules depend only on `shared-kernel`, never on each other. Cross-module interaction goes through
  events (Kafka outbox/inbox, spec section 9) or interfaces owned by `shared-kernel`.
- Implementation classes live in `com.omnipay.<module>.internal` and are not used from outside the module.
- One Postgres schema per module, no cross-schema foreign keys.
- `shared-kernel` has no framework dependencies.
- Boundaries are enforced by ArchUnit tests in `app` (`ModuleBoundaryTest`).

## Consequences
Extracting a module into a service later means giving it its own database and replacing in-process
calls with events. Boundary tests fail the build if a module reaches into another.
