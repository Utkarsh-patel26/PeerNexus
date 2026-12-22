/**
 * Send one value at a time and keep only the newest one that waits: a slow engine never gets a queue of places that nobody
 * wants any more, and requests cannot overtake each other on the way. Resolves true for the call that saw the last one off.
 */
export function latestOnly<T>(send: (value: T) => Promise<unknown>): (value: T) => Promise<boolean> {
  let waiting: { value: T } | null = null;
  let busy = false;
  return async (value) => {
    waiting = { value };
    if (busy) return false;
    busy = true;
    try {
      while (waiting) {
        const next: { value: T } = waiting;
        waiting = null;
        await send(next.value);
      }
    } finally {
      busy = false;
    }
    return true;
  };
}

/** Tells answers that are still news from those that were asked for before the last command began or ended. */
export class Freshness {
  private commands = 0;
  /** For a question that changes nothing. */
  ask(): () => boolean {
    const asked = this.commands;
    return () => asked === this.commands;
  }
  /** For a command: its answer counts unless a newer command was given; what was asked meanwhile no longer does. */
  command(): () => boolean {
    const mine = ++this.commands;
    return () => {
      if (mine !== this.commands) return false;
      this.commands++;
      return true;
    };
  }
}
