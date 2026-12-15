// The screenshots kept in docs/ui/review: the screens a design review looks at, in every theme. `npm run screenshots` makes all of them (CI uploads that set).
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const keep = ['dashboard', 'torrent', 'torrent-files', 'incoming', 'add-files', 'palette', 'toasts', 'offline', 'dropping', 'player', 'party', 'shares', 'phone', 'phone-torrent', 'phone-shares'];
execFileSync(process.execPath, [fileURLToPath(new URL('./screenshots.mjs', import.meta.url))], { stdio: 'inherit', env: { ...process.env, SCREENS: keep.join(',') } });
