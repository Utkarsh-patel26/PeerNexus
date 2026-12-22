// Run before both NSIS and MSI bundling, including standalone tauri bundle.
import { statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const tools = new URL('./tools/', import.meta.url);
for (const name of [
  'mpv/mpv.exe', 'mpv/PEERNEXUS-MPV-NOTICE.txt',
  'ffmpeg/ffmpeg.exe', 'ffmpeg/BUILDINFO.txt', 'ffmpeg/COPYING.LGPLv2.1',
  'ffmpeg/PEERNEXUS-FFMPEG-NOTICE.txt',
]) {
  const path = fileURLToPath(new URL(name, tools));
  const file = statSync(path, { throwIfNoEntry: false });
  if (!file?.isFile() || !file.size) {
    throw new Error(`Missing or empty ${path}. Run packaging/fetch-tools.sh src-tauri/tools before bundling.`);
  }
}
for (const [program, flag] of [['mpv', '--version'], ['ffmpeg', '-version']]) {
  const exe = fileURLToPath(new URL(`${program}/${program}.exe`, tools));
  const result = spawnSync(exe, [flag], { windowsHide: true, timeout: 15000, encoding: 'utf8' });
  if (result.status !== 0 || !result.stdout?.toLowerCase().includes(program)) {
    throw new Error(`Cannot run bundled ${exe}: ${result.error || result.stderr || result.status}`);
  }
  console.log(result.stdout.split(/\r?\n/)[0]);
}
