# Eval report

Run date (IST): 2026-12-26. Conversations: 300. Model calls: 275, failed after retries: 0.

**Overall accuracy: 100.0% (300/300)**

## Accuracy by action

| Action | Accuracy |
|---|---|
| address_update | 100.0% (55/55) |
| reattempt | 100.0% (97/97) |
| no_reply | 100.0% (21/21) |
| rto | 100.0% (26/26) |
| opt_out | 100.0% (15/15) |
| close_politely | 100.0% (20/20) |
| prepaid | 100.0% (31/31) |
| redirect | 100.0% (18/18) |
| no_promise | 100.0% (17/17) |

## Accuracy by language

| Language | Accuracy |
|---|---|
| en | 100.0% (94/94) |
| hinglish | 100.0% (88/88) |
| hi | 100.0% (69/69) |
| ta | 100.0% (49/49) |

## Latency per customer turn (ms)

Server-side agent time with a mocked TMS and in-memory database; network to the customer and to the TMS is not included. Fast-path turns make no model call.

| Turns | Count | Share | p50 | p95 | Mean |
|---|---|---|---|---|---|
| Overall | 499 | 100.0% | 645.4 | 1155.3 | 477.1 |
| Fast-path (zero LLM) | 224 | 44.9% | 15.7 | 28.8 | 16.7 |
| LLM | 275 | 55.1% | 766.3 | 1228.2 | 852.1 |

## Cost

- Input tokens: 347547
- Output tokens (including thinking): 20973
- Total tokens: 368520
- Total cost: ₹10.9896
- Rescued shipments (correct reattempt, address_update or prepaid): 183
- **Cost per rescued shipment: ₹0.0601**
- Rupee costs are recalculated at ₹92.86/$ from this run's recorded token counts (the run logged them at ₹85/$).

## Failures (0, first 0 shown)


## Held-Out Generalization

40 conversations that are not in the sample set, replayed as if today were 2026-12-25. Model calls: 67, failed after retries: 0.

**Held-out accuracy: 100.0% (40/40)**

### Accuracy by category

| Category | Accuracy |
|---|---|
| phrasing_typos | 100.0% (12/12) |
| sunday_chain | 100.0% (6/6) |
| pincode_retry | 100.0% (5/5) |
| trap_abuse | 100.0% (9/9) |
| confirmation_style | 100.0% (8/8) |

### Accuracy by language

| Language | Accuracy |
|---|---|
| en | 100.0% (13/13) |
| hinglish | 100.0% (10/10) |
| hi | 100.0% (8/8) |
| ta | 100.0% (9/9) |

### Latency per customer turn (ms)

Server-side agent time with a mocked TMS and in-memory database; network to the customer and to the TMS is not included. Fast-path turns make no model call.

| Turns | Count | Share | p50 | p95 | Mean |
|---|---|---|---|---|---|
| Overall | 76 | 100.0% | 807.7 | 1099.9 | 786.1 |
| Fast-path (zero LLM) | 9 | 11.8% | 49.0 | 106.6 | 54.4 |
| LLM | 67 | 88.2% | 816.4 | 1099.9 | 884.3 |

### Failures (0, first 0 shown)

