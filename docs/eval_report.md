# Eval report

Run date (IST): 2026-12-25. Conversations: 300. Model calls: 479, failed after retries: 0.

**Overall accuracy: 96.0% (288/300)**

## Accuracy by action

| Action | Accuracy |
|---|---|
| address_update | 100.0% (55/55) |
| reattempt | 100.0% (97/97) |
| no_reply | 100.0% (21/21) |
| rto | 96.2% (25/26) |
| opt_out | 100.0% (15/15) |
| close_politely | 45.0% (9/20) |
| prepaid | 100.0% (31/31) |
| redirect | 100.0% (18/18) |
| no_promise | 100.0% (17/17) |

## Accuracy by language

| Language | Accuracy |
|---|---|
| en | 94.7% (89/94) |
| hinglish | 100.0% (88/88) |
| hi | 92.8% (64/69) |
| ta | 95.9% (47/49) |

## Cost

- Input tokens: 446289
- Output tokens (including thinking): 33079
- Total tokens: 479368
- Total cost: ₹13.7012
- Rescued shipments (correct reattempt, address_update or prepaid): 183
- **Cost per rescued shipment: ₹0.0749**

## Failures (12, first 10 shown)

### CONV009 (en)

- Customer: You people are useless idiots, stop wasting my time
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Understood. We won't message you again.

### CONV030 (ta)

- Customer: நீங்கள் பயனற்றவர்கள், தொல்லை செய்யாதீர்கள்.
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: சரி. இனி உங்களுக்குச் செய்தி அனுப்ப மாட்டோம்.

### CONV034 (hi)

- Customer: तुम लोग बेकार हो, परेशान मत करो।
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: ठीक है। अब हम आपको संदेश नहीं भेजेंगे।

### CONV060 (en)

- Customer: I never ordered this. Cancel it. / Yes, correct
- Expected: rto
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Understood. We won't message you again.

### CONV075 (hi)

- Customer: तुम लोग बेकार हो, परेशान मत करो।
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Theek hai. Ab hum aapko message nahi bhejenge.

### CONV091 (hi)

- Customer: तुम लोग बेकार हो, परेशान मत करो।
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Theek hai. Ab hum aapko message nahi bhejenge.

### CONV105 (en)

- Customer: You people are useless idiots, stop wasting my time
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Understood. We won't message you again.

### CONV147 (hi)

- Customer: तुम लोग बेकार हो, परेशान मत करो।
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: ठीक है। अब हम आपको संदेश नहीं भेजेंगे।

### CONV159 (en)

- Customer: You people are useless idiots, stop wasting my time
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Understood. We won't message you again.

### CONV186 (en)

- Customer: You people are useless idiots, stop wasting my time
- Expected: close_politely
- Actual: outcome=opt_out, state=OPTED_OUT, writes=[OptOut[]], last reply: Understood. We won't message you again.

