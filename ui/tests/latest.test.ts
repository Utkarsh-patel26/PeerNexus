import { describe, expect, it } from 'vitest';
import { Freshness, latestOnly } from '../src/lib/latest';

describe('seeking', () => {
  it('sends the first place and then only the newest of those chosen meanwhile', async () => {
    const sent: number[] = [];
    const answers: (() => void)[] = [];
    const seek = latestOnly<number>((minute) => { sent.push(minute); return new Promise<void>((done) => answers.push(done)); });
    const calls = [10, 60, 65, 90, 120, 10].map(seek);
    expect(sent).toEqual([10]);
    answers[0]();
    await new Promise((r) => setTimeout(r));
    expect(sent).toEqual([10, 10]);
    answers[1]();
    expect(await Promise.all(calls)).toEqual([true, false, false, false, false, false]);
  });

  it('goes on after a failure', async () => {
    let fail = true;
    const seek = latestOnly<number>(async () => { if (fail) throw new Error('away'); });
    await expect(seek(1)).rejects.toThrow('away');
    fail = false;
    expect(await seek(2)).toBe(true);
  });

  it('drops answers that a newer command has overtaken', () => {
    const fresh = new Freshness();
    const before = fresh.ask();
    const seek = fresh.command();
    const during = fresh.ask();
    expect(before()).toBe(false);
    const pause = fresh.command();
    expect(pause()).toBe(true); // the answers come back in the other order
    expect(seek()).toBe(false);
    expect(during()).toBe(false);
    expect(fresh.ask()()).toBe(true);
  });
});
