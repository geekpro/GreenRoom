"""Places the icons in the window of the disk image: dmg_layout.py /Volumes/NAME
Needs the Python packages ds-store and mac-alias. build.sh gets them"""
import os
import sys

from ds_store import DSStore
from mac_alias import Alias

volume = sys.argv[1]
picture = os.path.join(volume, ".background", "background.tiff")
with DSStore.open(os.path.join(volume, ".DS_Store"), "w+") as store:
    store["."]["vSrn"] = ("long", 1)
    store["."]["bwsp"] = {
        "ShowStatusBar": False, "ShowPathbar": False, "ShowToolbar": False, "ShowTabView": False, "ShowSidebar": False,
        "ContainerShowSidebar": False, "SidebarWidth": 0, "WindowBounds": "{{400, 300}, {640, 508}}",
    }
    store["."]["icvp"] = {
        "viewOptionsVersion": 1, "backgroundType": 2, "backgroundImageAlias": Alias.for_file(picture).to_bytes(),
        "backgroundColorRed": 1.0, "backgroundColorGreen": 1.0, "backgroundColorBlue": 1.0,
        "arrangeBy": "none", "gridOffsetX": 0.0, "gridOffsetY": 0.0, "gridSpacing": 100.0,
        "iconSize": 128.0, "textSize": 14.0, "labelOnBottom": True, "showIconPreview": True, "showItemInfo": False,
        "scrollPositionX": 0.0, "scrollPositionY": 0.0,
    }
    store["."]["icvl"] = ("type", b"icnv")
    store["GreenRoom.app"]["Iloc"] = (170, 188)
    store["Applications"]["Iloc"] = (470, 188)
    # Only visible for people who let Finder show hidden files: outside of the window
    for hidden in (".background", ".DS_Store", ".VolumeIcon.icns", ".fseventsd", ".Trashes"):
        store[hidden]["Iloc"] = (170, 900)
