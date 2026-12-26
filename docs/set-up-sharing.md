---
title: Set up sharing
description: Get the steps for sharing your home internet connection with a friend or relative.
---
{%- comment -%} The steps come from share-an-exit-node.md, by heading, so there's one copy of them. {%- endcomment -%}
{%- capture guide -%}{%- include_relative share-an-exit-node.md -%}{%- endcapture -%}
{%- assign before = guide | split: "## Before you start" | last | split: "## Pick a way to share" | first -%}
{%- assign nothing = guide | split: "### Nothing suitable at home?" | last | split: "## Share from your router (WireGuard)" | first -%}
{%- assign unifi = guide | split: "### UniFi" | last | split: "### GL.iNet" | first -%}
{%- assign glinet = guide | split: "### GL.iNet" | last | split: "### Send your friend a file" | first -%}
{%- assign file = guide | split: "### Send your friend a file" | last | split: "## Share from an always-on device (Tailscale)" | first -%}
{%- assign tailscale = guide | split: "## Share from an always-on device (Tailscale)" | last -%}

<style>
  [hidden] { display: none !important; }
  .choices label { display: block; padding: 8px 0; }
  .field { display: block; margin: 8px 0; }
  .field input, .field select, #message { font: inherit; padding: 8px; width: 100%; max-width: 400px; box-sizing: border-box; }
  #helper button { font: inherit; padding: 8px 16px; }
  .notice { padding: 8px 16px; border-left: 4px solid #bf8700; background: #fff8c5; }
</style>

# Set up sharing

Get the steps for sharing your home internet connection with a friend or relative. Do this on your
home Wi-Fi, with any VPN turned off.

<noscript><p>This page needs JavaScript. <a href="share-an-exit-node.html">Read the full guide</a> instead.</p></noscript>

<div id="helper" markdown="1" hidden>

## Before you start
{{ before }}

## 1. Where are you?

<p id="place" role="status">Looking up where you are…</p>
<p id="vpn-warning" class="notice" hidden>You may be using a VPN, as your connection seems to be far from here. Turn it off and reload this page.</p>
<label class="field">Country<br><select id="country" autocomplete="off"><option value=""></option></select></label>
<label class="field">City<br><input id="city" autocomplete="off"></label>

## 2. What do you have at home?

<fieldset class="choices" style="border: 0; padding: 0; margin: 0">
<legend>Pick the first one you have.</legend>
<label><input type="radio" name="device" value="unifi"> UniFi gateway, such as a Dream Machine or Cloud Gateway</label>
<label><input type="radio" name="device" value="glinet"> GL.iNet router, as your main router</label>
<label><input type="radio" name="device" value="appletv"> Apple TV</label>
<label><input type="radio" name="device" value="linux"> Raspberry Pi or Linux home server that’s always on</label>
<label><input type="radio" name="device" value="computer"> Windows PC or Mac that’s always on</label>
<label><input type="radio" name="device" value="router"> Another router with a WireGuard server</label>
<label><input type="radio" name="device" value="none"> None of these, or not sure</label>
</fieldset>

<div id="wan-check" markdown="1" hidden>

## 3. Check your router’s address

In your router’s admin page or app, find its internet address, often called **WAN IP**.

<form id="wan-form">
<label class="field">WAN IP<br><input id="wan" inputmode="decimal" autocomplete="off"></label>
<button type="submit">Check</button>
</form>
<p id="public-ip"></p>
<p id="wan-result" role="status"></p>
</div>

<div id="nothing" markdown="1" hidden>

## You’d need a small device
{{ nothing }}
</div>

<div id="steps" markdown="1" hidden>

## Set it up

<div id="steps-unifi" markdown="1" hidden>
{{ unifi }}
</div>
<div id="steps-glinet" markdown="1" hidden>
{{ glinet }}
</div>
<div id="steps-router" markdown="1" hidden>
In your router’s settings, turn on its WireGuard server, and block it from your home network.
</div>
<div id="steps-file" markdown="1" hidden>

### Make the file
<p id="name-hint" hidden>Name yours <strong><code id="config-name"></code></strong>.</p>
<p id="no-name-hint" hidden>To get a name for yours, enter your country and city in step 1, with the city in English.</p>
{{ file }}
</div>
<div id="steps-tailscale" markdown="1" hidden>
{{ tailscale }}
</div>
</div>

<div id="send" markdown="1" hidden>

## Tell your friend

<label class="field">Message<br><textarea id="message" rows="3" autocomplete="off"></textarea></label>
<button type="button" id="copy">Copy</button> <span id="copied" role="status"></span>
</div>

---

To find your location and public address, this page asks api.country.is and icanhazip.com, which see
your internet address. What you enter here isn’t sent or saved.

</div>

<script type="module" src="setup.mjs"></script>
