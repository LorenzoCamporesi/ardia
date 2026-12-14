import http.server
from pathlib import Path
import re
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

output = Path(sys.argv[1])
package = "io.github.lorenzocamporesi.orlo"
main = package + "/com.ardia.android.MainActivity"
share = package + "/com.ardia.android.SavedLinkShare"


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, timeout=35).stdout


def ui():
    adb("shell", "uiautomator", "dump", "/sdcard/orlo-smoke.xml", check=False)
    xml = adb("shell", "cat", "/sdcard/orlo-smoke.xml", check=False)
    (output / "last-screen.xml").write_bytes(xml)
    begin = xml.find(b"<?xml")
    return list(ET.fromstring(xml[begin:]).iter("node")) if begin >= 0 else []


def visible(node):
    rect = list(map(int, re.findall(r"-?\d+", node.get("bounds", ""))))
    return len(rect) == 4 and rect[2] > rect[0] and rect[3] > rect[1]


def point(node):
    a, b, c, d = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
    return str((a + c) // 2), str((b + d) // 2)


def matching(nodes, expression):
    rx = re.compile(expression)
    return next((n for n in nodes if visible(n) and any(
        rx.search(n.get(k, "")) for k in ("text", "content-desc")
    )), None)


def wait_for(expression, seconds=38):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        node = matching(ui(), expression)
        if node is not None:
            return node
        time.sleep(0.5)
    raise RuntimeError(f"Screen does not show: {expression}")


def tap(expression):
    adb("shell", "input", "tap", *point(wait_for(expression)))


def enter(value):
    field = [n for n in ui() if n.get("class") == "android.widget.EditText" and visible(n)][-1]
    adb("shell", "input", "tap", *point(field))
    adb("shell", "input", "text", value)


def screenshot(name):
    (output / f"{name}.png").write_bytes(adb("exec-out", "screencap", "-p"))


def onboarding():
    for _ in range(13):
        nodes = ui()
        if matching(nodes, r"^New Tab$|^Search or enter"):
            return
        for label in ("Get Started", "Maybe Later", "Not Now", "Continue", "Start Browsing"):
            node = matching(nodes, "^" + label + "$")
            if node is not None:
                adb("shell", "input", "tap", *point(node))
                break
        else:
            time.sleep(1)
    raise RuntimeError("Could not reach the start page after onboarding")


class Fixture(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        title = "Orlo Fixture " + ("One" if self.path == "/one" else "Two")
        html = f"<html><head><title>{title}</title></head><body style='background:#e5eafa'><h1>{title}</h1></body></html>"
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.end_headers()
        self.wfile.write(html.encode())


try:
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 8765), Fixture)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("shell", "am", "start", "-W", "-n", main)
    onboarding()
    screenshot("01-start")
    for route in ("one", "two"):
        adb("shell", "am", "start", "-W", "-n", main, "-a", "android.intent.action.VIEW",
            "-d", f"http://10.0.2.2:8765/{route}")
        wait_for(r"^Tabs, [1-9][0-9]* tabs?$")
        time.sleep(1)
    tap(r"^Tabs, [1-9][0-9]* tabs?$")
    wait_for(r"^Search Tabs$")
    wait_for(r"^Orlo Fixture One$")
    wait_for(r"^Orlo Fixture Two$")
    screenshot("02-tab-grid")
    tap(r"^Tab Manager Menu$")
    tap(r"^New Tab Group$")
    enter("Smoke%sGroup")
    tap(r"^Save$")
    wait_for(r"^New Tab in Smoke Group$")
    screenshot("03-tab-group")
    adb("shell", "input", "keyevent", "4")
    wait_for(r"^Sections: All Tabs$|^Section: All Tabs$")
    tap(r"^Sections: All Tabs$|^Section: All Tabs$")
    tap(r"^New Section$")
    enter("Smoke%sSection")
    tap(r"^Save$")
    wait_for(r"Sections?: Smoke Section|^New Tab in Section$")
    screenshot("04-section")
    adb("shell", "am", "start", "-W", "-n", share, "-a", "android.intent.action.SEND", "-t",
        "text/plain", "--es", "android.intent.extra.TEXT", "https://example.test/orlo-smoke",
        "--es", "android.intent.extra.SUBJECT", "OrloSavedFixture")
    wait_for(r"^Add Link$")
    wait_for(r"https://example.test/orlo-smoke")
    screenshot("05-share-draft")
    tap(r"^Save$")
    wait_for(r"^OrloSavedFixture$")
    screenshot("06-saved-links")
    print("Verified launch, two-tab grid, group creation, section creation, and share-to-collection confirmation.")
finally:
    try:
        screenshot("last-screen")
        (output / "logcat.txt").write_bytes(adb("logcat", "-d", "-t", "600", check=False))
    except Exception as error:
        print(f"Screenshot/log capture was unavailable: {error}", file=sys.stderr)
