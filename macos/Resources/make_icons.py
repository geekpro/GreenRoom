#!/usr/bin/env python3
"""Takes the icons of the Android app over into Sources/App/IconShapes.swift. Only needed when an icon changes there."""
import os, re
here = os.path.dirname(os.path.abspath(__file__))
source = here + "/../../app/src/main/res/drawable/"
names = """delete info_pane info_pane_on settings more_vert add play_arrow pause folder file arrow_upward_alt edit lock
calendar_month comment speed hub download upload schedule grid_view tune storage checklist lists close share link""".split()
out = "// Made by Resources/make_icons.py from the Android app (Material Symbols, Apache License 2.0)\n\nenum IconShapes {\n"
out += "    /// Size of the drawing area, and the outline in the notation of SVG\n    static let all: [String: (Double, String)] = [\n"
for name in names:
    file = f"{source}ic_{name}_24px.xml"
    xml = open(file if os.path.exists(file) else file.replace("drawable/", "drawable-xhdpi/")).read()
    size = float(re.search(r'viewportWidth="([\d.]+)"', xml).group(1))
    paths = " ".join(re.findall(r'pathData="([^"]*)"', xml))
    assert not re.search("[aA]", paths), name
    out += f'        "{name}": ({size:g}, "{paths}"),\n'
# Not in the Android app: the way back out of the settings
out += '        "arrow_back": (960, "M313,520l224,224 -57,56 -320,-320 320,-320 57,56 -224,224h487v80L313,520Z"),\n'
open(here + "/../Sources/App/IconShapes.swift", "w").write(out + "    ]\n}\n")
