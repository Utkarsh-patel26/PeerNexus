import { expect, test, vi } from 'vitest';
import { ChatDraft, RoomDrafts } from '../src/lib/chatDraft.svelte';

test('an unresolved send blocks resubmission and never clears newer typing', async () => {
  const draft = new ChatDraft();
  let finish!: () => void;
  const post = vi.fn(() => new Promise<void>(resolve => { finish = resolve; }));
  draft.edit('first');
  const pending = draft.send(post);
  draft.edit('second');
  await draft.send(post);
  expect(post).toHaveBeenCalledTimes(1);
  expect(draft.sending).toBe(true);
  finish();
  await pending;
  expect(draft.text).toBe('second');
  expect(draft.sending).toBe(false);
});

test('a disconnect restores untouched input and retry uses the original identity', async () => {
  const draft = new ChatDraft();
  draft.edit('hello');
  const post = vi.fn().mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce({});
  await draft.send(post);
  expect(draft.text).toBe('hello');
  expect(draft.error).toBe('offline');
  await draft.send(post, true);
  expect(post.mock.calls[1]).toEqual(post.mock.calls[0]);
  expect(draft.text).toBe('');
  expect(draft.failed).toBeNull();
});

test('late failure and retry stay in the original room without replacing another draft', async () => {
  const rooms = new RoomDrafts();
  const a = rooms.forRoom('a');
  let reject!: (e: Error) => void;
  a.edit('sent');
  const pending = a.send(() => new Promise((_, fail) => { reject = fail; }));
  a.edit('new');
  const b = rooms.forRoom('b');
  expect(b.text).toBe('');
  b.edit('private');
  reject(new Error('offline'));
  await pending;
  expect(rooms.forRoom('a').failed?.text).toBe('sent');
  expect(a.text).toBe('new');
  await a.send(async () => {}, true);
  expect(a.text).toBe('new');
  expect(b.text).toBe('private');
  expect(b.failed).toBeNull();
});

test('deleting newer input is an edit and dismissing a failure allows another send', async () => {
  const draft = new ChatDraft();
  draft.edit('old');
  const pending = draft.send(async () => { throw new Error('offline'); });
  draft.edit('temporary');
  draft.edit('');
  await pending;
  expect(draft.text).toBe('');
  expect(draft.failed?.text).toBe('old');
  draft.dismiss();
  draft.edit('new');
  const send = vi.fn().mockResolvedValue({});
  await draft.send(send);
  expect(send).toHaveBeenCalledWith(expect.objectContaining({ text: 'new' }));
});
