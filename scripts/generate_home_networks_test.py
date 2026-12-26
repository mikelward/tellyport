#!/usr/bin/env python3
"""Tests for generate-home-networks.py."""

import importlib.util
import unittest
from pathlib import Path

SCRIPT = Path(__file__).with_name("generate-home-networks.py")
spec = importlib.util.spec_from_file_location("generate_home_networks", SCRIPT)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


def network(asn, category, in_use=True):
    return {"asn": asn, "metadata": {"category": category}, "stats": {} if not in_use else {"ipv4": {}}}


class GenerateHomeNetworksTest(unittest.TestCase):
    def test_parse_hosting_reads_included_networks_only(self):
        text = "# AS1 in a comment\nAS64500 # Example Hosting\n-AS64501 # left out\nAS64502\n"
        self.assertEqual({64500, 64502}, module.parse_hosting(text))

    def test_keeps_internet_providers_in_use_that_are_not_hosting(self):
        metadata = [
            network(64505, "isp"),
            network(64500, "isp"),
            network(64501, "hosting"),
            network(64502, "business"),
            network(64503, None),
            network(64504, "isp", in_use=False),
            network(64506, "isp"),
        ]
        found = module.home_networks(metadata, hosting={64506})
        self.assertEqual([64500, 64505], [asn for asn in found if asn not in module.EXTRA_HOME_NETWORKS])
        self.assertEqual(sorted(found), found)

    def test_adds_the_providers_the_source_gets_wrong(self):
        self.assertIn(12576, module.home_networks([network(12576, "business")], hosting=set()))

    def test_leaves_out_backbones_and_hosts_the_source_calls_providers(self):
        found = module.home_networks([network(174, "isp"), network(3320, "isp")], hosting=set())
        self.assertNotIn(174, found)
        self.assertIn(3320, found)

    def test_no_network_is_corrected_both_ways(self):
        self.assertEqual(set(), module.EXTRA_HOME_NETWORKS.keys() & module.NOT_HOME_NETWORKS.keys())


if __name__ == "__main__":
    unittest.main()
