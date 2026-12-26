// Tests the website's setup helper (docs/set-up-sharing.md). Run: node --test scripts/setup_page_test.mjs
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { appliesTo, checkWanIp, configName, looksLikeVpn, messageToShow, methodFor, WAN_ADVICE } from '../docs/setup-logic.mjs';

const read = (path) => readFileSync(new URL(`../docs/${path}`, import.meta.url), 'utf8');

test('a router only works with the same public address', () => {
  assert.equal(checkWanIp(' 203.0.113.5 ', '203.0.113.5'), 'public');
  assert.equal(checkWanIp('198.51.100.7', '203.0.113.5'), 'different');
  assert.equal(checkWanIp('203.0.113.5', null), 'unknown');
});

test('CGNAT and home addresses are told apart, at the edges of their ranges', () => {
  for (const ip of ['100.64.0.1', '100.127.255.254']) assert.equal(checkWanIp(ip, '203.0.113.5'), 'cgnat');
  for (const ip of ['100.63.0.1', '100.128.0.1', '172.15.0.1', '172.32.0.1']) assert.equal(checkWanIp(ip, '203.0.113.5'), 'different');
  for (const ip of ['192.168.1.2', '10.0.0.2', '172.16.0.1', '172.31.0.1']) assert.equal(checkWanIp(ip, null), 'behind-router');
});

test('a router that can\'t be reached sends the visitor to an always-on device, not to another address', () => {
  for (const result of ['cgnat', 'behind-router', 'different']) assert.match(WAN_ADVICE[result], /always-on device above/, result);
  // The outer router's address would match, but it would still have to forward connections to this one.
  assert.doesNotMatch(WAN_ADVICE['behind-router'], /WAN IP|Enter/);
});

test('anything but an IPv4 address is refused', () => {
  for (const text of ['', '1.2.3', '1.2.3.256', '2001:db8::1', 'hello', '1.2.3.4.5']) assert.equal(checkWanIp(text, '203.0.113.5'), 'invalid');
});

test('a connection hours away looks like a VPN, and a nearby one does not', () => {
  const winter = new Date('2026-12-26T12:00:00Z');
  assert.equal(looksLikeVpn('America/New_York', 'Europe/London', winter), true);
  assert.equal(looksLikeVpn('America/Chicago', 'America/New_York', winter), false);
  assert.equal(looksLikeVpn('Australia/Sydney', 'Australia/Sydney', winter), false);
  assert.equal(looksLikeVpn('Pacific/Kiritimati', 'Pacific/Pago_Pago', winter), true);
  assert.equal(looksLikeVpn(undefined, 'Europe/London', winter), false);
  assert.equal(looksLikeVpn('Not/AZone', 'Europe/London', winter), false);
});

test('files are named the way Tellyport reads them', () => {
  assert.equal(configName('US', 'Boston'), 'us-boston-1');
  assert.equal(configName('GB', 'London'), 'uk-london-1');
  assert.equal(configName('CH', 'Zürich'), 'ch-zurich-1');
  assert.equal(configName('US', "Coeur d'Alene"), 'us-coeur-d-alene-1');
  assert.equal(configName('NO', 'Tromsø'), 'no-tromso-1');
  assert.equal(configName('PL', 'Łódź'), 'pl-lodz-1');
});

test('no file name is offered when Tellyport would read it as the country\'s biggest city', () => {
  for (const [country, city] of [['JP', '大阪'], ['JP', '大阪 Osaka'], ['EG', '6th of October City'], ['US', ''], ['US', '-'], ['', 'Boston']]) {
    assert.equal(configName(country, city), null, `${country} ${city}`);
  }
});

test('a message the visitor changed is kept, such as with their link in it', () => {
  assert.equal(messageToShow('In Boston: ', 'In Boston: ', 'In Salem: '), 'In Salem: ');
  assert.equal(messageToShow('In Boston: https://example.com/x', 'In Boston: ', 'In Salem: '), 'In Boston: https://example.com/x');
  assert.equal(messageToShow('', 'In Boston: ', 'In Salem: '), 'In Salem: ');
});

test('each device sees its own bullets of the guide', () => {
  assert.equal(appliesTo('Apple TV: make it a home hub', 'appletv'), true);
  assert.equal(appliesTo('Apple TV: make it a home hub', 'linux'), false);
  assert.equal(appliesTo('Computers: turn off sleep', 'linux'), true);
  assert.equal(appliesTo('Choose Disable key expiry.', 'linux'), true);
});

test('every device on the page has a way to share, apart from none', () => {
  const devices = [...read('set-up-sharing.md').matchAll(/name="device" value="(\w+)"/g)].map((match) => match[1]);
  assert.equal(devices.length, 7);
  assert.deepEqual(devices.filter((device) => methodFor(device) === 'none'), ['none']);
});

test('the guide still has each heading and bullet the page takes from it, once', () => {
  const guide = read('share-an-exit-node.md');
  const headings = [...read('set-up-sharing.md').matchAll(/split: "([^"]+)"/g)].map((match) => match[1]);
  assert.equal(headings.length, 11);
  for (const heading of headings) assert.equal(guide.split(`\n${heading}\n`).length, 2, heading);
  for (const heading of headings) assert.equal(guide.split(heading).length, 2, `${heading} appears elsewhere`);
  for (const label of ['Apple TV:', 'Windows or Mac:', 'Linux or Raspberry Pi:', 'Computers:']) assert.ok(guide.includes(`- **${label}**`), label);
});
