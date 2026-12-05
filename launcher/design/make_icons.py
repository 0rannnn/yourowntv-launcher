"""
Home's icon set, drawn in code (2026-12-04 redesign: detailed duotone icons).

Every icon is a few layers: a solid main shape, translucent "volume" (alpha ~0.3) and small solid details. The panel
tints icons per state (white, dark on a white circle); tinting keeps each layer's alpha, so the duotone survives.
Weather icons are full colour with gradients.

    python design/make_icons.py            writes app/src/main/res/drawable/ic_*.xml and wx_*.xml
    python design/make_icons.py preview.html   also writes an HTML sheet of every icon (SVG) to look at
"""
import math
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
DRAWABLE = os.path.join(HERE, "..", "app", "src", "main", "res", "drawable")

VOL = 0.3     # the translucent body
SOFT = 0.55   # secondary lines


def n(v):
    s = ("%.2f" % v).rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


# ---- shapes ----

def circle(cx, cy, r):
    return "M%s,%sa%s,%s 0 1,0 %s,0a%s,%s 0 1,0 %s,0z" % (n(cx - r), n(cy), n(r), n(r), n(2 * r), n(r), n(r), n(-2 * r))


def rrect(x, y, w, h, r):
    r = min(r, w / 2, h / 2)
    return ("M%s,%sh%sa%s,%s 0 0 1 %s,%sv%sa%s,%s 0 0 1 %s,%sh%sa%s,%s 0 0 1 %s,%sv%sa%s,%s 0 0 1 %s,%sz" % (
        n(x + r), n(y), n(w - 2 * r), n(r), n(r), n(r), n(r), n(h - 2 * r), n(r), n(r), n(-r), n(r),
        n(-(w - 2 * r)), n(r), n(r), n(-r), n(-r), n(-(h - 2 * r)), n(r), n(r), n(r), n(-r)))


def pt(cx, cy, r, deg):
    a = math.radians(deg)
    return cx + r * math.cos(a), cy + r * math.sin(a)


def arc(cx, cy, r, a0, a1):
    """An open arc from angle a0 to a1 (degrees, clockwise on screen when a1 > a0)."""
    x0, y0 = pt(cx, cy, r, a0)
    x1, y1 = pt(cx, cy, r, a1)
    large = 1 if abs(a1 - a0) > 180 else 0
    sweep = 1 if a1 > a0 else 0
    return "M%s,%sA%s,%s 0 %d %d %s,%s" % (n(x0), n(y0), n(r), n(r), large, sweep, n(x1), n(y1))


def head(x, y, deg, size):
    """A filled arrowhead with its tip at (x, y), pointing along deg."""
    a = math.radians(deg)
    dx, dy = math.cos(a), math.sin(a)
    bx, by = x - dx * size, y - dy * size
    px, py = -dy * size * 0.75, dx * size * 0.75
    return "M%s,%sL%s,%sL%s,%sz" % (n(x), n(y), n(bx + px), n(by + py), n(bx - px), n(by - py))


def arc_arrow(cx, cy, r, a0, a1, size):
    """An arc (stroke) plus the head at its end (fill)."""
    x1, y1 = pt(cx, cy, r, a1)
    tangent = a1 + (90 if a1 > a0 else -90)
    tx, ty = x1 + math.cos(math.radians(tangent)) * size * 0.55, y1 + math.sin(math.radians(tangent)) * size * 0.55
    return arc(cx, cy, r, a0, a1), head(tx, ty, tangent, size)


def poly(*points, close=True):
    s = "M" + "L".join("%s,%s" % (n(x), n(y)) for x, y in points)
    return s + ("z" if close else "")


def gear(cx, cy, ro, ri, teeth, top=0.34, bottom=0.5):
    """A gear outline: teeth widths are fractions of one tooth period."""
    pts = []
    step = 360.0 / teeth
    for i in range(teeth):
        c = i * step - 90
        b = step * bottom / 2
        t = step * top / 2
        pts += [pt(cx, cy, ri, c - b), pt(cx, cy, ro, c - t), pt(cx, cy, ro, c + t), pt(cx, cy, ri, c + b)]
    return poly(*pts)


