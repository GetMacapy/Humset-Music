# The disk image's window, for dmgbuild (scripts/build-mac.sh).
import os

app = defines["app"]
here = defines["here"]
format = "ULMO"
filesystem = "HFS+"
files = [app]
symlinks = {"Applications": "/Applications"}
icon_locations = {os.path.basename(app): (170, 208), "Applications": (470, 208)}
background = os.path.join(here, "background.png")
window_rect = ((240, 180), (640, 428))
default_view = "icon-view"
show_status_bar = show_tab_view = show_toolbar = show_pathbar = show_sidebar = False
icon_size = 112
text_size = 13
