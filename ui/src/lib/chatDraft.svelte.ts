type Submission = { text: string; messageId: string };
type Deliver = (message: Submission) => Promise<unknown>;

// Keep one unresolved submission separate from whatever the user types next.
export class ChatDraft {
  text = $state('');
  sending = $state(false);
  failed = $state.raw<Submission | null>(null);
  error = $state('');
  private revision = 0;

  edit(value: string) {
    this.text = value;
    this.revision++;
  }

  dismiss() {
    this.failed = null;
    this.error = '';
  }

  async send(deliver: Deliver, retry = false) {
    if (this.sending || (retry && !this.failed)) return;
    if (!retry && (!this.text.trim() || (this.failed && this.text !== this.failed.text))) return;
    const message = this.failed ?? {
      text: this.text,
      messageId: Array.from(crypto.getRandomValues(new Uint8Array(16)), b => b.toString(16).padStart(2, '0')).join('')
    };
    const revision = this.revision;
    const ownsInput = this.text === message.text;
    if (ownsInput) this.text = '';
    this.sending = true;
    this.dismiss();
    try {
      await deliver(message);
    } catch (error) {
      if (ownsInput && this.revision === revision) this.text = message.text;
      this.failed = message;
      this.error = error instanceof Error ? error.message : 'Send failed.';
    } finally {
      this.sending = false;
    }
  }
}

/** No chat text is saved to disk. Navigation can remount the party screen. */
export class RoomDrafts {
  private drafts = new Map<string, ChatDraft>();

  forRoom(id: string) {
    const draft = this.drafts.get(id) ?? new ChatDraft();
    this.drafts.delete(id);
    this.drafts.set(id, draft);
    if (this.drafts.size > 16) this.drafts.delete(this.drafts.keys().next().value!);
    return draft;
  }
}
