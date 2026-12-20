"""Lite source contract. Pass merged manifest paths for a post-build check."""
from pathlib import Path
import sys
import unittest
import xml.etree.ElementTree as ET

SRC = Path(__file__).resolve().parents[1] / "android/app/src"
PKG = Path("java/com/yegorkapomidorka/headswap")
ANDROID = "{http://schemas.android.com/apk/res/android}"
FORBIDDEN = {
    "READ_CONTACTS", "READ_CALL_LOG", "CALL_PHONE", "ANSWER_PHONE_CALLS",
    "REQUEST_INSTALL_PACKAGES", "BLUETOOTH_ADMIN", "QUERY_ALL_PACKAGES",
}


def check_manifest(path, debug):
    root = ET.parse(path).getroot()
    permissions = {}
    for elem in root:
        if elem.tag.startswith("uses-permission"):
            key = elem.attrib[ANDROID + "name"].removeprefix("android.permission.")
            permissions[key] = elem.get(ANDROID + "maxSdkVersion")
    forbidden = FORBIDDEN.intersection(permissions)
    if forbidden:
        raise AssertionError(f"{path}: unexpected permissions {sorted(forbidden)}")
    for key in ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION"):
        if permissions.get(key) != "32":
            raise AssertionError(f"{path}: check Wi-Fi location scope for {key}")
    app = root.find("application")
    if not debug and app.get(ANDROID + "debuggable") == "true":
        raise AssertionError(f"{path}: debuggable release")
    services = [s for s in app.findall("service")
                if s.get(ANDROID + "name", "").endswith(".BridgeService")]
    if len(services) != 1 or services[0].get(ANDROID + "exported") != str(debug).lower():
        raise AssertionError(f"{path}: unexpected BridgeService export")
    for component in app:
        name = component.get(ANDROID + "name", "")
        if any(part in name for part in (".dex.", ".update.", ".launcher.", ".carapp.", ".notify.")):
            raise AssertionError(f"{path}: obsolete component {name}")


class LiteTest(unittest.TestCase):
    def test_main_permissions_and_services(self):
        check_manifest(SRC / "main/AndroidManifest.xml", False)

    def test_debug_transports_stay_in_debug(self):
        debug = (SRC / "debug" / PKG / "DebugTransport.kt").read_text()
        release = (SRC / "release" / PKG / "DebugTransport.kt").read_text()
        for option in ('"debug_tcp"', '"debug_tcp6"', '"debug_wifi_b"'):
            self.assertIn(option, debug)
            self.assertNotIn(option, release)
        for method, result in (("port", "null"), ("tcp6", "false"),
                               ("wifiB", "false"), ("connect", "null")):
            self.assertRegex(release, rf"(?m)^\s*fun {method}\(.*?\).*?= {result}\s*$")

    def test_lite_dependencies(self):
        gradle = (SRC.parent / "build.gradle.kts").read_text().lower()
        for dep in ("kadb", "spake2", "androidx.compose", "androidx.car.app"):
            self.assertNotIn(dep, gradle)
        for name in ("dex", "desktop", "launcher", "embed", "carapp", "notify", "update"):
            self.assertFalse(any((SRC / "main" / PKG / name).rglob("*.kt")), name)


if __name__ == "__main__":
    if len(sys.argv) == 1:
        unittest.main()
    for arg in sys.argv[1:]:
        path = Path(arg)
        variant = path.parents[1].name
        if variant not in {"debug", "smoke", "release"}:
            sys.exit(f"Unexpected variant in {path}")
        check_manifest(path, variant != "release")
        print(f"{variant} manifest OK")
