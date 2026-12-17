const css = `
:root { color-scheme: dark; --bg:#14121a; --panel:#1e1b27; --line:#332f40; --text:#ece8f5; --dim:#a39db3; --accent:#8b7cf6; --err:#ff8a8a; font-family: system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif; }
* { box-sizing: border-box; }
body { margin: 0; background: var(--bg); color: var(--text); min-height: 100vh; }
.card { max-width: 420px; margin: 12vh auto; padding: 28px; background: var(--panel); border: 1px solid var(--line); border-radius: 14px; display: grid; gap: 14px; }
h1 { margin: 0; font-size: 1.4rem; } h2 { margin: 0 0 8px; font-size: .8rem; text-transform: uppercase; letter-spacing: .08em; color: var(--dim); }
p { margin: 0; line-height: 1.45; } .small { color: var(--dim); font-size: .85rem; } .error { color: var(--err); } .info { color: var(--dim); }
label { display: grid; gap: 6px; font-size: .85rem; color: var(--dim); }
input[type=text] { padding: 10px 12px; border-radius: 8px; border: 1px solid var(--line); background: #15131c; color: var(--text); font: inherit; }
button { padding: 10px 14px; border-radius: 8px; border: 1px solid var(--line); background: #2a2636; color: var(--text); font: inherit; cursor: pointer; }
button.primary { background: var(--accent); border-color: var(--accent); color: #fff; } button:disabled { opacity: .5; cursor: default; }
button:focus-visible, input:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.room { max-width: 1100px; margin: 0 auto; padding: 16px; display: grid; gap: 12px; position: relative; }
.room header { display: flex; justify-content: space-between; align-items: center; gap: 12px; }
.cols { display: grid; grid-template-columns: 220px 1fr; gap: 16px; } @media (max-width: 700px) { .cols { grid-template-columns: 1fr; } }
aside, .chat { background: var(--panel); border: 1px solid var(--line); border-radius: 12px; padding: 14px; }
.members { list-style: none; margin: 0; padding: 0; display: grid; gap: 6px; } .members li.away { opacity: .5; }
.tag { margin-left: 6px; font-size: .7rem; padding: 1px 6px; border-radius: 99px; background: #2f2a40; color: var(--dim); }
.log { list-style: none; margin: 0 0 10px; padding: 0; height: 280px; overflow-y: auto; display: grid; align-content: start; gap: 4px; } .log .own b { color: var(--accent); }
.chat-form { display: grid; grid-template-columns: 1fr auto; gap: 8px; } .reactions { display: flex; gap: 6px; margin-top: 10px; flex-wrap: wrap; }
.emoji { font-size: 1.2rem; padding: 6px 10px; } .notice { color: var(--dim); min-height: 1.2em; }
.stage { background: #000; border: 1px solid var(--line); border-radius: 12px; overflow: hidden; display: grid; } .stage[hidden] { display: none; }
.stage video { width: 100%; max-height: 62vh; background: #000; } .stage .title { padding: 8px 12px; background: var(--panel); font-size: .85rem; color: var(--dim); }
.stage .cue { position: absolute; left: 0; right: 0; bottom: 14%; text-align: center; font-size: 1.2rem; text-shadow: 0 0 4px #000, 0 0 2px #000; pointer-events: none; }
.call { display: grid; gap: 8px; } .row { display: flex; gap: 8px; flex-wrap: wrap; } [hidden] { display: none !important; }
.tiles { display: grid; grid-template-columns: repeat(auto-fill, minmax(180px, 1fr)); gap: 8px; } .tile { position: relative; background: #000; border-radius: 10px; overflow: hidden; aspect-ratio: 16/9; }
.tile video { width: 100%; height: 100%; object-fit: cover; } .tile .who { position: absolute; left: 0; right: 0; bottom: 0; padding: 4px 8px; font-size: .75rem; background: rgba(0,0,0,.55); }
.stage { position: relative; }
.floating { position: fixed; inset: 0; pointer-events: none; overflow: hidden; } .fly { position: absolute; bottom: 0; font-size: 2rem; animation: up 2.2s ease-out forwards; }
@keyframes up { to { transform: translateY(-70vh); opacity: 0; } } @media (prefers-reduced-motion: reduce) { .fly { animation: none; opacity: 0; } }
`;
export function mountStyles() {
  const style = document.createElement('style');
  style.textContent = css;
  document.head.append(style);
}
