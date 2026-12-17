/** Why calls cannot work in this window, or null. The Linux webview (WebKitGTK) has WebKit in its name and no Chrome or Firefox. */
export function callsUnsupported(userAgent: string, hasWebRtc: boolean): string | null {
  if (!hasWebRtc) {
    return 'This browser cannot make calls. Open the room in a recent Chrome, Edge, Firefox or Safari.';
  }
  if (/Linux/.test(userAgent) && /WebKit/.test(userAgent) && !/Chrome|Chromium|Firefox/.test(userAgent)) {
    return 'Calls do not work well in this window on Linux. Open the room in your web browser instead.';
  }
  return null;
}
