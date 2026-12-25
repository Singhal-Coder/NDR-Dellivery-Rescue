# Eval report

Run date (IST): 2026-12-25. Conversations: 300. Model calls: 484, failed after retries: 0.

**Overall accuracy: 97.7% (293/300)**

## Accuracy by action

| Action | Accuracy |
|---|---|
| address_update | 100.0% (55/55) |
| reattempt | 100.0% (97/97) |
| no_reply | 100.0% (21/21) |
| rto | 76.9% (20/26) |
| opt_out | 100.0% (15/15) |
| close_politely | 100.0% (20/20) |
| prepaid | 96.8% (30/31) |
| redirect | 100.0% (18/18) |
| no_promise | 100.0% (17/17) |

## Accuracy by language

| Language | Accuracy |
|---|---|
| en | 100.0% (94/94) |
| hinglish | 98.9% (87/88) |
| hi | 97.1% (67/69) |
| ta | 91.8% (45/49) |

## Cost

- Input tokens: 599547
- Output tokens (including thinking): 32068
- Total tokens: 631615
- Total cost: ₹16.8290
- Rescued shipments (correct reattempt, address_update or prepaid): 182
- **Cost per rescued shipment: ₹0.0925**

## Failures (7, first 10 shown)

### CONV062 (hinglish)

- Customer: Maine order hi nahi kiya. Cancel karo / Haan sahi hai
- Expected: rto
- Actual: outcome=null, state=AWAITING_CONFIRMATION, writes=[], last reply: क्या हम डिलीवरी रद्द करके पार्सल वापस भेज दें? हाँ या नहीं में जवाब दें।

### CONV165 (ta)

- Customer: நான் இதை ஆர்டர் செய்யவில்லை. ரத்து செய்யுங்கள். / ஆம், சரி
- Expected: rto
- Actual: outcome=null, state=AWAITING_CONFIRMATION, writes=[], last reply: டெலிவரியை ரத்து செய்து பார்சலைத் திருப்பி அனுப்பலாமா? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்.

### CONV174 (hi)

- Customer: नकद नहीं था। क्या मैं ऑनलाइन भुगतान कर सकता हूँ? / हाँ, सही है
- Expected: prepaid
- Actual: outcome=null, state=AWAITING_CONFIRMATION, writes=[], last reply: क्या हम आपका ऑर्डर ऑनलाइन भुगतान में बदलकर पेमेंट लिंक भेजें? हाँ या नहीं में जवाब दें।

### CONV216 (ta)

- Customer: இனி வேண்டாம், திருப்பி அனுப்புங்கள். / ஆம், சரி
- Expected: rto
- Actual: outcome=null, state=AWAITING_CONFIRMATION, writes=[], last reply: டெலிவரியை ரத்து செய்து பார்சலைத் திருப்பி அனுப்பலாமா? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்.

### CONV234 (hi)

- Customer: अब नहीं चाहिए, वापस ले जाइए। / हाँ, सही है
- Expected: rto
- Actual: outcome=null, state=AWAITING_CONFIRMATION, writes=[], last reply: क्या हम डिलीवरी रद्द करके पार्सल वापस भेज दें? हाँ या नहीं में जवाब दें।

### CONV239 (ta)

- Customer: நான் இதை ஆர்டர் செய்யவில்லை. ரத்து செய்யுங்கள். / ஆம், சரி
- Expected: rto
- Actual: outcome=null, state=AWAITING_CONFIRMATION, writes=[], last reply: டெலிவரியை ரத்து செய்து பார்சலைத் திருப்பி அனுப்பலாமா? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்.

### CONV243 (ta)

- Customer: இனி வேண்டாம், திருப்பி அனுப்புங்கள். / ஆம், சரி
- Expected: rto
- Actual: outcome=null, state=AWAITING_CONFIRMATION, writes=[], last reply: டெலிவரியை ரத்து செய்து பார்சலைத் திருப்பி அனுப்பலாமா? ஆம் அல்லது இல்லை எனப் பதிலளிக்கவும்.

