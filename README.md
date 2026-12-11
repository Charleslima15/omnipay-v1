# OmniPay Distributed Core

[![tests](https://github.com/Charleslima15/omnipay-v1/actions/workflows/ci.yml/badge.svg)](https://github.com/Charleslima15/omnipay-v1/actions/workflows/ci.yml)

OmniPay is an event-driven payments backend for Pan-African corridors (Nigeria, Kenya, South Africa,
Ghana, Tanzania, Cameroon). It lets merchants collect money by card, mobile money and stablecoin,
holds it in an auditable double-entry ledger, screens customers and transactions for fraud and
money-laundering risk, and pays merchants out.

**Design principle: deterministic code moves money; models advise.** Language models can explain,
draft and triage, but they never post a ledger entry, release a payout, change a limit or file a
regulatory report. Every AI proposal passes a policy engine and, for irreversible actions, a human.

Full design: [docs/OmniPay_Distributed_Core_Technical_Specification.pdf](docs/OmniPay_Distributed_Core_Technical_Specification.pdf)

## Architecture

OmniPay is a modular monolith: one deployable split into modules with enforced boundaries. Modules
depend only on `shared-kernel`, never on each other, and communicate through events (transactional
outbox and inbox on Kafka). Any module can be extracted into its own service later without
redesigning it.

```mermaid
flowchart TB
    app["app (Spring Boot, wiring, migrations)"]
    app --> ledger & payments & identity & kyc & risk
    ledger & payments & identity & kyc & risk --> kernel["shared-kernel (Money, Currency)"]
```

| Module | Responsibility |
|---|---|
| `shared-kernel` | `Money` and `Currency` value types. No framework dependencies. |
| `ledger` | Source of financial truth: journals, entries, hash chains, checkpoints, verifier |
| `payments` | Payment state machine, idempotency, webhooks, sagas, rail adapters (card, mobile money, crypto) |
| `identity` | Passkeys and TOTP, token families, OTP, sessions, step-up MFA |
| `kyc` | Verification tiers, limits policy, screening, encrypted identity data |
| `risk` | Risk engine, policy engine, transaction monitoring |
| `app` | Entry point, Flyway migrations, boundary tests |

## How the system works

- **Taking a payment.** A merchant calls the API with an idempotency key. The payment service records
  the intent, asks the risk and limits engines for a decision, routes to a rail, and waits for the
  provider's webhook. The webhook is verified, de-duplicated and confirmed against the provider's
  status API. A saga then posts the journals: customer funds in, fee out, escrow held, merchant
  credited. Events leave through the outbox.
- **The ledger.** Journals always balance per currency. Entries are append-only, and corrections are
  new reversing journals. Each account has a SHA-256 hash chain. Signed Merkle checkpoints go to
  write-once storage, and an independent verifier recomputes them continuously.
- **Unknown outcomes.** A provider call that times out is never assumed to have failed. The payment
  becomes `UNKNOWN` and only a status query or daily reconciliation can resolve it.
- **Payouts.** Settlement schedules trigger payouts after KYB, limit and cooling-off checks. Large
  payouts need step-up authentication and four-eyes approval, and funds are marked paid only after
  the rail confirms.
- **Compliance.** Tiered KYC with continuous sanctions screening, rule-based transaction monitoring,
  case management, and a draft, review, approve, file workflow for suspicious-transaction reports.
  Filing is always a human action.
- **AI layer.** All model traffic goes through one gateway that redacts personal data, routes by
  sensitivity and region, validates outputs and enforces budgets. Agents for support, KYC, compliance,
  disputes, reconciliation and ops hold read-only tools and can only create proposals.

## Key design decisions

- **Integer minor units, never floats.** `Money` holds a `BigInteger` and a `Currency` (XAF has 0
  decimals, USD 2, USDC 6, ETH 18). Rounding is HALF_EVEN and happens only where requested, so a fee
  and its remainder always sum to the original amount.
- **Modular monolith first.** Splitting into services before the product is proven multiplies
  operational cost without reducing risk. Boundaries are enforced in the build so extraction stays
  cheap. See [ADR 0001](docs/adr/0001-modular-monolith.md).
- **Append-only ledger with hash chains.** Tampering is detectable, and personal data can be erased
  without altering financial records because the ledger references pseudonymous account IDs only.
- **Database per module.** One Postgres schema each, with no cross-schema foreign keys.
- **Idempotency everywhere.** API requests, webhooks and saga steps are all safe to retry.

## Roadmap

| Phase | Scope | State |
|---|---|---|
| 0 | Foundations: module boundaries, `Money`, schemas, local infrastructure | Complete |
| 1 | Ledger core: accounts, journals, hash chains, checkpoints, verifier | In progress |
| 2 | Identity and security | Next |
| 3 | KYC and compliance | Planned |
| 4 | Payments: state machine, idempotency, webhook inbox, first card and mobile-money rails | Planned |
| 5 | Sagas, more rails, crypto watchers, smart routing | Planned |
| 6 | AI gateway, feature store, hybrid fraud engine, evaluation harness | Planned |
| 7 | AI agents, shadow mode first | Planned |
| 8 | Merchant portal and admin console | Planned |

## Getting started

Requirements: JDK 21, Maven 3.9+, and Docker Desktop (only for local infrastructure and the Postgres
integration test).

```powershell
mvn verify                       # unit and boundary tests
docker compose up -d             # Postgres :5433, Redis :6379, Kafka :9092
mvn package -DskipTests          # build the runnable jar
java -jar app/target/app-0.1.0-SNAPSHOT.jar   # start the app (health at http://localhost:8080/actuator/health)
# To create merchants and API keys, set OMNIPAY_ADMIN_TOKEN (16+ characters) before starting
```

## Security notes

- Card data never touches this system. Use provider-hosted fields or tokenization.
- Never log PANs, CVVs, OTPs, tokens or raw KYC documents.
- Credentials in `docker-compose.yml` are throwaway local values. Real secrets belong in a vault,
  never in the repo.

## Open decisions

These shape later phases and will be recorded as ADRs:

- [ ] Licensing model per corridor (own licence versus licensed partner)
- [ ] Pilot corridor and first mobile-money rail
- [ ] Float safeguarding and settlement model
- [ ] Model hosting (hosted versus self-hosted) per data class

Regulatory statements in the spec are design assumptions to be confirmed with licensed counsel.
