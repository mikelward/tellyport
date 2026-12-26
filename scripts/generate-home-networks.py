#!/usr/bin/env python3
"""Write the list of home and mobile internet providers' network numbers (ASNs).

The app shows Streaming as green only for an address on one of these networks. Run it now and
then to pick up new providers, and commit the result:

    scripts/generate-home-networks.py

Sources: ipverse/as-metadata (CC0) for what each network is, less the networks X4BNet/lists_vpn
(MIT) lists as data centers or VPNs, plus the providers below that the first one gets wrong.
"""

import json
import re
import sys
import urllib.request
from pathlib import Path

METADATA_URL = "https://raw.githubusercontent.com/ipverse/as-metadata/master/as.json"
HOSTING_URLS = (
    "https://raw.githubusercontent.com/X4BNet/lists_vpn/main/input/datacenter/ASN.txt",
    "https://raw.githubusercontent.com/X4BNet/lists_vpn/main/input/vpn/ASN.txt",
)
OUTPUT = Path(__file__).resolve().parent.parent / "app/src/main/resources/tv/tellyport/vpn/home_networks.txt"

# Fewer than this means the source changed shape, not that the providers went away.
MIN_NETWORKS = 10_000

# Home or mobile providers that as-metadata calls a business or a host.
EXTRA_HOME_NETWORKS = {
    2119: "Telenor Norway",
    2527: "Sony So-net, Japan",
    9143: "Ziggo, Netherlands",
    9158: "Telenor Denmark",
    9443: "Vocus (Dodo, iPrimus), Australia",
    12576: "EE, UK",
    12810: "A1 Croatia",
    13156: "Nowo, Portugal",
    15704: "MasMovil, Spain",
    25441: "Imagine, Ireland",
    27699: "Vivo, Brazil",
    38266: "Vodafone Idea, India",
    43915: "Truespeed, UK",
    45271: "Vodafone Idea, India",
    47377: "Orange Belgium",
    60339: "Three UK",
    60426: "WightFibre, UK",
    62183: "Bredband2, Sweden",
    133612: "Vodafone Australia",
}

# Backbones and hosts that as-metadata calls internet providers. VPNs and data centers use a
# backbone's addresses. Its "tier1_transit" role can't tell these apart from providers with homes
# on them, such as Deutsche Telekom, AT&T and Verizon, so they're named here.
NOT_HOME_NETWORKS = {
    174: "Cogent",
    1273: "Vodafone's international backbone",
    1299: "Arelion",
    2914: "NTT America",
    3170: "VeloxServ (a Mullvad host)",
    3257: "GTT",
    3258: "xTom Japan",
    3356: "Level 3 (Lumen's backbone; CenturyLink homes are on 209)",
    3491: "PCCW Global",
    4637: "Telstra International",
    5405: "Inter.link",
    5511: "Orange's international backbone",
    6233: "xTom US",
    6453: "Tata Communications",
    6461: "Zayo",
    6762: "Telecom Italia Sparkle",
    7195: "EdgeUno",
    9312: "xTom Hong Kong",
    12956: "Telefonica Global Solutions",
    15412: "FLAG",
    23764: "China Telecom Global",
    25737: "Jone Broadband (a Mullvad host)",
    37468: "Angola Cables",
    52320: "GlobeNet",
    58453: "China Mobile International",
    58519: "China Telecom Cloud",
    133199: "SonderCloud",
    199524: "G-Core Labs",
}


def parse_hosting(text):
    """The ASNs in an X4BNet list: `AS64500 # name`, leaving out `-AS64500` exclusions."""
    return {int(asn) for asn in re.findall(r"^AS(\d+)", text, re.MULTILINE)}


def home_networks(metadata, hosting):
    """The sorted ASNs that are in use, belong to an internet provider, and aren't hosting."""
    providers = {
        entry["asn"]
        for entry in metadata
        if entry.get("stats") and entry["metadata"].get("category") == "isp"
    }
    return sorted((providers - hosting - NOT_HOME_NETWORKS.keys()) | EXTRA_HOME_NETWORKS.keys())


def fetch(url):
    with urllib.request.urlopen(url, timeout=120) as response:
        return response.read().decode("utf-8")


def main():
    hosting = set()
    for url in HOSTING_URLS:
        found = parse_hosting(fetch(url))
        if not found:
            sys.exit(f"No networks in {url}: has its format changed?")
        hosting |= found
    networks = home_networks(json.loads(fetch(METADATA_URL)), hosting)
    if len(networks) < MIN_NETWORKS:
        sys.exit(f"Only {len(networks)} home networks found: has the source's format changed?")
    header = (
        "# Home and mobile internet providers' network numbers (ASNs).\n"
        "# Made by scripts/generate-home-networks.py from ipverse/as-metadata (CC0); don't edit.\n"
    )
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(header + "".join(f"{asn}\n" for asn in networks), encoding="utf-8")
    print(f"Wrote {len(networks)} networks to {OUTPUT}")


if __name__ == "__main__":
    main()
