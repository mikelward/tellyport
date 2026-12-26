// The decisions behind set-up-sharing.md, kept apart from the page so scripts/setup_page_test.mjs can test them.

/** The four numbers of an IPv4 address, or null if [text] isn't one. */
export function parseIpv4(text) {
  const parts = String(text ?? '').trim().split('.');
  if (parts.length !== 4 || !parts.every((part) => /^\d{1,3}$/.test(part))) return null;
  const numbers = parts.map(Number);
  return numbers.every((n) => n <= 255) ? numbers : null;
}

/**
 * What the router's own internet address says about WireGuard:
 * 'public', 'cgnat', 'behind-router', 'different', 'unknown' (no public address to compare) or
 * 'invalid' (not an IPv4 address).
 */
export function checkWanIp(wanText, publicText) {
  const wan = parseIpv4(wanText);
  if (!wan) return 'invalid';
  const [a, b] = wan;
  if (a === 100 && b >= 64 && b <= 127) return 'cgnat';
  if (a === 10 || (a === 192 && b === 168) || (a === 172 && b >= 16 && b <= 31)) return 'behind-router';
  const found = parseIpv4(publicText);
  if (!found) return 'unknown';
  return wan.join('.') === found.join('.') ? 'public' : 'different';
}

/** What to tell the visitor about each result of [checkWanIp]. */
export const WAN_ADVICE = {
  public: 'You have a public IP address, so your router will work.',
  cgnat: 'Your provider makes customers share an address (CGNAT), so your router won’t work. Choose an always-on device above instead, or ask your provider for a public IP address.',
  'behind-router': 'Your router is probably plugged into another one, such as your provider’s, so your friend couldn’t reach it. Choose an always-on device above instead.',
  different: 'That doesn’t match your public address. Check for a typing mistake and that any VPN is off. If it’s still different, choose an always-on device above.',
  unknown: 'We couldn’t look up your public address. Open ipv4.icanhazip.com: if it shows the same address, your router will work.',
  invalid: 'Enter four numbers with dots, such as 203.0.113.5.',
};

/** Minutes [timeZone] is ahead of UTC at [date], or null if the browser doesn't know it. */
export function utcOffsetMinutes(timeZone, date) {
  try {
    const parts = new Intl.DateTimeFormat('en-US', {
      timeZone, hourCycle: 'h23', year: 'numeric', month: 'numeric', day: 'numeric', hour: 'numeric', minute: 'numeric',
    }).formatToParts(date);
    const get = (type) => Number(parts.find((part) => part.type === type).value);
    const local = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour'), get('minute'));
    return Math.round((local - Math.floor(date.getTime() / 60000) * 60000) / 60000);
  } catch (error) {
    console.debug('Unknown time zone', error);
    return null;
  }
}

/** Whether the connection seems to come out far from this device, as it does through a VPN. */
export function looksLikeVpn(connectionTimeZone, deviceTimeZone, date) {
  if (!connectionTimeZone || !deviceTimeZone) return false;
  const connection = utcOffsetMinutes(connectionTimeZone, date);
  const device = utcOffsetMinutes(deviceTimeZone, date);
  if (connection === null || device === null) return false;
  return Math.abs(connection - device) >= 120;
}

/** Latin letters that aren't a plain letter plus an accent. */
const PLAIN_LETTERS = { ß: 'ss', æ: 'ae', œ: 'oe', ø: 'o', ł: 'l', đ: 'd', ð: 'd', þ: 'th', ı: 'i' };

/**
 * A name for the WireGuard client and its file that Tellyport can place, such as us-boston-1.
 * Null if the city can't be written in plain letters: Tellyport takes a name without a city, or
 * with a number right after the country, to be the country's biggest city.
 */
export function configName(countryCode, city) {
  if (!countryCode) return null;
  const country = countryCode === 'GB' ? 'uk' : countryCode.toLowerCase();
  const plain = String(city ?? '').toLowerCase().normalize('NFD').replace(/\p{M}/gu, '')
    .replace(/[^a-z]/g, (letter) => PLAIN_LETTERS[letter] ?? letter);
  if (/(?![a-z])\p{L}/u.test(plain)) return null;
  const place = plain.replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '');
  return /^[a-z]+(-|$)/.test(place) ? `${country}-${place}-1` : null;
}

/** The message to show: the new suggestion, unless the visitor has changed the last one. */
export function messageToShow(current, lastSuggested, suggested) {
  return current === '' || current === lastSuggested ? suggested : current;
}

/** Which kind of sharing a device uses: 'wireguard', 'tailscale' or 'none'. */
export function methodFor(device) {
  if (['unifi', 'glinet', 'router'].includes(device)) return 'wireguard';
  if (['appletv', 'computer', 'linux'].includes(device)) return 'tailscale';
  return 'none';
}

/** The guide's bullets that start with one of these are only for that device. */
const DEVICE_LABELS = {
  'Apple TV:': ['appletv'],
  'Windows or Mac:': ['computer'],
  'Linux or Raspberry Pi:': ['linux'],
  'Computers:': ['computer', 'linux'],
};

/** Whether a bullet of the guide, such as "Apple TV: make it a home hub", applies to [device]. */
export function appliesTo(bulletText, device) {
  const label = Object.keys(DEVICE_LABELS).find((name) => bulletText.trim().startsWith(name));
  return !label || DEVICE_LABELS[label].includes(device);
}
