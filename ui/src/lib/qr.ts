import qrcode from 'qrcode-generator';

/** A sample share link, short enough for a 49-module code that scans from a screen. */
export const SAMPLE_LINK = 'peernexus://s/7r46ftl7js6hnqcokre3534jwfucgnix#k=a1c9d4e07b2f&p=203.0.113.17:51000';

/** The modules of a QR code (true = dark), error-correction level M. */
export function qrModules(text: string): boolean[][] {
  const qr = qrcode(0, 'M');
  qr.addData(text, 'Byte');
  qr.make();
  const n = qr.getModuleCount();
  return Array.from({ length: n }, (_, y) => Array.from({ length: n }, (_, x) => qr.isDark(y, x)));
}
