## Claude Code Brief — Milestone 17: Evaluator Checklist Drawer & Masked Prompt Inspector

### Goal
Make it effortless for a contest invigilator to verify M1–M6, G1–G2, and all 3 Bonuses in under 2 minutes directly inside the live Ops Console, without touching any core agent, eval, or DB migration code.

### Files in Scope (ONLY create/edit these)
- `backend/src/main/java/com/dellivery/ndr/api/OpsController.java` (add 1 read-only endpoint)
- `backend/src/main/java/com/dellivery/ndr/ops/OpsService.java` (expose masked context preview using existing PII scrubber)
- `backend/src/test/java/com/dellivery/ndr/api/OpsControllerTest.java` (or existing ops test — add 1 test for the new read-only endpoint)
- `frontend/src/components/EvaluatorGuideModal.tsx` (NEW)
- `frontend/src/App.tsx`, `frontend/src/api.ts` (wire the "Evaluator Guide" button + "View Masked Context" toggle in Ops Console)

### Exact Rules

1. **Read-Only Masked Context Endpoint (`OpsController`):**
   - `GET /api/ops/conversations/{id}/masked-preview` (behind existing Caddy Basic Auth).
   - Uses the **existing** PII scrubbing logic to return:
     - `masked_customer_name`, `masked_phone`, `masked_address`
     - `masked_messages`: list of `{ sender, masked_text }` (proving phone numbers, names, and street addresses are scrubbed before Gemini)
     - `pending_action_masked` (if any)
   - Strictly read-only; makes 0 LLM calls and 0 TMS calls.

2. **"View Masked Context" Toggle (Ops Console):**
   - Add a compact **"View Masked PII"** button next to the **Timeline** button in the Ops Console conversation header.
   - Clicking it opens a clean side/inline panel displaying the exact masked context returned by `/api/ops/conversations/{id}/masked-preview`, visually proving M6 PII scrubbing on any live conversation.

3. **"Evaluator Guide" Drawer (`EvaluatorGuideModal.tsx`):**
   - Add an **"Evaluator Guide"** button in the top navigation bar (next to `Brand Config` / `Voice Fallback`).
   - Displays a crisp, scannable checklist of **M1–M6, G1–G2, and Bonus 1–3**, each with:
     - What to verify (1 sentence)
     - A 1-click action button that jumps straight to the relevant tab/view (e.g., *Open WhatsApp Simulator*, *Open Brand Config*, *Open Voice Fallback*, *Open Timeline*, *View Masked PII*) or shows the exact verified metric (`300/300`, `40/40 held-out`, `₹0.0601/rescue`, `13/13 red-team`).

### Explicit Non-Goals
- Do NOT modify `AgentOrchestrator.java`, `LlmExtractorService.java`, `TmsWriteService.java`, `EvalController.java`, or any SQL migration.
- Do NOT add new npm or Maven dependencies.

### Verification
1. Run `cd backend && mvn -q -B clean test` (all offline tests must pass).
2. Run `cd frontend && npm run build` (must succeed cleanly).
3. Report exact test count and files edited.