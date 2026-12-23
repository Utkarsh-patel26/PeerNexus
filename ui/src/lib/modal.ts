/** The sheet lives outside the shell so inert also excludes background controls from the accessibility tree. */
export function modal(sheet: HTMLElement, close: () => void) {
  const opener = document.activeElement;
  const shell = document.querySelector<HTMLElement>('.app, main.setup');
  const inert = shell?.inert ?? false;
  if (shell) shell.inert = true;
  const controls = () => Array.from(sheet.querySelectorAll<HTMLElement>(
    'button:enabled, input:enabled, textarea:enabled, select:enabled, a[href], [tabindex="0"]'
  )).filter(el => el.tabIndex >= 0 && el.getClientRects().length);
  const focus = (el?: HTMLElement) => el?.focus({ preventScroll: true });
  focus(sheet.querySelector<HTMLElement>('textarea, input[type=checkbox]') ?? controls()[0]);
  function key(event: KeyboardEvent) {
    if (event.defaultPrevented || document.querySelector('.paste-menu')) return;
    if (event.key === 'Escape') {
      event.preventDefault();
      close();
    } else if (event.key === 'Tab') {
      const items = controls();
      const first = items[0], last = items.at(-1);
      if (!sheet.contains(document.activeElement) || document.activeElement === (event.shiftKey ? first : last)) {
        event.preventDefault();
        focus(event.shiftKey ? last : first);
      }
    }
  }
  window.addEventListener('keydown', key, true);
  return { destroy() {
    window.removeEventListener('keydown', key, true);
    if (shell) shell.inert = inert;
    if (opener instanceof HTMLElement && opener.isConnected) focus(opener);
  } };
}
