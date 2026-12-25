# NDR Rescue: Discovery (M1)

## Problem
When a delivery attempt fails (a Non-Delivery Report, NDR), Dellivery has a short window to reach the customer and fix the cause before the shipment returns to origin (RTO). Today that follow-up is manual, slow and misses most customers. NDR Rescue is a chat agent that contacts the customer, agrees the next step and writes it back to the TMS.

## Users
| User | What they need |
|---|---|
| Gurugram NDR desk (40 people) | Fewer routine calls; a clear queue of cases that need a human |
| Ritu Malhotra, Ops Head | Lower RTO, faster resolution, cost per rescued shipment |
| Karan, TMS engineering | Safe, non-duplicated write-backs to the TMS |
| D2C brand customers | Fewer lost sales and RTO charges; no false promises made in their name |

## Today's process
- Agents call customers manually and track cases in spreadsheets.
- Only about **35%** of customers are reached.
- **18%** of COD shipments fail on the first attempt.
- Each RTO costs **₹150–₹200** per shipment.

## Success metrics (4-week pilot)
| Metric | Target |
|---|---|
| RTO rate | from 31% to **below 24%** |
| Re-attempt success | **above 70%** |
| Median time to resolve | **under 2 hours** |
| AI cost per rescued shipment | **under ₹10** |

## Scope
**P0: milestones M1–M6, plus evaluation hooks.**

**P1**
- Pincode serviceability check
- Replies in Hindi and Tamil script
- 300-conversation evaluation harness
- Per-brand configuration (tone, allowed actions, languages), added in M8

**Not in scope**
- Outbound voice calls *(later added as a decoupled bonus in M15)*
- WhatsApp Business API or Twilio integration
- Role-based access control (RBAC)

## Inputs observed
The sample set (300 conversations) covers five reason codes: customer not reachable, address issue, future delivery requested, customer refused and COD not ready. Languages are English (94), Hinglish (88), Hindi (69) and Tamil (49). It includes opt-outs, abuse, silence and requests for refunds or discounts, so these are normal paths to design for.

## Risks and mitigations
| Risk | Mitigation |
|---|---|
| TMS returns 5xx or drops the response, leading to a duplicate write | Persist an `Idempotency-Key` **before** the call and reuse it on every retry |
| 30 requests-per-minute limit | Rate limiter per API key |
| PII must not reach the model (legal rule) | Mask PII before any LLM call |
| Sunday delivery date or invalid pincode | Deterministic checks **after** the LLM; the model never has the final say |
| Model promises a discount or refund | Prompt instruction plus a regex guardrail on the reply |