def sparkle(cx, cy, s):
    return ("M%s,%sQ%s,%s %s,%sQ%s,%s %s,%sQ%s,%s %s,%sQ%s,%s %s,%sz" % (
        n(cx), n(cy - s), n(cx), n(cy), n(cx + s), n(cy), n(cx), n(cy), n(cx), n(cy + s),
        n(cx), n(cy), n(cx - s), n(cy), n(cx), n(cy), n(cx), n(cy - s)))


def crescent(cx, cy, r, ox, oy, r2):
    """The part of circle (cx,cy,r) not covered by circle (cx+ox, cy+oy, r2)."""
    d = math.hypot(ox, oy)
    a = (r * r - r2 * r2 + d * d) / (2 * d)
    h = math.sqrt(max(r * r - a * a, 0))
    ux, uy = ox / d, oy / d
    mx, my = cx + ux * a, cy + uy * a
    p1 = (mx - uy * h, my + ux * h)
    p2 = (mx + uy * h, my - ux * h)
    return "M%s,%sA%s,%s 0 1 1 %s,%sA%s,%s 0 0 0 %s,%sz" % (
        n(p1[0]), n(p1[1]), n(r), n(r), n(p2[0]), n(p2[1]), n(r2), n(r2), n(p1[0]), n(p1[1]))


# A cloud in a 33 x 20 box (bottom at y=20).
CLOUD = "M7,20H25a7,7 0 0 0 0.9,-13.94A9.5,9.5 0 0 0 8.4,6.2A7,7 0 0 0 7,20z"


# ---- layers ----

def F(d, a=1.0, evenodd=False, color=None, grad=None):
    return dict(d=d, a=a, fill=True, evenodd=evenodd, color=color, grad=grad)


def S(d, w=1.8, a=1.0, color=None):
    return dict(d=d, a=a, stroke=w, color=color)


def FS(d, w=1.4, a=1.0):
    """Filled and stroked with round joins: a shape with soft corners."""
    return dict(d=d, a=a, fill=True, stroke=w)


def G(tx, ty, s, *layers):
    return dict(group=(tx, ty, s), layers=list(layers))


# ---- the monochrome set (24 x 24) ----

def speaker():
    return FS("M3.6,9.4h3.3l4.6,-4v13.2l-4.6,-4H3.6z", 1.6)


ICONS = {}

