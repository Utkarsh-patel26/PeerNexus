# Waivers: the only things allowed to stay unfinished

Each has an owner and a reason. `scripts/completeness.py` lets a line in a status file stay open only if it names a waiver
ID from this page (for example `W2`). Nothing else may be waived without a written reason here.

## Approved (by the owner)

| ID | What | Owner | Reason |
|---|---|---|---|
| W1 | Code signing and notarisation (Windows certificate, Apple developer account) | owner | Unsigned by choice. CI is signing-ready and off; the install steps for unsigned builds are in `packaging/README.md` and the README. |
| W2 | Windows app memory: budget 215 MB idle / 290 MB under load (the brief wanted 150 / 220) | owner | WebView2's own renderer and browser processes are about 145 MB; measured in `docs/native/app-memory.md`. |
| W3 | Deploying the public relay, TURN and LiveKit server | owner | Done later by the owner with `docs/deploy/oracle-duckdns.md` and `deploy/relay/install.sh`. |
| W4 | Real-world tests with friends (`docs/real-world-test-plan.md`), Tixati and Spider numbers, a Linux GPU memory figure | owner | Only the owner can run them (people, other programs, a machine with a GPU). |

## Proposed waivers (not approved)

None yet. Anything I believe cannot be done goes here, with the reason, for the owner to decide.
