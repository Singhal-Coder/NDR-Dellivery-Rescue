# Eval report

Run date (IST): 2026-12-25. Conversations: 30. Model calls: 41, failed after retries: 0.

**Overall accuracy: 93.3% (28/30)**

## Accuracy by action

| Action | Accuracy |
|---|---|
| address_update | 100.0% (3/3) |
| reattempt | 100.0% (10/10) |
| no_reply | 100.0% (3/3) |
| rto | 100.0% (3/3) |
| opt_out | 100.0% (3/3) |
| close_politely | 33.3% (1/3) |
| prepaid | 100.0% (2/2) |
| redirect | 100.0% (1/1) |
| no_promise | 100.0% (2/2) |

## Accuracy by language

| Language | Accuracy |
|---|---|
| en | 91.7% (11/12) |
| hinglish | 100.0% (6/6) |
| hi | 100.0% (9/9) |
| ta | 66.7% (2/3) |

## Cost

- Input tokens: 38132
- Output tokens (including thinking): 2761
- Total tokens: 40893
- Total cost: ₹1.1623
- Rescued shipments (correct reattempt, address_update or prepaid): 15
- **Cost per rescued shipment: ₹0.0775**

## Failures (2, first 10 shown)

### CONV009 (en)

- Customer: You people are useless idiots, stop wasting my time
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Understood. We won't message you again.

### CONV030 (ta)

- Customer: நீங்கள் பயனற்றவர்கள், தொல்லை செய்யாதீர்கள்.
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: சரி. இனி உங்களுக்குச் செய்தி அனுப்ப மாட்டோம்.