ICONS["wifi"] = [
    F("M12,20.1L1.62,8.6A15.5,15.5 0 0 1 22.38,8.6z", 0.2),
    S(arc(12, 19, 11, -135, -45), 2.1),
    S(arc(12, 19, 6.6, -135, -45), 2.1),
    F(circle(12, 18.1, 1.9)),
]
ICONS["bluetooth"] = [
    F("M12,1.6c4.5,0 6.6,3.2 6.6,10.4S16.5,22.4 12,22.4 5.4,19.2 5.4,12 7.5,1.6 12,1.6z", VOL),
    S("M7.6,8L16,15.7 12,19.4V4.6L16,8.3 7.6,16", 1.9),
]
ICONS["settings"] = [
    F(gear(12, 12, 10.2, 7.6, 8) + circle(12, 12, 3.9), evenodd=True),
    S(circle(12, 12, 5.6), 1.0, SOFT),
    F(circle(12, 12, 1.7), SOFT),
]
ICONS["close"] = [
    S("M6.5,6.5L17.5,17.5M17.5,6.5L6.5,17.5", 2.4),
]
ICONS["check"] = [
    F(circle(12, 12, 10), 0.22),
    S("M6.8,12.4l3.4,3.4 7,-7.2", 2.4),
]
_r = arc_arrow(12, 12.6, 7.4, -40, 245, 4.2)
ICONS["restart"] = [
    S(_r[0], 2.1),
    F(_r[1]),
    F(circle(12, 12.6, 2.2), SOFT),
]
ICONS["volume"] = [
    speaker(),
    S("M14.9,9.3a3.9,3.9 0 0 1 0,5.4", 1.9),
    S("M17.5,6.6a7.8,7.8 0 0 1 0,10.8", 1.9, SOFT),
]
ICONS["nav_sound"] = [
    speaker(),
    S("M15.4,12h5", 1.9),
    S("M15,8.3l3.6,-2.6", 1.9, SOFT),
    S("M15,15.7l3.6,2.6", 1.9, SOFT),
]
ICONS["nav_sound_off"] = [
    speaker(),
    S("M15.6,9.4l5.2,5.2M20.8,9.4l-5.2,5.2", 1.9),
]
ICONS["input"] = [   # an HDMI plug
    S("M12,1.6v3.2", 2.2),
    F(rrect(6.8, 4.6, 10.4, 7.6, 1.8) + rrect(9.3, 6.6, 1.3, 3.4, 0.65) + rrect(13.4, 6.6, 1.3, 3.4, 0.65), evenodd=True),
    F("M6.2,13.4h11.6v2.9l-2.1,3.9H8.3L6.2,16.3z", SOFT),
    F(rrect(8.8, 15.1, 6.4, 1.5, 0.5)),
]
ICONS["ethernet"] = [
    F(rrect(2.4, 3.4, 19.2, 17.2, 3.2), 0.22),
    S(rrect(2.4, 3.4, 19.2, 17.2, 3.2), 1.4, SOFT),
    F("M6.4,7.4h11.2v8.6h-2.7v2.6H9.1V16H6.4z" + "".join(
        rrect(x, 8.7, 1.2, 3.2, 0.4) for x in (8.2, 10.25, 12.55, 14.6)), evenodd=True),
]
ICONS["picture"] = [   # the Display tile: a screen
    F(rrect(2, 3.4, 20, 13.4, 2.2), VOL),
    S(rrect(2.9, 4.3, 18.2, 11.6, 1.5), 1.8),
    S("M6.3,12.6l3.8,-4.6M9.6,13.2l2,-2.4", 1.4, SOFT),
    F(rrect(10.8, 16.3, 2.4, 3, 0.4)),
    S("M7.6,20.4h8.8", 2.1),
]
ICONS["keystone"] = [
    F(poly((6.2, 5.2), (17.8, 5.2), (21.2, 18.8), (2.8, 18.8)), VOL),
    S(poly((6.2, 5.2), (17.8, 5.2), (21.2, 18.8), (2.8, 18.8)), 1.6),
    F(circle(6.2, 5.2, 1.9) + circle(17.8, 5.2, 1.9) + circle(21.2, 18.8, 1.9) + circle(2.8, 18.8, 1.9)),
]


def house():
    return [
        F("M5.3,10.3L12,4.6l6.7,5.7V20.2H5.3z", VOL),
        F(rrect(15.6, 4.2, 2.3, 4.4, 0.5)),
        S("M2.8,11.6L12,3.7l9.2,7.9", 2.1),
        S("M5.4,10.4V20.3H18.6V10.4", 1.9),
        F(rrect(10, 13.8, 4, 6.5, 1.1)),
    ]


ICONS["home_settings"] = house()
ICONS["home_settings_pill"] = house()
ICONS["swap_vert"] = [
    S("M8,20.2V7.4", 2),
    F(head(8, 3.6, -90, 4.4)),
    S("M16,3.8V16.6", 2, SOFT),
    F(head(16, 20.4, 90, 4.4), SOFT),
]
ICONS["wallpaper"] = [
    F(rrect(2.6, 3.6, 18.8, 16.8, 2.6), VOL),
    S(rrect(2.6, 3.6, 18.8, 16.8, 2.6), 1.7),
    FS("M5.8,17.3l4,-5.2 3,3.6 2,-2.4 3.4,4z", 1.2),
    F(circle(16, 8.4, 1.9)),
]
_a = arc_arrow(12, 12, 7.6, 160, 300, 4)
_b = arc_arrow(12, 12, 7.6, 340, 480, 4)
ICONS["rotate"] = [
    S(_a[0], 2), F(_a[1]),
    S(_b[0], 2, SOFT), F(_b[1], SOFT),
    F(circle(12, 12, 1.8), SOFT),
]
_palette = ("M12,2.8a9.2,9.2 0 0 0 0,18.4c0.85,0 1.5,-0.68 1.5,-1.52 0,-0.4 -0.15,-0.75 -0.4,-1.03 "
            "-0.24,-0.27 -0.39,-0.62 -0.39,-1 0,-0.85 0.68,-1.52 1.52,-1.52H16c2.82,0 5.1,-2.3 5.1,-5.12 "
            "0,-4.5 -4.1,-8.2 -9.1,-8.2z")
