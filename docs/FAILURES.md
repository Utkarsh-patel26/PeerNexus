# Failures found overnight

## TURN-only call with 4 people (Docker Desktop, TURN over TCP)
- Reproduce: `docker compose -f deploy/relay/docker-compose.turn-test.yml up -d`, then `E2E_TURN_URL="turn:127.0.0.1:3478?transport=tcp" E2E_TURN_SECRET=test-secret TURN_ONLY=1 PARTICIPANTS=4 PEERNEXUS_JAR=... node ui/scripts/e2e-calls.mjs` (in `ui/`).
- Result: 3 people pass, 4 people do not connect every pair within 60 s ("everyone sees everyone's live video" fails).
- Notes: TURN over UDP through Docker Desktop's port proxy times out on every allocation (probe with one page worked once, the app never did), so the test uses TCP. 6 pairs x 2 directions through one TCP relay on one machine with 4 Chromium instances may simply be too much load; not yet separated from a real fault. Not fixed.
