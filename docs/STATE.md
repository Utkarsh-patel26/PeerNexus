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

## Working branch
`feat/next`, created from `main` (Item 0 needed no merging: watch-party, speed, light and ui were already one line inside main).

## Merge order for the work on feat/next
Each Part is pushed on its own branch stacked on the one before, so each PR is small:
1. `feat/next` (Item 0, queue files) -> main
2. `feat/next-w` (Part W) -> after 1
3. `feat/next-s` (Part S) -> after 2
4. `feat/next-l` (Part L) -> after 3
5. `feat/next-r`, `feat/next-i`, `feat/next-u` likewise

(The list is kept current in docs/NIGHT_LOG.md as branches are pushed.)