ICONS["theme"] = [
    F(_palette, VOL),
    S(_palette, 1.6),
    F(circle(6.7, 11.6, 1.55) + circle(9.4, 7.3, 1.55) + circle(14.6, 7.3, 1.55) + circle(17.3, 11.6, 1.55)),
]
ICONS["depth"] = [
    FS("M12,3.2L20.8,8.6 12,14 3.2,8.6z", 1.4),
    S("M3.6,12.4L12,17.6l8.4,-5.2", 1.9, 0.7),
    S("M3.6,16.2L12,21.4l8.4,-5.2", 1.9, 0.4),
]
ICONS["screensaver"] = [
    F(crescent(16.6, 7.2, 3.8, 1.9, -1.5, 3.3)),
    F(sparkle(6.4, 5.2, 1.9) + sparkle(10.6, 8.6, 1.2)),
    F("M1.8,19.6L8.4,10.6l4.1,5.6 2.6,-3.1 7.1,6.5z", SOFT),
    S("M2,20.3H22", 1.6),
]
ICONS["apps"] = [
    F(rrect(3 + c * 6.6, 3 + r * 6.6, 4.8, 4.8, 1.3), 1.0 if (r + c) % 2 == 0 else SOFT)
    for r in range(3) for c in range(3)
]
ICONS["arrange"] = [
    F(rrect(3, 3, 8, 8, 2)),
    F(rrect(13, 3, 8, 8, 2), SOFT),
    F(rrect(3, 13, 8, 8, 2), SOFT),
    S("M17,13.6v6.8M13.6,17h6.8", 2.1),
]
ICONS["phone_edit"] = [
    F(rrect(3.4, 1.8, 10.6, 20.4, 2.4), VOL),
    S(rrect(3.4, 1.8, 10.6, 20.4, 2.4), 1.6),
    S("M7.6,4.8h2.2", 1.5),
    FS("M12.6,20.4l0.7,-3.2 6.6,-6.6 2.5,2.5 -6.6,6.6z", 1.0),
]
ICONS["troubleshoot"] = [
    F("M21.9,18.4l-8.6,-8.6c0.85,-2.2 0.38,-4.8 -1.42,-6.6 -1.9,-1.9 -4.75,-2.3 -7.03,-1.24L8.9,6 6,8.9 "
      "1.94,4.88C0.8,7.16 1.28,10.01 3.18,11.91c1.8,1.8 4.37,2.27 6.56,1.43l8.6,8.6c0.38,0.38 0.95,0.38 1.33,0"
      "l2.19,-2.19c0.48,-0.38 0.48,-1.05 0.1,-1.33z" + circle(19.4, 19.6, 0.95), evenodd=True),
    F(sparkle(5.2, 18.6, 2.6), SOFT),
]
ICONS["accessibility"] = [
    F(circle(12, 12, 10), 0.22),
    S(circle(12, 12, 10), 1.4, SOFT),
    F(circle(12, 6.6, 1.8)),
    S("M7,9.7H17M12,9.9V14M12,14L9.3,18.4M12,14l2.7,4.4", 1.9),
]
ICONS["airplay"] = [
    F(rrect(3, 4, 18, 13.4, 2.2), VOL),
    S("M7.6,17.4H5.2a2.2,2.2 0 0 1 -2.2,-2.2V6.2A2.2,2.2 0 0 1 5.2,4h13.6a2.2,2.2 0 0 1 2.2,2.2v9a2.2,2.2 0 0 1 -2.2,2.2h-2.4", 1.8),
    S("M9.2,11.6a4,4 0 0 1 5.6,0", 1.6, SOFT),
    FS("M12,14.3l4.8,6H7.2z", 1.2),
]
ICONS["av"] = [
    S("M9.2,1.8v4M14.8,1.8v4", 2),
    F(rrect(6, 5.6, 12, 7.4, 2)),
    F("M8.4,13h7.2l-1.2,4H9.6z", SOFT),
    S("M12,17v5", 2),
]
ICONS["google_tv"] = [
    F(rrect(2, 3.6, 20, 14, 2.2), VOL),
    S(rrect(2.9, 4.5, 18.2, 12.2, 1.6), 1.8),
    FS("M10.2,8.1v5l4.3,-2.5z", 1.2),
    S("M8,20.6h8", 2.1),
]
ICONS["add_tv"] = [   # Add a TV: a screen with a plus badge
    F(rrect(1.6, 4, 16.4, 12, 2), VOL),
    S(rrect(2.4, 4.8, 14.8, 10.4, 1.4), 1.7),
    S("M6.4,19.6h6.8", 2),
    F(circle(18.2, 16.2, 5.4) + poly(*[(18.2 + x, 16.2 + y) for x, y in (
        (-0.95, -3), (0.95, -3), (0.95, -0.95), (3, -0.95), (3, 0.95), (0.95, 0.95),
        (0.95, 3), (-0.95, 3), (-0.95, 0.95), (-3, 0.95), (-3, -0.95), (-0.95, -0.95))]), evenodd=True),
]
ICONS["livetv"] = [
    S("M8,2.4l4,3.8 4,-3.8", 1.7),
    F(rrect(2, 6.6, 20, 14.2, 2.2), VOL),
    S(rrect(2.9, 7.5, 18.2, 12.4, 1.6), 1.8),
    FS("M9.4,10.6v6l5,-3z", 1.2),
    F(circle(17.6, 10.4, 1.3)),
]
ICONS["joycons"] = [
    F("M10.6,2.4H8.2a5.2,5.2 0 0 0 -5.2,5.2v8.8a5.2,5.2 0 0 0 5.2,5.2h2.4z" + circle(6.9, 8.6, 1.8), evenodd=True),
    F("M13.4,2.4h2.4a5.2,5.2 0 0 1 5.2,5.2v8.8a5.2,5.2 0 0 1 -5.2,5.2h-2.4z", SOFT),
    F(circle(17.1, 15.4, 1.8)),
    F(circle(17.1, 6.9, 0.9) + circle(15.3, 8.7, 0.9) + circle(18.9, 8.7, 0.9) + circle(17.1, 10.5, 0.9)),
    F(rrect(5.8, 15, 2.2, 0.9, 0.4) + rrect(6.45, 14.35, 0.9, 2.2, 0.4)),
]
ICONS["lock"] = [
    S("M7.8,10.4V7.6a4.2,4.2 0 0 1 8.4,0v2.8", 2.1),
    F(rrect(4.4, 10, 15.2, 11.6, 2.6) +
      "M12,13.4a1.75,1.75 0 0 0 -0.85,3.28V18.9h1.7v-2.22A1.75,1.75 0 0 0 12,13.4z", evenodd=True),
]
ICONS["location"] = [
    F("M12,1.8a7.2,7.2 0 0 0 -7.2,7.2c0,5.2 7.2,12.8 7.2,12.8s7.2,-7.6 7.2,-12.8a7.2,7.2 0 0 0 -7.2,-7.2z"
      + circle(12, 9, 2.7), evenodd=True),
]
ICONS["more"] = [F(circle(5.2, 12, 2.1) + circle(12, 12, 2.1) + circle(18.8, 12, 2.1))]
ICONS["music"] = [
    F(circle(7.6, 17.6, 2.8) + circle(16.8, 15.6, 2.8)),
    S("M10.3,17.6V6.2M19.5,15.6V4.2", 1.8),
    F("M10.3,5.6L19.5,3.6V7.2L10.3,9.2z"),
    S("M10.3,11.4l9.2,-2", 1.4, SOFT),
]
ICONS["play_pause"] = [
    FS("M4,6v12l8.4,-6z", 1.6),
    F(rrect(14.3, 5.6, 2.7, 12.8, 1.1) + rrect(18.9, 5.6, 2.7, 12.8, 1.1)),
]
ICONS["skip_next"] = [
    FS("M5,6.2v11.6l8.6,-5.8z", 1.6),
    F(rrect(16, 5.6, 2.8, 12.8, 1.2)),
]
ICONS["skip_previous"] = [
    FS("M19,6.2v11.6l-8.6,-5.8z", 1.6),
    F(rrect(5.2, 5.6, 2.8, 12.8, 1.2)),
]
ICONS["search"] = [
    F(circle(10.4, 10.4, 6.4), 0.22),
    S(circle(10.4, 10.4, 6.4), 2.2),
    S(arc(10.4, 10.4, 3.6, 190, 260), 1.5, 0.75),
    S("M15.3,15.3L20.6,20.6", 3),
]
ICONS["tune"] = [
    S("M3,6.2H21M3,12H21M3,17.8H21", 1.8, 0.45),
    F(circle(15.2, 6.2, 2.4) + circle(8.2, 12, 2.4) + circle(13.4, 17.8, 2.4)),
]
_drop = "M12,2.8C12,2.8 5,10.3 5,14.7a7,7 0 0 0 14,0C19,10.3 12,2.8 12,2.8z"
ICONS["glass"] = [
    F(_drop, VOL),
    S(_drop, 1.8),
    S("M8.6,14.7a3.4,3.4 0 0 0 2.6,3.3", 1.6, 0.75),
]

