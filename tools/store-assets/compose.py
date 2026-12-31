#!/usr/bin/env python3
"""Builds NetFlow's Google Play graphics and README images from real emulator captures.

    python3 tools/store-assets/compose.py                 # everything
    python3 tools/store-assets/compose.py icon feature    # selected targets
    python3 tools/store-assets/compose.py check           # only validate existing outputs

Targets: icon, feature, phone, tab7, tab10, readme, screens, check.
Pages are HTML/SVG rendered by headless Chrome with a fresh temporary profile; every output is
then checked with Pillow (size, colour mode, file size). Brand colours are read from the app's
own sources (Color.kt, res/values, the launcher vector) so the artwork follows the app.
Needs Pillow, Google Chrome and Roboto (OFL; see FONT_CANDIDATES or set NETFLOW_FONT).
"""
import base64
import html
import math
import os
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

from PIL import Image

HERE = pathlib.Path(__file__).resolve().parent
REPO = HERE.parents[1]
RES = REPO / "app/src/main/res"
COLOR_KT = REPO / "app/src/main/java/com/netflow/predict/ui/theme/Color.kt"
PLAY = REPO / "fastlane/metadata/android/en-US/images"
DOCS = REPO / "docs/images"
SHOTS = pathlib.Path(os.environ.get("NETFLOW_SHOTS", HERE / "captures"))
CHROME = os.environ.get("CHROME", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome")
FONT_CANDIDATES = [
    os.environ.get("NETFLOW_FONT", ""),
    "/Applications/Android Studio.app/Contents/plugins/design-tools/resources/layoutlib/data/fonts/Roboto-Regular.ttf",
    str(pathlib.Path.home() / "Library/Fonts/Roboto-VariableFont_wdth,wght.ttf"),
    "/usr/share/fonts/truetype/roboto/Roboto-Regular.ttf",
]
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
TMP = pathlib.Path(tempfile.mkdtemp(prefix="nf-compose."))

# ── Brand tokens (read from the app) ────────────────────────────────────────


def kotlin_palette():
    """`internal val DarkPrimary = Color(0xFF8F98FF)` → {"DarkPrimary": "#8F98FF"}."""
    found = re.findall(r"val\s+(\w+)\s*=\s*Color\(0x[0-9A-Fa-f]{2}([0-9A-Fa-f]{6})\)", COLOR_KT.read_text())
    return {name: "#" + rgb.upper() for name, rgb in found}


def resource_colors():
    colors = {}
    for xml_file in (RES / "values").glob("*.xml"):
        for node in ET.parse(xml_file).getroot().iter("color"):
            colors[node.get("name")] = node.text.strip()
    return colors


K = kotlin_palette()
R = resource_colors()


def android_color(value):
    """Resolves '@color/x' and converts #AARRGGBB / #RRGGBB to (css hex, opacity)."""
    while value.startswith("@color/"):
        value = R[value.removeprefix("@color/")]
    digits = value.lstrip("#")
    if len(digits) == 8:
        return "#" + digits[2:].upper(), int(digits[:2], 16) / 255
    return "#" + digits[-6:].upper(), 1.0


BG = K["DarkBackground"]                         # app window / screen background
ACCENT = K["DarkPrimary"]                        # indigo accent (BrandMark, upload)
ON_ACCENT = K["DarkOnPrimary"]                   # pulse line on the in-app mark
ACCENT_CONTAINER = K["DarkPrimaryContainer"]
TEXT = K["DarkOnSurface"]
TEXT_VARIANT = K["DarkOnSurfaceVariant"]
LAUNCHER_BG = android_color("@color/ic_launcher_background")[0]
CATEGORY = [K["DarkCategoryAdvertising"], K["DarkCategoryAi"], K["DarkCategoryCdn"],
            K["DarkCategoryPlatform"], K["DarkCategoryAnalytics"], K["DarkTertiary"]]

# Deep indigo backdrop shared by every graphic: the launcher background lifted towards the accent
# container, so it reads as brand colour (not black) next to Play's dark theme.
BACKDROP_TOP = "#1A1F4D"
BACKDROP_MID = "#12163A"
BACKDROP_LOW = "#0C0F24"

# ── Brand mark ───────────────────────────────────────────────────────────────


def vector_to_svg(xml_path):
    """Converts an Android VectorDrawable (groups + paths) to SVG markup. Returns (vw, vh, markup)."""
    root = ET.parse(xml_path).getroot()
    a = lambda node, name, default=None: node.get(ANDROID_NS + name, default)

    def convert(node):
        out = []
        for child in node:
            if child.tag == "group":
                px, py = float(a(child, "pivotX", 0)), float(a(child, "pivotY", 0))
                tx, ty = float(a(child, "translateX", 0)), float(a(child, "translateY", 0))
                sx, sy = float(a(child, "scaleX", 1)), float(a(child, "scaleY", 1))
                rot = float(a(child, "rotation", 0))
                # VectorDrawable order: scale, rotate (around the pivot), then translate.
                transform = f"translate({tx + px} {ty + py}) rotate({rot}) scale({sx} {sy}) translate({-px} {-py})"
                out.append(f'<g transform="{transform}">{convert(child)}</g>')
            elif child.tag == "path":
                attrs = [f'd="{a(child, "pathData")}"']
                if a(child, "fillColor"):
                    color, alpha = android_color(a(child, "fillColor"))
                    alpha *= float(a(child, "fillAlpha", 1))
                    attrs.append(f'fill="{color}" fill-opacity="{alpha:.3f}"')
                else:
                    attrs.append('fill="none"')
                if a(child, "strokeColor"):
                    color, alpha = android_color(a(child, "strokeColor"))
                    alpha *= float(a(child, "strokeAlpha", 1))
                    attrs.append(f'stroke="{color}" stroke-opacity="{alpha:.3f}" '
                                 f'stroke-width="{a(child, "strokeWidth", 0)}" '
                                 f'stroke-linecap="{a(child, "strokeLineCap", "butt")}" '
                                 f'stroke-linejoin="{a(child, "strokeLineJoin", "miter")}"')
                out.append(f'<path {" ".join(attrs)}/>')
        return "".join(out)

    return float(a(root, "viewportWidth")), float(a(root, "viewportHeight")), convert(root)


def brand_mark_paths():
    """Shield and pulse path data of the in-app BrandMark (24-unit grid)."""
    source = (REPO / "app/src/main/java/com/netflow/predict/ui/components/BrandMark.kt").read_text()
    shield = "".join(re.findall(r'"([^"]*)"', source.split("ShieldPathData =")[1].split("\n\n")[0]))
    pulse = re.search(r'PulsePathData = "([^"]*)"', source).group(1)
    return shield, pulse


def brand_mark_svg(size, gid="mark"):
    """The in-app BrandMark: accent shield with a vertical fade to 78 % and an on-accent pulse."""
    shield, pulse = brand_mark_paths()
    return (f'<svg width="{size}" height="{size}" viewBox="0 0 24 24" aria-hidden="true">'
            f'<defs><linearGradient id="{gid}" x1="0" y1="0" x2="0" y2="24" gradientUnits="userSpaceOnUse">'
            f'<stop offset="0" stop-color="{ACCENT}"/><stop offset="1" stop-color="{ACCENT}" stop-opacity=".78"/>'
            f'</linearGradient></defs><path d="{shield}" fill="url(#{gid})"/>'
            f'<path d="{pulse}" fill="none" stroke="{ON_ACCENT}" stroke-width="1.7" '
            f'stroke-linecap="round" stroke-linejoin="round"/></svg>')

# ── Rendering ────────────────────────────────────────────────────────────────


def font_path():
    for candidate in FONT_CANDIDATES:
        if candidate and pathlib.Path(candidate).is_file():
            return pathlib.Path(candidate)
    sys.exit("Roboto not found: set NETFLOW_FONT to a Roboto (variable) .ttf")


FONT_CSS = None


def font_css():
    global FONT_CSS
    if FONT_CSS is None:
        data = base64.b64encode(font_path().read_bytes()).decode()
        FONT_CSS = (f"@font-face{{font-family:NFSans;font-weight:100 900;"
                    f"src:url(data:font/ttf;base64,{data}) format('truetype')}}")
    return FONT_CSS


def render(body, width, height, dest, alpha=False):
    """Renders `body` at width×height with headless Chrome and saves an optimised PNG."""
    page = TMP / f"{dest.parent.name}_{dest.stem}.html"
    page.write_text(
        "<!doctype html><html><head><meta charset='utf-8'><style>" + font_css() +
        f"*{{margin:0;padding:0;box-sizing:border-box}}"
        f"html,body{{width:{width}px;height:{height}px;overflow:hidden;background:{BG};"
        f"font-family:NFSans,monospace;-webkit-font-smoothing:antialiased;text-rendering:geometricPrecision}}"
        f"</style></head><body>{body}</body></html>")
    profile = pathlib.Path(tempfile.mkdtemp(prefix="nf-chrome-profile."))
    raw = TMP / f"{dest.parent.name}_{dest.stem}.raw.png"
    try:
        subprocess.run([CHROME, "--headless=new", "--disable-gpu", "--hide-scrollbars",
                        "--force-device-scale-factor=1", f"--user-data-dir={profile}",
                        "--no-first-run", "--no-default-browser-check", "--virtual-time-budget=4000",
                        f"--window-size={width},{height}", f"--screenshot={raw}", page.as_uri()],
                       check=True, capture_output=True, timeout=180)
    finally:
        shutil.rmtree(profile, ignore_errors=True)
    image = Image.open(raw)
    if image.size != (width, height):
        sys.exit(f"{dest}: Chrome produced {image.size}, expected {(width, height)}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    image.convert("RGBA" if alpha else "RGB").save(dest, optimize=True)
    print(f"  {dest.relative_to(REPO)}  {width}×{height}")


def staged(image_path):
    """Copies a capture next to the pages so <img> can load it by relative URL."""
    target = TMP / f"{image_path.parent.name}_{image_path.name}"
    Image.open(image_path).convert("RGB").save(target)
    return target.name

# ── Play icon ────────────────────────────────────────────────────────────────


def icon():
    """512×512 32-bit icon: the adaptive icon's inner 72 dp (of 108 dp) mapped to the full square."""
    vw, vh, foreground = vector_to_svg(RES / "drawable/ic_launcher_foreground.xml")
    inset = (vw - 72) / 2                      # 18 dp of the 108 dp canvas sit outside the visible area
    svg = (f'<svg width="512" height="512" viewBox="{inset} {inset} {vw - 2 * inset} {vh - 2 * inset}" '
           f'style="display:block"><rect x="0" y="0" width="{vw}" height="{vh}" fill="{LAUNCHER_BG}"/>'
           f'{foreground}</svg>')
    render(svg, 512, 512, PLAY / "icon.png", alpha=True)

# ── Feature graphic ──────────────────────────────────────────────────────────


def cubic(p0, p1, p2, p3, t):
    u = 1 - t
    return tuple(u ** 3 * a + 3 * u * u * t * b + 3 * u * t * t * c + t ** 3 * d for a, b, c, d in zip(p0, p1, p2, p3))


def flow_network(width, height, apps, servers, links, centre_fade):
    """Apps on the left edge, servers on the right, curved flows between them fading out in the centre."""
    parts = [f'<defs><radialGradient id="fade" cx="{width / 2}" cy="{height / 2}" r="{centre_fade}" '
             f'gradientUnits="userSpaceOnUse"><stop offset="0" stop-color="#fff" stop-opacity=".06"/>'
             f'<stop offset=".62" stop-color="#fff" stop-opacity=".22"/><stop offset="1" stop-color="#fff"/>'
             f'</radialGradient><mask id="edges"><rect width="{width}" height="{height}" fill="url(#fade)"/></mask>']
    for i, (a, s) in enumerate(links):
        parts.append(f'<linearGradient id="l{i}" gradientUnits="userSpaceOnUse" x1="{apps[a][0]}" y1="0" '
                     f'x2="{servers[s][0]}" y2="0"><stop offset="0" stop-color="{ACCENT}"/>'
                     f'<stop offset="1" stop-color="{servers[s][2]}"/></linearGradient>')
    parts.append('</defs><g mask="url(#edges)">')
    for i, (a, s) in enumerate(links):
        (ax, ay), (sx, sy, colour) = apps[a], servers[s]
        p0, p3 = (ax + 24, ay), (sx - 16, sy)
        p1, p2 = (ax + (sx - ax) * .42, ay), (sx - (sx - ax) * .42, sy)
        parts.append(f'<path d="M{p0[0]},{p0[1]} C{p1[0]},{p1[1]} {p2[0]},{p2[1]} {p3[0]},{p3[1]}" '
                     f'fill="none" stroke="url(#l{i})" stroke-width="2" stroke-opacity=".7"/>')
        for t, r in ((.07 + .03 * (i % 3), 3.2), (.9 - .025 * (i % 4), 3.6)):
            x, y = cubic(p0, p1, p2, p3, t)
            dot = ACCENT if t < .5 else colour
            parts.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="{r}" fill="{dot}"/>')
    parts.append('</g>')
    for x, y in apps:
        parts.append(f'<rect x="{x - 22}" y="{y - 22}" width="44" height="44" rx="12" fill="#1C2130" '
                     f'stroke="{ACCENT}" stroke-opacity=".45" stroke-width="2"/>'
                     f'<rect x="{x - 9}" y="{y - 9}" width="18" height="18" rx="5" fill="{ACCENT}" fill-opacity=".55"/>')
    for x, y, colour in servers:
        parts.append(f'<circle cx="{x}" cy="{y}" r="19" fill="{colour}" fill-opacity=".14" stroke="{colour}" '
                     f'stroke-opacity=".5" stroke-width="2"/><circle cx="{x}" cy="{y}" r="7.5" fill="{colour}"/>')
    return "".join(parts)


def feature():
    """1024×500 feature graphic: brand lockup centred, network motif restricted to the edges."""
    w, h = 1024, 500
    apps = [(58, 92), (58, 196), (58, 304), (58, 408)]
    servers = [(968, 70), (968, 160), (968, 250), (968, 340), (968, 430)]
    servers = [(x, y, CATEGORY[i]) for i, (x, y) in enumerate(servers)]
    links = [(0, 0), (0, 2), (1, 1), (1, 3), (2, 2), (2, 4), (3, 3), (3, 1)]
    network = flow_network(w, h, apps, servers, links, centre_fade=470)
    body = f'''
    <div style="position:absolute;inset:0;background:
         radial-gradient(520px 360px at 50% 50%, {ACCENT_CONTAINER}99 0%, transparent 100%),
         linear-gradient(160deg, {BACKDROP_TOP} 0%, {BACKDROP_MID} 48%, {BACKDROP_LOW} 100%)"></div>
    <svg style="position:absolute;inset:0" width="{w}" height="{h}">{network}</svg>
    <div style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;gap:38px;padding-bottom:4px">
      <div style="width:168px;height:168px;filter:drop-shadow(0 14px 34px rgba(0,0,0,.45)) drop-shadow(0 0 40px {ACCENT}55)">
        {brand_mark_svg(168, "fg")}</div>
      <div style="display:flex;flex-direction:column">
        <div style="font-size:118px;font-weight:700;letter-spacing:-3.5px;line-height:1;color:#F4F5FB">NetFlow</div>
        <div style="margin-top:20px;font-size:37px;font-weight:500;line-height:1.24;letter-spacing:-.2px;color:#D3D7F7">
          See what your apps send —<br>and where it goes.</div>
      </div>
    </div>'''
    render(body, w, h, PLAY / "featureGraphic.png")

# ── Framed screenshots ───────────────────────────────────────────────────────

# (capture name, headline). *Starred* words are drawn in the accent colour.
PHONE = [
    ("home", "See what your apps *send*"),
    ("activity", "Every connection, *every app*"),
    ("connection", "Catch *personal data* leaks"),
    ("insights", "Alerts for *uploads and AI*"),
    ("apps", "Know which apps *talk most*"),
    ("app-detail", "*Block* trackers or whole apps"),
    ("dns", "Every *DNS lookup*, logged"),
    ("settings", "*Encrypted.* Nothing uploaded."),
]
TABLET = ["home", "activity", "connection", "insights"]
HEADLINES = dict(PHONE)

# Canvas size per set. Phones: 1080×1920 (9:16). Tablets: 9:16 as Play asks for large screens.
SETS = {
    "phone": dict(folder="phoneScreenshots", size=(1080, 1920), names=[n for n, _ in PHONE]),
    "tab7": dict(folder="sevenInchScreenshots", size=(1260, 2240), names=TABLET),
    "tab10": dict(folder="tenInchScreenshots", size=(1620, 2880), names=TABLET),
}


def headline_html(text):
    escaped = html.escape(text)
    return re.sub(r"\*(.+?)\*", lambda m: f'<span style="color:#A9B0FF">{m.group(1)}</span>', escaped)


def device(src, screen_w, screen_h, unit, shadow=True):
    """A plain rounded device body (no specific model) around a capture."""
    bezel = round(13 * unit)
    radius = round(52 * unit)
    glow = (f"box-shadow:0 {round(36 * unit)}px {round(90 * unit)}px rgba(0,0,0,.55),"
            f"0 0 {round(110 * unit)}px {ACCENT}26;") if shadow else ""
    return (f'<div style="padding:{bezel}px;border-radius:{radius + bezel}px;'
            f'background:linear-gradient(180deg,#262B3A,#14171F 18%,#0E1016 82%,#1E2230);{glow}'
            f'outline:{max(1, round(1.5 * unit))}px solid rgba(255,255,255,.13);outline-offset:-{max(1, round(1.5 * unit))}px">'
            f'<div style="width:{screen_w}px;height:{screen_h}px;border-radius:{radius}px;overflow:hidden;'
            f'background:{BG};box-shadow:0 0 0 {max(1, round(1 * unit))}px rgba(0,0,0,.9)">'
            f'<img src="{src}" style="display:block;width:100%;height:100%"></div></div>')


def backdrop():
    return (f'<div style="position:absolute;inset:0;background:'
            f'radial-gradient(80% 34% at 50% 6%, {ACCENT_CONTAINER}B3 0%, transparent 100%),'
            f'radial-gradient(70% 40% at 50% 78%, {ACCENT_CONTAINER}33 0%, transparent 100%),'
            f'linear-gradient(180deg, {BACKDROP_TOP} 0%, {BACKDROP_MID} 38%, {BACKDROP_LOW} 100%)"></div>')


def framed_slide(capture, headline, width, height):
    unit = width / 1080
    shot = Image.open(capture)
    sw, sh = shot.size
    top = round(318 * unit)                    # headline band (≈ 16 % of the height)
    bottom = round(52 * unit)
    bezel = round(13 * unit)
    screen_h = height - top - bottom - 2 * bezel
    screen_w = round(sw * screen_h / sh)
    if screen_w + 2 * bezel > width * .92:     # wide tablet captures: fit the width instead
        screen_w = round(width * .92) - 2 * bezel
        screen_h = round(sh * screen_w / sw)
    # Every headline is set on two balanced lines (narrow measure), centred in the band above the device.
    return f'''{backdrop()}
    <div style="position:absolute;left:0;right:0;top:0;height:{top - round(8 * unit)}px;display:flex;
         align-items:center;justify-content:center">
      <div style="max-width:{round(800 * unit)}px;text-align:center;font-size:{round(84 * unit)}px;font-weight:700;
           line-height:1.08;letter-spacing:{-1.6 * unit:.2f}px;color:#F4F5FB;text-wrap:balance">{headline_html(headline)}</div>
    </div>
    <div style="position:absolute;top:{top}px;left:0;right:0;display:flex;justify-content:center">
      {device(staged(capture), screen_w, screen_h, unit)}</div>'''


def framed(kind):
    spec = SETS[kind]
    width, height = spec["size"]
    for number, name in enumerate(spec["names"], 1):
        capture = SHOTS / kind / f"{name}.png"
        render(framed_slide(capture, HEADLINES[name], width, height), width, height,
               PLAY / spec["folder"] / f"{number}.png")

# ── README images ────────────────────────────────────────────────────────────


def readme():
    """≈1800×1000 hero: Home, Activity and connection detail side by side."""
    w, h = 1800, 1000
    screen_h = 820
    phones = []
    for name in ("home", "activity", "connection"):
        capture = SHOTS / "phone" / f"{name}.png"
        sw, sh = Image.open(capture).size
        phones.append(device(staged(capture), round(sw * screen_h / sh), screen_h, unit=.62))
    body = f'''{backdrop()}
    <div style="position:absolute;inset:0;display:flex;align-items:center;justify-content:center;gap:96px;padding-top:6px">
      {"".join(phones)}</div>'''
    render(body, w, h, DOCS / "readme-hero.png")


def screens():
    """The raw phone captures at 540 px wide for docs."""
    for name, _ in PHONE:
        image = Image.open(SHOTS / "phone" / f"{name}.png").convert("RGB")
        small = image.resize((540, round(image.height * 540 / image.width)), Image.LANCZOS)
        dest = DOCS / "screens" / f"{name}.png"
        dest.parent.mkdir(parents=True, exist_ok=True)
        small.save(dest, optimize=True)
        print(f"  {dest.relative_to(REPO)}  {small.width}×{small.height}")

# ── Validation ───────────────────────────────────────────────────────────────


def check():
    """Checks every output against the Play Console limits and prints a summary."""
    problems = []

    def expect(path, size=None, mode=None, max_bytes=8 * 1024 * 1024, ratio=None):
        if not path.is_file():
            problems.append(f"missing {path.relative_to(REPO)}")
            return
        image = Image.open(path)
        image.load()
        nbytes = path.stat().st_size
        line = f"{str(path.relative_to(REPO)):62} {image.width:>4}×{image.height:<4} {image.mode:5} {nbytes / 1024:8.0f} KB"
        print(line)
        if size and image.size != size:
            problems.append(f"{path.name}: size {image.size} != {size}")
        if mode and image.mode != mode:
            problems.append(f"{path.name}: mode {image.mode} != {mode}")
        if nbytes > max_bytes:
            problems.append(f"{path.name}: {nbytes} bytes > {max_bytes}")
        if ratio and max(image.size) > ratio * min(image.size):
            problems.append(f"{path.name}: long side more than {ratio}× the short side")
        if mode == "RGBA" and image.getextrema()[3][0] < 255:
            problems.append(f"{path.name}: icon has transparent pixels")

    expect(PLAY / "icon.png", (512, 512), "RGBA", max_bytes=1024 * 1024)
    expect(PLAY / "featureGraphic.png", (1024, 500), "RGB", max_bytes=15 * 1024 * 1024)
    for kind, spec in SETS.items():
        for number in range(1, len(spec["names"]) + 1):
            expect(PLAY / spec["folder"] / f"{number}.png", spec["size"], "RGB", ratio=2)
    expect(DOCS / "readme-hero.png", (1800, 1000), "RGB")
    for name, _ in PHONE:
        expect(DOCS / "screens" / f"{name}.png", (540, 1200), "RGB")
    if problems:
        sys.exit("FAILED:\n  " + "\n  ".join(problems))
    print("all outputs OK")


TARGETS = {"icon": icon, "feature": feature, "phone": lambda: framed("phone"), "tab7": lambda: framed("tab7"),
           "tab10": lambda: framed("tab10"), "readme": readme, "screens": screens, "check": check}

if __name__ == "__main__":
    chosen = sys.argv[1:] or list(TARGETS)
    unknown = [t for t in chosen if t not in TARGETS]
    if unknown:
        sys.exit(f"unknown target(s) {unknown}; choose from {list(TARGETS)}")
    for target in chosen:
        print(target)
        TARGETS[target]()
    shutil.rmtree(TMP, ignore_errors=True)
