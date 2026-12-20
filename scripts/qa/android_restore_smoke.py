import gzip
import pathlib
import re
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET

PACKAGE = "app.clarals.mangaswipe.beta"


def adb(*args):
    return subprocess.check_output(["adb", *map(str, args)], text=True).strip()


def varint(number):
    output = bytearray()
    while number > 127:
        output.append((number & 127) | 128)
        number >>= 7
    output.append(number)
    return bytes(output)


def num(tag, number):
    return varint(tag << 3) + varint(number)


def chunk(tag, value):
    if isinstance(value, str):
        value = value.encode()
    return varint(tag << 3 | 2) + varint(len(value)) + value


def screen():
    adb("shell", "uiautomator", "dump", "/sdcard/miauyomi-qa-ui.xml")
    data = adb("shell", "cat", "/sdcard/miauyomi-qa-ui.xml")
    return list(ET.fromstring(data).iter("node"))


def title(node):
    return node.get("text") or node.get("content-desc") or ""


def find(labels, tries=6, swipe=False):
    labels = tuple(label.casefold() for label in labels)
    for i in range(tries):
        nodes = screen()
        for node in nodes:
            if title(node).casefold() in labels:
                return node
        if swipe and i < tries - 1:
            adb("shell", "input", "swipe", 260, 650, 260, 250, 280)
        time.sleep(1)
    raise AssertionError(f"Missing {labels}. Visible labels: {[title(n) for n in nodes if title(n)][:32]}")


def tap_node(node):
    left, top, right, bottom = map(int, re.findall(r"\d+", node.attrib["bounds"]))
    adb("shell", "input", "tap", (left + right) // 2, (top + bottom) // 2)


def tap(*labels, **kwargs):
    tap_node(find(labels, **kwargs))
    time.sleep(1)


def backup():
    source_id = 222222
    source = (chunk(1, "QA catalogue") + num(2, source_id)
              + chunk(3, "pt") + chunk(4, "Miau Fixture")
              + chunk(5, "com.example.miau.fixture"))
    works = b"".join(
        chunk(1, num(1, source_id) + chunk(2, url) + chunk(3, name) + num(100, 1))
        for url, name in [("/synthetic-a", "QA Primeira"), ("/synthetic-b", "QA Segunda")]
    )
    return gzip.compress(works + chunk(101, source))


def main():
    apks = [p for p in pathlib.Path("/tmp/miauyomi-pr").rglob("*.apk") if p.is_file()]
    assert len(apks) == 1, apks
    adb("shell", "wm", "size", "480x800")
    adb("shell", "wm", "density", 160)
    adb("install", apks[0])
    assert adb("shell", "pm", "path", PACKAGE).startswith("package:")
    with tempfile.NamedTemporaryFile(suffix=".tachibk") as file:
        file.write(backup())
        file.flush()
        adb("push", file.name, "/sdcard/Download/miau-fixture.tachibk")
    adb("shell", "am", "start", "-n", f"{PACKAGE}/eu.kanade.tachiyomi.ui.main.MainActivity")
    for _ in range(8):
        nodes = screen()
        direct = next((n for n in nodes if title(n).casefold() in ("more", "mais")), None)
        if direct is not None:
            tap_node(direct)
            break
        next_action = next((n for n in nodes if title(n).casefold() in
                            ("allow", "continue", "get started", "skip", "next", "done", "start",
                             "continuar", "pular", "avançar")), None)
        if next_action is not None:
            tap_node(next_action)
        time.sleep(2)
    else:
        raise AssertionError(f"No main navigation: {[title(n) for n in nodes if title(n)][:30]}")
    tap("Settings", "Ajustes", "Configurações", swipe=True)
    tap("Data and storage", "Data & storage", "Dados e armazenamento", swipe=True)
    tap("Restore backup", "Restore", "Restaurar", "Restaurar backup", swipe=True)
    try:
        tap("miau-fixture.tachibk", tries=2)
    except AssertionError:
        tap("Show roots", "Open from", tries=3)
        tap("Downloads")
        tap("miau-fixture.tachibk")
    try:
        tap("Restore", "Restore backup", "Restaurar", "Restaurar backup")
    except AssertionError:
        tap("OK", "Confirm")
    time.sleep(4)
    for _ in range(4):
        nodes = screen()
        item = next((n for n in nodes if title(n).casefold() in
                     ("resume after restoring", "retomar após restaurar")), None)
        if item is not None:
            tap_node(item)
            break
        adb("shell", "input", "keyevent", 4)
        time.sleep(1)
    else:
        tap("Resume after restoring", "Retomar após restaurar", swipe=True)
    tap("Miau Fixture", "QA catalogue", swipe=True)
    find(("QA Primeira",))
    find(("QA Segunda",))
    print("PASS: internal APK restored two synthetic works and grouped their missing extension.")


if __name__ == "__main__":
    main()