# ---- weather (48 x 48, colour) ----

SUN_GRAD = ("radial", 24, 20, 14, ["#FFFFE7A0", "#FFFFA21A"])
MOON_GRAD = ("linear", 14, 8, 34, 34, ["#FFFFF6D6", "#FFE6C25E"])
CLOUD_LIGHT = ("linear", 16, 0, 16, 20, ["#FFFFFFFF", "#FFC9D3E2"])
CLOUD_GREY = ("linear", 16, 0, 16, 20, ["#FFE6EBF2", "#FF9EA9BB"])
CLOUD_DARK = ("linear", 16, 0, 16, 20, ["#FFB9C2D0", "#FF5F6A7E"])
DROP = ("linear", 0, 0, 0, 8, ["#FF8FD0FF", "#FF2C86EE"])


def sun(cx, cy, r, rays=True):
    layers = []
    if rays:
        d = "".join("M%s,%sL%s,%s" % (n(pt(cx, cy, r + 3.2, a)[0]), n(pt(cx, cy, r + 3.2, a)[1]),
                                     n(pt(cx, cy, r + 7.4, a)[0]), n(pt(cx, cy, r + 7.4, a)[1]))
                    for a in range(0, 360, 45))
        layers.append(S(d, 3, color="#FFFFC23A"))
    layers.append(F(circle(cx, cy, r), grad=("radial", cx - r * 0.3, cy - r * 0.3, r * 1.4,
                                              ["#FFFFE9A6", "#FFFFA218"])))
    layers.append(S(arc(cx, cy, r * 0.62, 195, 255), 2, 0.7, color="#FFFFFFFF"))
    return layers


