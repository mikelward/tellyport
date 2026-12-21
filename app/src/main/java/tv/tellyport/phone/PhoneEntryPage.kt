package tv.tellyport.phone

/** The one page the phone sees: a key field, a backup box and a file picker for configs. */
internal object PhoneEntryPage {
    fun html(token: String): String = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="referrer" content="no-referrer">
<title>Send to Tellyport</title>
<style>
  body { font-family: system-ui, sans-serif; background: #0b0f19; color: #e5e7eb; margin: 0; padding: 16px; }
  main { max-width: 520px; margin: 0 auto; }
  h1 { font-size: 22px; margin: 8px 0 16px; }
  label { display: block; font-weight: 600; margin: 16px 0 4px; }
  p.hint { color: #9ca3af; font-size: 14px; margin: 4px 0 8px; }
  a { color: #93c5fd; }
  input[type=text], textarea { width: 100%; box-sizing: border-box; padding: 12px; border-radius: 12px;
    border: 1px solid #2a3956; background: #131a2a; color: #e5e7eb; font-size: 16px; }
  textarea { min-height: 96px; }
  button { margin-top: 20px; width: 100%; padding: 14px; border: 0; border-radius: 12px;
    background: #38bdf8; color: #062033; font-size: 17px; font-weight: 600; }
  #result { margin-top: 16px; white-space: pre-wrap; }
</style>
</head>
<body>
<main>
<h1>Send to Tellyport</h1>
<form id="form">
  <label for="wgKey">WG Tunnel key</label>
  <p class="hint">From Remote app control in WG Tunnel's settings.</p>
  <input type="text" id="wgKey" autocomplete="off" autocapitalize="off" spellcheck="false">

  <label for="configs">WireGuard configs</label>
  <p class="hint">.conf files or a .zip archive (for example from Mullvad). From a zip of more, the TV keeps ${PhoneSubmission.MAX_CONFIGS}, spread across cities. Sent to the TV to copy into WG Tunnel and saved to Downloads.</p>
  <input type="file" id="configs" accept=".conf,.zip" multiple>

  <label for="backup">Profile backup</label>
  <p class="hint">Replaces the TV's profiles. You'll confirm on the TV.</p>
  <textarea id="backup" autocapitalize="off" spellcheck="false"></textarea>

  <button type="submit">Send to TV</button>
</form>
<div id="result" role="status"></div>
<p class="hint"><a href="/$token/report" download>Download a bug report</a> to send to the developer.</p>
</main>
<script>
  const form = document.getElementById('form');
  const result = document.getElementById('result');
  function readFile(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      const isZip = file.name.toLowerCase().endsWith('.zip');
      reader.onload = () => {
        if (isZip) {
          const dataUrl = String(reader.result || '');
          const comma = dataUrl.indexOf(',');
          resolve({ name: file.name, zipBase64: comma >= 0 ? dataUrl.slice(comma + 1) : '' });
        } else {
          resolve({ name: file.name, text: reader.result });
        }
      };
      reader.onerror = () => reject(reader.error);
      if (isZip) {
        reader.readAsDataURL(file);
      } else {
        reader.readAsText(file);
      }
    });
  }
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    result.textContent = 'Sending…';
    try {
      const files = Array.from(document.getElementById('configs').files);
      const body = {
        wgKey: document.getElementById('wgKey').value,
        backup: document.getElementById('backup').value,
        configs: await Promise.all(files.map(readFile))
      };
      const response = await fetch('/$token/submit', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body)
      });
      const text = await response.text();
      const isJson = (response.headers.get('Content-Type') || '').includes('application/json');
      const reply = isJson ? JSON.parse(text) : { message: text, accepted: [] };
      result.textContent = reply.message;
      // Clear only what the TV kept, so anything it turned down can be fixed and sent again.
      for (const field of reply.accepted) document.getElementById(field).value = '';
    } catch (error) {
      result.textContent = "Couldn't reach the TV. Is Setup still showing the code?";
    }
  });
</script>
</body>
</html>
""".trimIndent()
}
