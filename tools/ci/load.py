"""Starts an IDE with no window and the plugin installed, and checks which features turn up in the settings.

    python3 load.py <IDE folder> <plugin zip> <how many features to expect>

The IDE folder holds product-info.json on Linux, and is <name>.app/Contents on macOS. The IDE gets folders of its own for
everything it writes, so it never sees your settings.
"""
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import zipfile

ide, plugin, expected = pathlib.Path(sys.argv[1]).resolve(), sys.argv[2], int(sys.argv[3])
is_mac = (ide / "Resources/product-info.json").exists()
info = json.loads((ide / ("Resources/product-info.json" if is_mac else "product-info.json")).read_text())
launch = info["launch"][0]
java = ide / ("jbr/Contents/Home/bin/java" if is_mac else "jbr/bin/java")

work = pathlib.Path(tempfile.mkdtemp(prefix="toolbelt-load-"))
for name in ("config", "system", "plugins", "log", "home", "android"):
    (work / name).mkdir()
zipfile.ZipFile(plugin).extractall(work / "plugins")
# Gemini downloads things at every start.
(work / "config/disabled_plugins.txt").write_text("com.google.tools.ij.aiplugin\n")


def filled_in(argument):
    for macro in ("$APP_PACKAGE/Contents", "$APP_PACKAGE", "$IDE_HOME"):
        argument = argument.replace(macro, str(ide))
    return argument


properties = {
    "java.awt.headless": "true",
    "user.home": work / "home",
    "idea.home.path": ide,
    "idea.config.path": work / "config",
    "idea.system.path": work / "system",
    "idea.plugins.path": work / "plugins",
    "idea.log.path": work / "log",
}
command = [
    str(java), "-Xmx2g",
    "-cp", os.pathsep.join(str(ide / "lib" / jar) for jar in launch["bootClassPathJarNames"]),
    *map(filled_in, launch["additionalJvmArguments"]),
    *(f"-D{key}={value}" for key, value in properties.items()),
    launch.get("mainClass", "com.intellij.idea.Main"),
    # Opens every settings page and writes down what is on it.
    "traverseUI", str(work / "pages"), "true",
]
environment = {**os.environ, "HOME": str(work / "home"), "ANDROID_USER_HOME": str(work / "android")}
output = work / "output.txt"
with output.open("w") as out:
    try:
        code = subprocess.run(command, stdout=out, stderr=out, env=environment, timeout=300).returncode
    except subprocess.TimeoutExpired:
        code = "none, it was stopped after five minutes"

log = work / "log/idea.log"
lines = log.read_text(errors="replace").splitlines() if log.exists() else []
errors = [line for number, line in enumerate(lines) if "SEVERE" in line and "adjmunro" in "\n".join(lines[number:number + 40])]

features = []
pages = work / "pages/p-nz.adjmunro.toolbelt-searchableOptions.json"
if pages.exists():
    text, decoder, position = pages.read_text(), json.JSONDecoder(), 0
    while text[position:].strip():
        position += len(text[position:]) - len(text[position:].lstrip())
        page, position = decoder.raw_decode(text, position)
        if page["id"] == "nz.adjmunro.toolbelt.settings":
            features = sorted({entry["hit"] for entry in page["entries"]} - {"Toolbelt"})

print(f"{info['name']} {info['version']}, build {info['buildNumber']}: {len(features)} features, {expected} expected")
for feature in features:
    print("  ", feature)
if len(features) != expected or errors or code != 0:
    print(f"\nExit code: {code}\n\nErrors that name Toolbelt:", *errors[:10], "\nEnd of the output:", *output.read_text(errors="replace").splitlines()[-30:], sep="\n")
    sys.exit(1)
