// Runs set-up-sharing.md. Nothing the visitor enters is sent or saved.
import { appliesTo, checkWanIp, configName, looksLikeVpn, messageToShow, methodFor, parseIpv4, WAN_ADVICE } from './setup-logic.mjs';

const COUNTRIES = ('AD AE AF AG AI AL AM AO AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BW BY BZ '
  + 'CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG ER ES ET FI FJ FK FM FO FR GA GB GD GE '
  + 'GF GG GH GI GL GM GN GP GQ GR GT GU GW GY HK HN HR HT HU ID IE IL IM IN IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP KR KW '
  + 'KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV MW MX MY MZ NA NC NE NF NG '
  + 'NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PR PS PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SK SL SM SN SO SR '
  + 'SS ST SV SX SY SZ TC TD TG TH TJ TL TM TN TO TR TT TV TW TZ UA UG US UY UZ VA VC VE VG VI VN VU WF WS XK YE YT ZA ZM ZW').split(' ');
const names = new Intl.DisplayNames(['en'], { type: 'region' });
const $ = (id) => document.getElementById(id);
const show = (id, shown) => { $(id).hidden = !shown; };

let publicIp = null;
let lookingUp = true;
let suggestedMessage = '';
let device = null;
let wan = null;

async function get(url) {
  const response = await fetch(url, { signal: AbortSignal.timeout(8000), referrerPolicy: 'no-referrer' });
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  return response;
}

async function findPublicIp(seen) {
  if (parseIpv4(seen)) return seen;
  try {
    const text = (await (await get('https://ipv4.icanhazip.com')).text()).trim();
    return parseIpv4(text) ? text : null;
  } catch (error) {
    console.warn('Address lookup failed', error);
    return null;
  }
}

async function findPlace() {
  let found = {};
  try {
    found = await (await get('https://api.country.is/?fields=city,asn,location')).json();
  } catch (error) {
    console.warn('Location lookup failed', error);
  }
  // Leave anything the visitor has already filled in.
  if (COUNTRIES.includes(found.country) && !$('country').value && !$('city').value) {
    $('country').value = found.country;
    $('city').value = found.city ?? '';
  }
  const place = [found.city, found.country && names.of(found.country)].filter(Boolean).join(', ');
  $('place').textContent = place ? `You seem to be in ${place}. Change it below if that’s wrong.` : 'We couldn’t tell where you are. Enter it below.';
  const deviceZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  show('vpn-warning', looksLikeVpn(found.location?.time_zone, deviceZone, new Date()));
  update();
  publicIp = await findPublicIp(found.ip);
  lookingUp = false;
  $('public-ip').textContent = publicIp ? `Your public address is ${publicIp}.` : '';
  update();
}

function update() {
  const method = methodFor(device);
  const checked = method === 'wireguard' && wan !== null ? checkWanIp(wan, publicIp) : null;
  const waiting = checked === 'unknown' && lookingUp;
  const result = waiting ? null : checked;
  $('wan-result').textContent = waiting ? 'Looking up your public address…' : result ? WAN_ADVICE[result] : '';
  const ready = method === 'tailscale' || result === 'public' || result === 'unknown';
  show('wan-check', method === 'wireguard');
  show('steps', ready);
  for (const id of ['unifi', 'glinet', 'router']) show(`steps-${id}`, ready && device === id);
  show('steps-file', ready && method === 'wireguard');
  show('steps-tailscale', ready && method === 'tailscale');
  show('nothing', device === 'none');
  for (const item of $('steps-tailscale').querySelectorAll('li li')) item.hidden = !appliesTo(item.textContent, device);

  const country = $('country').value;
  const city = $('city').value.trim();
  const place = [city, country && names.of(country)].filter(Boolean).join(', ');
  const name = configName(country, city);
  show('name-hint', name !== null);
  show('no-name-hint', name === null);
  $('config-name').textContent = name ?? '';
  show('send', ready || device === 'none');
  const message = device === 'none'
    ? `I'd like to share my connection${place ? ` in ${place}` : ''}, but I don't have a suitable device.`
    : method === 'wireguard'
      ? `Here's the WireGuard file for my connection${place ? ` in ${place}` : ''}.`
      : `Here's the Tailscale link for my connection${place ? ` in ${place}` : ''}: `;
  $('message').value = messageToShow($('message').value, suggestedMessage, message);
  suggestedMessage = message;
}

for (const code of COUNTRIES.sort((a, b) => names.of(a).localeCompare(names.of(b)))) $('country').add(new Option(names.of(code), code));
$('country').addEventListener('change', update);
$('city').addEventListener('input', update);
for (const input of document.querySelectorAll('input[name=device]')) {
  input.checked = false;
  input.addEventListener('change', () => { device = input.value; update(); });
}
$('wan').addEventListener('input', () => { wan = null; update(); });
$('wan-form').addEventListener('submit', (event) => {
  event.preventDefault();
  wan = $('wan').value;
  update();
});
$('copy').addEventListener('click', async () => {
  try {
    await navigator.clipboard.writeText($('message').value);
    $('copied').textContent = 'Copied';
  } catch (error) {
    console.warn('Copy failed', error);
    $('message').select();
    $('copied').textContent = 'Press Ctrl+C or Cmd+C to copy.';
  }
});
show('helper', true);
update();
findPlace();
