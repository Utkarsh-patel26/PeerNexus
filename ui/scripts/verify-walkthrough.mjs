import assert from 'node:assert/strict';
import { launch, newPage, open, serve, themes } from './lib.mjs';

const server = await serve();
const browser = await launch();
try {
  const { page } = await newPage(browser);
  const button = name => page.getByRole('button', { name, exact: true });
  const route = hash => page.evaluate(hash => location.hash = hash, hash);
  await open(page, server.base, themes[0], 'setup');
  const setup = await page.locator('.setup').innerText();
  await page.getByLabel('Download folder').fill('D:/Example/Downloads');
  await button('Start using PeerNexus').click();
  await page.waitForFunction(() => location.hash === '#/dashboard');
  assert.equal(await page.evaluate(() => localStorage.getItem('peernexus.setup')), 'done');

  await open(page, server.base, themes[0], 'empty-torrents');
  const emptyActions = await page.locator('.empty a[href="#/add"]').count();
  await page.getByRole('link', { name: 'Add torrent', exact: true }).click();
  await page.locator('#lnk').fill('magnet:?xt=urn:btih:' + 'c'.repeat(40) + '&dn=Example-film');
  await button('Choose files').click();
  await button('Start download').click();
  await page.waitForFunction(() => location.hash.endsWith('/overview'));
  const overview = await page.evaluate(() => location.hash);
  await page.evaluate(() => {
    const client = window.__peernexus.client;
    const post = client.post.bind(client);
    window.posts = [];
    client.post = (url, ...args) => { window.posts.push(url); return post(url, ...args); };
  });
  await button('Open folder').click();
  assert.ok(await page.evaluate(() => window.posts.some(url => url.endsWith('/reveal'))));
  await button('Watch while it downloads').click();
  await page.waitForFunction(() => location.hash === '#/player');
  await route('#/shares');
  await page.locator('#share-path').fill('D:/Example/Travel');
  await button('Create the link').click();
  await page.getByText('Sharing Travel', { exact: true }).waitFor();
  await route(overview);
  await button('Pause').click();
  await button('Resume').click();
  await button('Pause').waitFor();
  await open(page, server.base, themes[0], 'offline');
  await button('Try now').waitFor();
  await page.evaluate(() => { window.__peernexus.picked.demo.connected = true; });
  await button('Try now').click();
  await page.waitForFunction(() => window.__peernexus.connection === 'online');
  assert.equal(emptyActions, 1, 'empty screen offers identical Add routes');
  assert.doesNotMatch(setup, /4\s*[^a-z]+Other computers/i, 'three setup steps show four numbered panels');
  console.log('Setup, download, reveal request, playback, share, pause, resume and reconnect passed');
} finally {
  await browser.close();
  server.close();
}
