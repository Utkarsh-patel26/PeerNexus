// Which browser the end-to-end scripts drive: E2E_BROWSER=chromium (default: the installed Edge or Chrome), firefox or webkit
// (the engines Playwright brings; install them with `npx playwright-core install firefox webkit`).
// Firefox gets fake cameras and microphones through its preferences, WebKit (the engine of Safari, the closest thing to it
// that runs on a CI machine) through Playwright's own mock devices.
import { chromium, firefox, webkit } from 'playwright-core';

export const browserName = process.env.E2E_BROWSER ?? 'chromium';

export async function launchBrowser() {
  if (browserName === 'firefox') {
    return firefox.launch({
      headless: true,
      firefoxUserPrefs: {
        'media.navigator.streams.fake': true,
        'media.navigator.permission.disabled': true,
        'media.autoplay.default': 0,
        'media.autoplay.blocking_policy': 0,
        // two browsers on one computer find each other on the loopback
        'media.peerconnection.ice.loopback': true,
        'media.peerconnection.ice.obfuscate_host_addresses': false
      }
    });
  }
  if (browserName === 'webkit') return webkit.launch({ headless: true });
  const args = ['--use-fake-device-for-media-stream', '--use-fake-ui-for-media-stream', '--autoplay-policy=no-user-gesture-required'];
  return chromium.launch({ channel: process.env.E2E_CHANNEL ?? 'msedge', headless: true, args })
    .catch(() => chromium.launch({ channel: 'chrome', headless: true, args }))
    .catch(() => chromium.launch({ headless: true, args }));
}

/** The permissions a context may be given: Firefox has no permission switches for the camera (its preference says yes). */
export function mediaPermissions() {
  return browserName === 'firefox' ? [] : ['camera', 'microphone'];
}

/** The waits of the call tests are longer in the engines Playwright brings: on a CI machine with two cores three of them
 *  decoding and encoding video leave a window little time for its own page. */
export const patience = browserName === 'chromium' ? 1 : 3;
