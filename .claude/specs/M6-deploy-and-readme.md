## Claude Code Brief — Milestone 6: Docker Compose, Caddy HTTPS/Auth & Submission README

### Goal
Package the backend, frontend, MySQL 8, and Caddy into a single-command production `docker-compose.yml` for AWS EC2, and write a crisp submission `README.md`.

### Files in Scope (ONLY create/edit these)
- `backend/Dockerfile` (multi-stage: Maven/Java 21 build → slim JRE 21 runtime, non-root user, `/actuator/health` healthcheck)
- `frontend/Dockerfile` (or build stage inside Caddy/compose that compiles `frontend/dist` and serves it from Caddy)
- `Caddyfile`
- `docker-compose.yml`
- `.env.example` (complete, documented list of all env vars)
- `README.md`

### Exact Contracts & Business Rules
1. **`Caddyfile`:**
   - Uses `{$APP_DOMAIN:localhost}` so it works locally and auto-provisions Let's Encrypt HTTPS on EC2 (e.g., `APP_DOMAIN=ndr.yourdomain.com` or `<ec2-ip>.nip.io`).
   - **Open routes (NO auth — required for automated grader):**
     - `/api/eval/*` → `reverse_proxy backend:8080`
     - `/actuator/health` → `reverse_proxy backend:8080`
   - **Protected routes (HTTP Basic Auth via `basic_auth` using `{$OPS_USER:ops}` and `{$OPS_PASS_HASH}`):**
     - `/api/ops/*` → `reverse_proxy backend:8080`
     - `/api/chat/*` → `reverse_proxy backend:8080`
     - Everything else (`/*`) → serves React static SPA from `/srv` with `try_files {path} /index.html`
2. **`docker-compose.yml`:**
   - Services: `mysql` (`mysql:8.0`, persistent volume, healthcheck), `backend` (depends on `mysql` healthy, reads `.env`, exposes NO host port so port 8080 cannot bypass Caddy), `caddy` (exposes `80:80` and `443:443`, mounts `Caddyfile` and built frontend static files).
   - Default `EVAL_HOOKS_ENABLED=true`, `POLLER_ENABLED=false` (document how to toggle `POLLER_ENABLED=true` for live ops demo).
3. **`README.md`** (concise, scannable for evaluators):
   - Architecture diagram (ASCII) + stack summary.
   - Quickstart (local dev + `docker compose up -d --build`).
   - Exact Eval Hook verification `curl` commands.
   - Summary of `docs/eval_report.md` (accuracy % + ₹/rescue cost) and links to `docs/discovery.md` and `docs/decisions.md`.

### Verification Tests
1. Run `docker compose config` (must validate with zero errors).
2. Run `cd backend && mvn -q -B clean test` and `cd frontend && npm run build` to confirm nothing regressed.
Report exact results and files created.