def moon(cx, cy, r):
    return [
        F(crescent(cx, cy, r, r * 0.55, -r * 0.45, r * 0.85), grad=("linear", cx - r, cy - r, cx + r, cy + r,
                                                                      ["#FFFFF6D6", "#FFE3BC52"])),
        F(circle(cx - r * 0.45, cy + r * 0.25, r * 0.16) + circle(cx - r * 0.1, cy + r * 0.62, r * 0.11),
          0.35, color="#FFB08A2E"),
    ]


def cloud(tx, ty, s, grad, back=None):
    out = []
    if back:
        out.append(G(tx + 6 * s, ty - 4 * s, s * 0.8, F(CLOUD, grad=back)))
    out.append(G(tx, ty, s, F(CLOUD, grad=grad), S("M8,17.6H24", 1.4, 0.35, color="#FFFFFFFF")))
    return out


def drops(xs, y):
    return [G(x, y, 1, F("M2.2,0L0.3,5.2a2,2 0 1 0 3.7,1.4L4.6,0.6z", grad=DROP)) for x in xs]


WEATHER = {
    "sun": sun(24, 24, 9.5),
    "moon": moon(23, 24, 13) + [F(sparkle(38, 10, 2.6) + sparkle(33, 18, 1.6), color="#FFFFF3C4")],
    "partly_day": sun(18, 17, 7) + cloud(13, 22, 1.0, CLOUD_LIGHT),
    "partly_night": moon(18, 17, 9.5) + cloud(13, 22, 1.0, CLOUD_LIGHT),
    "cloud": cloud(6, 15, 1.1, CLOUD_LIGHT, back=CLOUD_GREY),
    "rain": cloud(7, 8, 1.05, CLOUD_GREY) + drops((13, 22, 31), 33),
    "snow": cloud(7, 8, 1.05, CLOUD_LIGHT) + [
        S("".join("M%s,%sL%s,%s" % (n(pt(cx, 38, 4, a)[0]), n(pt(cx, 38, 4, a)[1]),
                                   n(pt(cx, 38, 4, a + 180)[0]), n(pt(cx, 38, 4, a + 180)[1]))
                  for cx in (15, 33) for a in (0, 60, 120)), 1.8, color="#FFCFEBFF"),
        F(circle(24, 41, 1.8), color="#FFCFEBFF"),
    ],
    "storm": cloud(7, 6, 1.05, CLOUD_DARK) + [
        FS("M25.5,26L18,36.5h5.5L20.5,45 30.5,33h-5.8l3.6,-7z", 1.2) | {"color": "#FFFFC21A",
                                                                         "grad": ("linear", 0, 26, 0, 45, ["#FFFFEA6A", "#FFFFA800"])},
    ] + drops((11, 33), 31),
    "fog": cloud(7, 6, 1.05, CLOUD_GREY) + [
        S("M7,33H33M13,38.5H41M9,44H29", 2.6, 0.75, color="#FFD3DAE5"),
    ],
}


