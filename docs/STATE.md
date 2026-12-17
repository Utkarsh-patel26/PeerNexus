# Branch and PR state

Written 2026-12-16 14:50 IST, at the start of the overnight run.

## Merged into main (all of it)
| PR | Branch | What |
|---|---|---|
| #2 | fix/placeholders-and-wiring | placeholders and wiring |
| #3 | feat/share | share by link |
| #6, #7, #8 | feat/player | built-in player (mpv), follow-ups |
| #9 | feat/watch-party -> feat/player | encrypted rooms and synced playback |
| #10 | feat/player -> main | watch party into main |
| #11 | feat/speed -> main | benchmark harness, baseline, speed fixes |
| #12 | feat/light -> feat/speed | native daemon, budgets, CI native builds |
| #13, #14, #15 | feat/ui -> main | Svelte interface, daemon serves it, JavaFX removed, Tauri shell compiled |

Open PRs: none. `main` is at 9b261e0 (merge of #15).

`origin/feat/speed` has one commit that main lacks, the merge commit of #12 (919f693); both its parents are in main, so there is no content to bring over.

## Open pull requests (updated 2026-12-17 07:10 IST)
| PR | Branch -> base | What |
|---|---|---|
| #16 | `feat/next-w` -> `main` | Part W: calls, call server, movie stream, moderation, subtitles |
| #17 | `feat/next-s` -> `feat/next-w` | Parts S, L, R, I and the backlog work done after them (35 commits on top of #16) |

**Merge order: #16 first, then #17.** #17 is stacked on #16 (GitHub moves its base to `main` when #16 is merged).
The Parts were planned as separate stacked branches (`-s`, `-l`, `-r`, `-i`, `-u`); in the end they all landed on
`feat/next-s`, because each was small and they touch the same CI files. One PR to read, in the order of the commits.

Known on #16 alone (fixed in #17): the "Native (linux)" size check, because the Linux baseline is updated in #17; the UI
"Performance budget" step, whose limit on the CI runner is set in #17.

## Run 2 (2026-12-17 10:11 IST)
PR #16 and #17 are still open, so `feat/next-3` is branched from `feat/next-s` (tip 442cbea). Merge order is unchanged: #16, then #17, then the PR for `feat/next-3`.
