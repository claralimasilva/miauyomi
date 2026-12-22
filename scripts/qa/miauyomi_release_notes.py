#!/usr/bin/env python3
"""Extract the exact PT-BR entry for the stable release; never borrow upstream notes."""
from pathlib import Path
import re
import sys

tag = sys.argv[1]
if not re.fullmatch(r"v[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}", tag):
    raise SystemExit("Invalid stable tag")
source = Path(sys.argv[2]).read_text(encoding="utf-8")
heading = "## Miauyomi " + tag[1:]
sections = re.split(r"(?m)^## ", source)
matches = ["## " + section.strip() for section in sections[1:]
           if section.splitlines()[0].strip() == heading[3:]]
if len(matches) != 1 or len(matches[0].splitlines()) < 2 or len(matches[0]) > 6000:
    raise SystemExit(f"Add the exact Miauyomi release notes for {tag} before publishing.")
print(matches[0])