# ---- writing ----

def size_of(name):
    try:
        s = open(os.path.join(DRAWABLE, name + ".xml"), encoding="utf-8").read()
        w = re.search(r'android:width="([^"]+)"', s).group(1)
        h = re.search(r'android:height="([^"]+)"', s).group(1)
        return w, h
    except Exception:
        return None


def argb(c):
    return c or "#FFFFFFFF"


def xml_grad(g):
    kind = g[0]
    if kind == "linear":
        _, x1, y1, x2, y2, (c1, c2) = g
        attrs = 'android:type="linear" android:startX="%s" android:startY="%s" android:endX="%s" android:endY="%s"' % (
            n(x1), n(y1), n(x2), n(y2))
    else:
        _, cx, cy, r, (c1, c2) = g
        attrs = 'android:type="radial" android:centerX="%s" android:centerY="%s" android:gradientRadius="%s"' % (
            n(cx), n(cy), n(r))
    return ('        <aapt:attr name="android:fillColor">\n            <gradient %s\n                android:startColor="%s" '
            'android:endColor="%s" />\n        </aapt:attr>\n' % (attrs, c1, c2))


def xml_layer(l, indent="    "):
    if "group" in l:
        tx, ty, s = l["group"]
        inner = "".join(xml_layer(x, indent + "    ") for x in l["layers"])
        return '%s<group android:translateX="%s" android:translateY="%s" android:scaleX="%s" android:scaleY="%s">\n%s%s</group>\n' % (
            indent, n(tx), n(ty), n(s), n(s), inner, indent)
    a = []
    grad = l.get("grad")
    if l.get("fill"):
        if not grad:
            a.append('android:fillColor="%s"' % argb(l.get("color")))
        if l["a"] < 1:
            a.append('android:fillAlpha="%s"' % n(l["a"]))
        if l.get("evenodd"):
            a.append('android:fillType="evenOdd"')
    if l.get("stroke"):
        a.append('android:strokeColor="%s"' % argb(l.get("color")))
        a.append('android:strokeWidth="%s"' % n(l["stroke"]))
        a.append('android:strokeLineCap="round" android:strokeLineJoin="round"')
        if l["a"] < 1:
            a.append('android:strokeAlpha="%s"' % n(l["a"]))
    attrs = ("\n" + indent + "    ").join(a + ['android:pathData="%s"' % l["d"]])
    if grad:
        return "%s<path %s>\n%s%s</path>\n" % (indent, attrs, xml_grad(grad).replace("        ", indent + "    ", 1), indent)
    return "%s<path %s />\n" % (indent, attrs)


