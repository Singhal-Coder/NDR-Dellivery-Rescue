## Claude Code Brief — Milestone 7: Single-Box AWS EC2 Provisioning (ap-south-1)

### Goal
Provision one production EC2 instance in `ap-south-1` (Mumbai) with Docker + Docker Compose installed and a locked-down Security Group, ready to run `docker compose up -d --build`.

### Exact AWS Specs
- **Region:** `ap-south-1`
- **Instance Type:** `t3.small` (2 vCPU, 2 GB RAM — required for MySQL 8 + Spring Boot + Caddy)
- **AMI:** Latest official Ubuntu 24.04 LTS (`x86_64`) in `ap-south-1`
- **Storage:** 20 GB `gp3` root volume (auto-delete on termination)
- **Tags on all resources:** `Project=dellivery-ndr-rescue`, `Env=pilot`
- **Key Pair:** Create `dellivery-ndr-key` (save `.pem` locally outside the repo, e.g., `~/.ssh/dellivery-ndr-key.pem`, `chmod 400`)
- **Security Group (`dellivery-ndr-sg`):**
  - Inbound `22` (TCP): ONLY your current public IP (`/32`)
  - Inbound `80` (TCP): `0.0.0.0/0` (Caddy HTTP → HTTPS redirect + ACME challenge)
  - Inbound `443` (TCP): `0.0.0.0/0` (Caddy HTTPS)
  - **Explicitly CLOSED:** `8080`, `3306`, `3307` (must NOT be open to the internet)
- **User Data (bootstrap on first boot):**
  - Install `docker.io`, `docker-compose-v2`, `git`, `curl`
  - Add `ubuntu` user to `docker` group and enable `docker` service
  - Create a 2 GB swap file (`/swapfile`) so Maven/Docker builds never OOM on 2 GB RAM

### Explicit Non-Goals
- Do NOT create RDS, ALB, ECS, VPCs, or NAT Gateways (use the default VPC).
- Do NOT touch or read local `.env` or copy secrets to EC2.
- Do NOT open ports `8080` or `3306`.

### Verification
1. Output the instance ID, public IP, and exact `APP_DOMAIN` (`<public-ip>.nip.io`).
2. Verify via `aws ec2 describe-security-groups` that only ports `22` (your IP), `80`, and `443` are open.
3. Verify SSH works and `docker compose version` succeeds on the instance.
