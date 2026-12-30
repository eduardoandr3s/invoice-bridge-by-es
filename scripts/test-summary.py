"""Exporta únicamente clases y recuentos de Surefire y Failsafe."""
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET


def summarize(directory):
    suites = []
    for path in sorted(directory.glob("TEST-*.xml")):
        try:
            root = ET.parse(path).getroot()
            counts = {key: int(root.attrib[key]) for key in ("tests", "errors", "failures", "skipped")}
            name = root.get("name", "")
            if re.fullmatch(r"es\.invoicebridge\.[\w.$]+(?:Test|IT)", name):
                counts["class"] = name
            suites.append(counts)
        except (OSError, ET.ParseError, KeyError, ValueError):
            suites.append({"incomplete": True})
    return suites


print(json.dumps({
    phase: summarize(Path("target") / f"{phase}-reports")
    for phase in ("surefire", "failsafe")
}, indent=2))
