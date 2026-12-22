const maxSize = 4 * 1024 * 1024;
const capacity = 128;

const fingerprints = new WeakMap<File, Uint8Array>();
async function fingerprint(file: File) {
  const saved = fingerprints.get(file);
  if (saved) return saved;
  const contents = await file.arrayBuffer();
  // Plain HTTP on a LAN may not expose Web Crypto. Compare bytes directly there.
  if (!globalThis.crypto?.subtle) return new Uint8Array(contents);
  const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', contents));
  fingerprints.set(file, digest);
  return digest;
}

/** Compare contents, not filenames. Clipboard providers often give every item the same name. */
async function sameContents(file: File, queued: File[]) {
  const candidates = queued.filter(other => other.size === file.size);
  if (!candidates.length) return;
  const bytes = await fingerprint(file);
  for (const other of candidates) {
    const data = await fingerprint(other);
    if (bytes.every((value, i) => value === data[i])) return other;
  }
}

export class TorrentInbox {
  files = $state.raw<File[]>([]);
  issues = $state.raw<string[]>([]);
  checking = $state(0);
  submitting = $state(false);
  continueAfter = '';
  draft = $state({ text: '', dest: '', makeSource: '', makeOutput: '', makeTrackers: '', makeComment: '', makePrivate: false });
  private tail = Promise.resolve();

  // Repeated drops may arrive while an earlier batch is being read.
  add(files: File[]) {
    const accepted: File[] = [];
    const issues: string[] = [];
    for (const file of files) {
      if (!file.name.toLowerCase().endsWith('.torrent')) issues.push(`${file.name} is not a .torrent file`);
      else if (!file.size) issues.push(`${file.name} is empty`);
      else if (file.size > maxSize) issues.push(`${file.name} exceeds the 4 MB limit`);
      else if (this.files.length + this.checking + accepted.length >= capacity) {
        issues.push(`${file.name} was not added. Review the ${capacity} queued files first.`);
      } else accepted.push(file);
    }
    this.issues = [...this.issues, ...issues].slice(-capacity);
    this.checking += accepted.length;
    this.tail = this.tail.then(async () => {
      for (const file of accepted) {
        try {
          const duplicate = await sameContents(file, this.files);
          if (duplicate && this.files.includes(duplicate)) {
            this.issues = [...this.issues, `${file.name} duplicates ${duplicate.name} in the queue`].slice(-capacity);
          } else {
            this.files = [...this.files, file];
          }
        } catch {
          this.issues = [...this.issues, `Could not read ${file.name}. Browse for it again.`].slice(-capacity);
        } finally {
          this.checking--;
        }
      }
    });
    return this.tail;
  }

  remove(file: File) {
    this.files = this.files.filter(other => other !== file);
  }

  advance(hash: string) {
    if (hash !== this.continueAfter) return false;
    this.continueAfter = '';
    return this.files.length > 0;
  }
}
