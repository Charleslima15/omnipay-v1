# OmniPay Distributed Core

A backend for multi-rail payments across Pan-African corridors (Nigeria, Kenya, South Africa, Ghana,
Tanzania, Cameroon), built around an auditable double-entry ledger.

> **Status: early stage.** The foundation (money type, module boundaries, schemas, local infra) is
> done and tested. The ledger is next. Most modules are empty placeholders. See [Status](#status).

The design principle: **deterministic code moves money; models advise.** Any future LLM feature can
only propose actions that a policy engine and, for irreversible actions, a human must approve.

Full design: [docs/OmniPay_Distributed_Core_Technical_Specification.pdf](docs/OmniPay_Distributed_Core_Technical_Specification.pdf)

## Status

| Area | State | Notes |
|---|---|---|
| `Money` / `Currency` | Done, 7 tests | Integer minor units, HALF_EVEN rounding, 9 currencies |
| Module boundaries | Done, 4 ArchUnit tests | Build fails on cross-module or `.internal` access |
| Postgres schema per module | Done | Flyway `V1`; integration test needs Docker |
| Local infra | Done | Postgres, Redis, Kafka via docker-compose |
| `ledger` | **Next** | Journals, entries, hash chains, checkpoints, verifier |
| `payments` | Planned | State machine, idempotency, webhook inbox, sagas |
| `identity` | Planned | Passkeys/TOTP, token families, OTP, step-up |
| `kyc` | Planned | Tiers, limits policy, screening, encrypted identity data |
| `risk` | Planned | Rules plus model, policy engine, monitoring |
| AI gateway and agents | Planned | After the financial core, shadow mode first |

## Architecture

One deployable, split into modules with enforced boundaries. Modules depend only on `shared-kernel`
and never on each other; cross-module interaction will go through events (outbox/inbox on Kafka).

```mermaid
flowchart TB
    app["app (Spring Boot, wiring, migrations)"]
    app --> ledger & payments & identity & kyc & risk
    ledger & payments & identity & kyc & risk --> kernel["shared-kernel (Money, Currency)"]
```

| Module | Responsibility |
|---|---|
| `shared-kernel` | `Money`, `Currency`. No framework dependencies. |
| `ledger` | Source of financial truth |
| `payments` | Payment lifecycle and rail adapters |
| `identity` | Authentication and sessions |
| `kyc` | Verification tiers and compliance data |
| `risk` | Risk decisions and limits |
| `app` | Entry point, Flyway migrations, boundary tests |

## Key design decisions

- **Integer minor units, never floats.** `Money` holds a `BigInteger` and a `Currency` (XAF has 0
  decimals, USD 2, USDC 6, ETH 18). Rounding is HALF_EVEN and happens only where requested, so a fee
  and its remainder always sum to the original amount.
- **Modular monolith first.** Splitting into services before the product is proven multiplies
  operational cost without reducing risk. Boundaries are enforced now so extraction stays cheap
  later. See [ADR 0001](docs/adr/0001-modular-monolith.md).
- **Append-only ledger with per-account hash chains (planned).** Corrections are new reversing
  journals, never updates. Signed Merkle checkpoints and an independent verifier detect tampering.
- **Database per module.** One Postgres schema each, no cross-schema foreign keys.
- **Idempotency and `UNKNOWN` as a first-class payment state (planned).** A timed-out provider call
  is never assumed to have failed; reconciliation resolves it.

## Getting started

Requirements: JDK 21, Maven 3.9+, and Docker Desktop (only for local infra and the Postgres test).

```powershell
mvn verify                       # unit and boundary tests
docker compose up -d             # Postgres :5433, Redis :6379, Kafka :9092
mvn -pl app -am spring-boot:run  # start the app (health at /actuator/health)
```

## Security notes

- Card data must never touch this system. Use provider-hosted fields or tokenization.
- Never log PANs, CVVs, OTPs, tokens or raw KYC documents.
- Credentials in `docker-compose.yml` are throwaway local values. Real secrets belong in a vault,
  never in the repo.

## Open decisions

These block parts of the roadmap and will be recorded as ADRs:

- [ ] Licensing model per corridor (own licence versus licensed partner)
- [ ] Pilot corridor and first mobile-money rail
- [ ] Float safeguarding and settlement model
- [ ] Model hosting (hosted versus self-hosted) per data class

Regulatory statements in the spec are design assumptions to be confirmed with licensed counsel.
