import { describe, expect, it } from 'vitest';
import { callsUnsupported } from '../src/lib/calls/support';

/** The page tells a person who is in the Linux webview (WebKitGTK) to open the room in a browser, and nobody else. */
const check = (userAgent: string, webrtc = true) => callsUnsupported(userAgent, webrtc);

describe('where calls are offered', () => {
  it('refuses the Linux webview, which has WebKit in its name and no Chrome or Firefox', () => {
    expect(check('Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15')).toMatch(/Open the room in your web browser/);
  });

  it('accepts Chrome and Firefox on Linux, and WebView2 on Windows and WebKit on macOS', () => {
    for (const ua of [
      'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36',
      'Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0',
      'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0',
      'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15'
    ]) {
      expect(check(ua), ua).toBeNull();
    }
  });

  it('says so when the page has no camera API at all', () => {
    expect(check('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36', false)).toMatch(/cannot make calls/);
  });
});
