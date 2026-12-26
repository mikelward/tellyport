package tv.tellyport.phone

/** What the phone page asks for. */
enum class PhoneEntryFor {
    /** Settings' page: everything the phone can send. */
    EVERYTHING,

    /** A Mullvad account number, to sign in from the profile editor. */
    MULLVAD,

    /** A NordVPN access token, to sign in from the profile editor. */
    NORDVPN,

    /** WireGuard configs for the profile open in the editor, whatever country their names say. */
    PROFILE_CONFIGS
}

/**
 * The one page the phone sees: Mullvad and NordVPN sign-in fields, a backup box and a file picker
 * for configs, plus downloads and the adb commands Setup still needs. The profile editor's pages
 * ask only for what it needs ([PhoneEntryFor]).
 */
internal object PhoneEntryPage {
    fun html(token: String, adbCommands: List<String> = emptyList(), pageFor: PhoneEntryFor = PhoneEntryFor.EVERYTHING): String = """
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
  h2 { font-size: 18px; margin: 32px 0 8px; }
  pre { background: #131a2a; border: 1px solid #2a3956; border-radius: 12px; padding: 12px;
    white-space: pre-wrap; word-break: break-all; user-select: all; font-size: 14px; }
</style>
</head>
<body>
<main>
<h1>Send to Tellyport</h1>
<form id="form">
${fields(pageFor)}
  <button type="submit">Send to TV</button>
</form>
<div id="result" role="status"></div>
${if (pageFor != PhoneEntryFor.EVERYTHING) "" else downloads(token) + "\n" + adbSection(adbCommands)}
</main>
<script>
  const form = document.getElementById('form');
  const result = document.getElementById('result');
  const backupFile = document.getElementById('backupFile');
  const configsInput = document.getElementById('configs');
  const backupInput = document.getElementById('backup');
  const mullvadInput = document.getElementById('mullvad');
  const nordvpnInput = document.getElementById('nordvpn');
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
  if (backupFile) backupFile.addEventListener('change', async (event) => {
    const file = event.target.files[0];
    if (file) backupInput.value = await file.text();
  });
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    result.textContent = 'Sending…';
    try {
      const files = configsInput ? Array.from(configsInput.files) : [];
      const body = {
        mullvad: mullvadInput ? mullvadInput.value : '',
        nordvpn: nordvpnInput ? nordvpnInput.value : '',
        backup: backupInput ? backupInput.value : '',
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
      for (const field of reply.accepted) {
        const input = document.getElementById(field);
        if (input) input.value = '';
      }
      if (backupFile && reply.accepted.includes('backup')) backupFile.value = '';
    } catch (error) {
      result.textContent = "Couldn't reach the TV. Is it still showing the code?";
    }
  });
</script>
</body>
</html>
""".trimIndent()

    private fun fields(pageFor: PhoneEntryFor): String = when (pageFor) {
        PhoneEntryFor.EVERYTHING -> listOf(
            mullvadField(),
            nordVpnField(),
            configsField("From a zip of more, the TV keeps ${PhoneSubmission.MAX_CONFIGS}, spread across cities, and adds them to the profiles for their countries."),
            backupField()
        ).joinToString("\n\n")
        PhoneEntryFor.MULLVAD -> mullvadField()
        PhoneEntryFor.NORDVPN -> nordVpnField()
        PhoneEntryFor.PROFILE_CONFIGS ->
            configsField("They're added to the profile open on the TV, up to ${PhoneSubmission.MAX_CONFIGS} at a time.")
    }

    private fun mullvadField(): String = """
  <label for="mullvad">Mullvad account number</label>
  <p class="hint">The TV signs in to Mullvad with it and keeps it.</p>
  <input type="text" id="mullvad" inputmode="numeric" autocomplete="off" autocapitalize="off" spellcheck="false">
""".trimIndent()

    private fun nordVpnField(): String = """
  <label for="nordvpn">NordVPN access token</label>
  <p class="hint">Generate one in <a href="https://my.nordaccount.com/dashboard/nordvpn/access-tokens/" target="_blank" rel="noopener noreferrer">Nord Account → Access tokens</a>. The TV fetches its WireGuard key and discards the token.</p>
  <input type="text" id="nordvpn" autocomplete="off" autocapitalize="off" spellcheck="false">
""".trimIndent()

    private fun configsField(whereTheyGo: String): String = """
  <label for="configs">WireGuard configs</label>
  <p class="hint">.conf files or a .zip archive from your VPN provider. $whereTheyGo</p>
  <p class="hint">Get configs: <a href="https://windscribe.com/getconfig/wireguard" target="_blank" rel="noopener noreferrer">Windscribe</a> · <a href="https://account.protonvpn.com/downloads#wireguard-configuration" target="_blank" rel="noopener noreferrer">Proton VPN</a></p>
  <input type="file" id="configs" accept=".conf,.zip" multiple>
""".trimIndent()

    private fun backupField(): String = """
  <label for="backup">Restore a backup</label>
  <p class="hint">Replaces the TV's profiles. You'll confirm on the TV.</p>
  <input type="file" id="backupFile" accept=".json,application/json">
  <textarea id="backup" autocapitalize="off" spellcheck="false" placeholder="Or paste a backup"></textarea>
""".trimIndent()

    private fun downloads(token: String): String = """
<h2>Downloads</h2>
<p class="hint"><a href="/$token/backup" download>Download a backup</a> of your profiles, app choices and friends. Keys aren't included.</p>
<p class="hint"><a href="/$token/report" download>Download a bug report</a> to send to the developer.</p>
""".trimIndent()

    private fun adbSection(commands: List<String>): String {
        if (commands.isEmpty()) return ""
        val blocks = commands.joinToString("\n") { "<pre>${escape(it)}</pre>" }
        return "<h2>adb commands</h2>\n" +
            "<p class=\"hint\">Run these on a computer connected to the TV with adb.</p>\n" + blocks
    }

    private fun escape(text: String): String = text
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