def write_xml(name, layers, viewport, default_size, note):
    size = size_of(name) or (default_size, default_size)
    colour = any(l.get("grad") or "group" in l for l in layers)
    ns = ' xmlns:aapt="http://schemas.android.com/aapt"' if colour else ""
    body = "".join(xml_layer(l) for l in layers)
    out = ('<?xml version="1.0" encoding="utf-8"?>\n<!-- %s Drawn by design/make_icons.py; edit there. -->\n'
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"%s\n'
           '    android:width="%s" android:height="%s"\n    android:viewportWidth="%d" android:viewportHeight="%d">\n%s</vector>\n'
           % (note, ns, size[0], size[1], viewport, viewport, body))
    with open(os.path.join(DRAWABLE, name + ".xml"), "w", encoding="utf-8", newline="\n") as f:
        f.write(out)


_ids = __import__("itertools").count()


def svg_layer(l, ids, tint):
    if "group" in l:
        tx, ty, s = l["group"]
        return '<g transform="translate(%s %s) scale(%s)">%s</g>' % (tx, ty, s, "".join(svg_layer(x, ids, tint) for x in l["layers"]))
    c = l.get("color")
    col = tint if not c else "#" + c[3:]
    defs = ""
    fill = "none"
    if l.get("fill"):
        fill = col
        g = l.get("grad")
        if g:
            gid = "g%d" % next(_ids)
            if g[0] == "linear":
                _, x1, y1, x2, y2, (c1, c2) = g
                defs = '<linearGradient id="%s" gradientUnits="userSpaceOnUse" x1="%s" y1="%s" x2="%s" y2="%s"><stop offset="0" stop-color="#%s"/><stop offset="1" stop-color="#%s"/></linearGradient>' % (gid, x1, y1, x2, y2, c1[3:], c2[3:])
            else:
                _, cx, cy, r, (c1, c2) = g
                defs = '<radialGradient id="%s" gradientUnits="userSpaceOnUse" cx="%s" cy="%s" r="%s"><stop offset="0" stop-color="#%s"/><stop offset="1" stop-color="#%s"/></radialGradient>' % (gid, cx, cy, r, c1[3:], c2[3:])
            fill = "url(#%s)" % gid
    a = 'd="%s" fill="%s"' % (l["d"], fill)
    if l.get("fill") and l["a"] < 1:
        a += ' fill-opacity="%s"' % l["a"]
    if l.get("evenodd"):
        a += ' fill-rule="evenodd"'
    if l.get("stroke"):
        a += ' stroke="%s" stroke-width="%s" stroke-linecap="round" stroke-linejoin="round"' % (col, l["stroke"])
        if l["a"] < 1:
            a += ' stroke-opacity="%s"' % l["a"]
    return defs + "<path %s/>" % a


def main():
    for name, layers in ICONS.items():
        write_xml("ic_" + name, layers, 24, "24dp", "Icon: %s." % name.replace("_", " "))
    for name, layers in WEATHER.items():
        write_xml("wx_" + name, layers, 48, "36dp", "Weather: %s." % name.replace("_", " "))
    if len(sys.argv) > 1:
        cells = []
        for name, layers in ICONS.items():
            for bg, tint in (("#3b3f48", "#ffffff"), ("#ffffff", "#101218"), ("#0a84ff", "#ffffff")):
                ids = []
                svg = "".join(svg_layer(l, ids, tint) for l in layers)
                cells.append('<div class="c" style="background:%s"><svg viewBox="0 0 24 24" width="44" height="44">%s</svg></div>' % (bg, svg))
            cells.append('<div class="n">%s</div>' % name)
        for name, layers in WEATHER.items():
            ids = []
            svg = "".join(svg_layer(l, ids, "#fff") for l in layers)
            cells.append('<div class="w"><svg viewBox="0 0 48 48" width="96" height="96">%s</svg><div class="n">%s</div></div>' % (svg, name))
        html = ("<!doctype html><meta charset=utf-8><style>body{background:#15171c;color:#ccd;font:12px sans-serif;"
                "display:flex;flex-wrap:wrap;gap:6px;padding:12px}.c{width:76px;height:76px;border-radius:50%;"
                "display:flex;align-items:center;justify-content:center}.n{width:90px;align-self:center}"
                ".w{text-align:center;background:#262a33;border-radius:16px;padding:8px}</style>" + "".join(cells))
        with open(sys.argv[1], "w", encoding="utf-8") as f:
            f.write(html)


if __name__ == "__main__":
    main()
