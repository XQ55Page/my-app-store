#!/usr/bin/env python3
"""Draw an Android app's launcher icon from its source, the way the launcher shows it.

Usage: render_icon.py PROJECT_DIR OUT.png [SIZE]

Finds AndroidManifest.xml and its res/ folder, follows android:icon, and renders
adaptive icons (vector, shape, color and bitmap layers) to a square PNG of the visible
72dp area. Needs cairosvg.
"""
import base64
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
AAPT = "{http://schemas.android.com/aapt}"
DENSITY_ORDER = ["xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi", "ldpi", "nodpi", ""]


class Project:
    def __init__(self, root):
        manifests = [m for m in glob.glob(os.path.join(root, "**", "AndroidManifest.xml"), recursive=True)
                     if "/build/" not in m and "/test" not in m and "/androidTest/" not in m]
        manifests.sort(key=lambda m: ("/main/" not in m, len(m)))
        self.manifest = manifests[0]
        self.res = os.path.join(os.path.dirname(self.manifest), "res")
        self.colors = {}
        for f in glob.glob(os.path.join(self.res, "values*", "*.xml")):
            if os.path.basename(os.path.dirname(f)) not in ("values", "values-v26"):
                continue
            try:
                for c in ET.parse(f).getroot().iter("color"):
                    self.colors[c.get("name")] = (c.text or "").strip()
            except ET.ParseError:
                pass

    def icon_ref(self):
        root = ET.parse(self.manifest).getroot()
        app = root.find("application")
        return app.get(A + "icon") or app.get(A + "roundIcon")

    def resolve(self, ref):
        """@mipmap/x or @drawable/x -> best file path."""
        kind, name = ref.lstrip("@").split("/", 1)
        files = []
        for d in glob.glob(os.path.join(self.res, kind + "*")) + glob.glob(os.path.join(self.res, "drawable*")) \
                + glob.glob(os.path.join(self.res, "mipmap*")):
            for ext in (".xml", ".png", ".webp"):
                p = os.path.join(d, name + ext)
                if os.path.exists(p):
                    files.append(p)
        if not files:
            raise FileNotFoundError(ref)

        def rank(p):
            q = os.path.basename(os.path.dirname(p))
            xml = p.endswith(".xml")
            anydpi = "anydpi" in q
            dens = next((i for i, d in enumerate(DENSITY_ORDER) if d and d in q), len(DENSITY_ORDER))
            v = int((re.search(r"-v(\d+)", q) or [0, 0])[1])
            return (not (xml and (anydpi or "drawable" in q)), dens if not xml else 0, -v)
        return sorted(set(files), key=rank)[0]

    def color(self, value):
        value = (value or "").strip()
        if value.startswith("@color/"):
            return self.color(self.colors.get(value[7:], "#000000"))
        if value.startswith("@android:color/"):
            return {"white": ("#FFFFFF", 1), "black": ("#000000", 1), "transparent": ("#000000", 0)}.get(value[15:], ("#000000", 1))
        h = value.lstrip("#")
        if len(h) in (3, 4):
            h = "".join(c * 2 for c in h)
        if len(h) == 8:
            return "#" + h[2:], int(h[:2], 16) / 255
        if len(h) == 6:
            return "#" + h, 1.0
        return "#000000", 1.0


class Svg:
    def __init__(self, project):
        self.p = project
        self.defs = []
        self.n = 0

    def uid(self):
        self.n += 1
        return f"i{self.n}"

    def gradient(self, g, box=(0, 0, 108, 108)):
        gid = self.uid()
        stops = []
        items = g.findall("item")
        if items:
            for it in items:
                c, a = self.p.color(it.get(A + "color"))
                stops.append((float(it.get(A + "offset", 0)), c, a))
        else:
            cols = [g.get(A + "startColor"), g.get(A + "centerColor"), g.get(A + "endColor")]
            cols = [c for c in cols if c]
            for i, c in enumerate(cols):
                col, a = self.p.color(c)
                stops.append((i / max(1, len(cols) - 1), col, a))
        st = "".join(f'<stop offset="{o}" stop-color="{c}" stop-opacity="{a}"/>' for o, c, a in stops)
        t = g.get(A + "type", "linear")
        if t == "radial":
            cx, cy = g.get(A + "centerX", "54"), g.get(A + "centerY", "54")
            r = g.get(A + "gradientRadius", "54")
            self.defs.append(f'<radialGradient id="{gid}" gradientUnits="userSpaceOnUse" cx="{cx}" cy="{cy}" r="{r}">{st}</radialGradient>')
        elif g.get(A + "startX") is not None:
            self.defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{g.get(A + "startX")}" '
                             f'y1="{g.get(A + "startY", 0)}" x2="{g.get(A + "endX", 0)}" y2="{g.get(A + "endY", 0)}">{st}</linearGradient>')
        else:  # shape gradient: angle in degrees, 0 = left to right, counter-clockwise
            import math
            ang = math.radians(float(g.get(A + "angle", 0)))
            x0, y0, x1, y1 = box
            cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
            dx, dy = math.cos(ang) * (x1 - x0) / 2, -math.sin(ang) * (y1 - y0) / 2
            self.defs.append(f'<linearGradient id="{gid}" gradientUnits="userSpaceOnUse" x1="{cx - dx}" y1="{cy - dy}" '
                             f'x2="{cx + dx}" y2="{cy + dy}">{st}</linearGradient>')
        return f"url(#{gid})"

    def paint(self, el, attr):
        """fillColor / strokeColor as attribute or aapt:attr gradient."""
        for aa in el.findall(AAPT + "attr"):
            if aa.get("name") == "android:" + attr:
                g = aa.find("gradient")
                if g is not None:
                    return self.gradient(g), 1.0
        v = el.get(A + attr)
        if not v:
            return None, 0
        return self.p.color(v)

    def vector(self, root):
        vw = float(root.get(A + "viewportWidth", 108))
        vh = float(root.get(A + "viewportHeight", 108))
        body = self.vchildren(root)
        alpha = root.get(A + "alpha", "1")
        return f'<g opacity="{alpha}" transform="scale({108 / vw} {108 / vh})">{body}</g>'

    def vchildren(self, el):
        out, clip = [], None
        for ch in el:
            tag = ch.tag
            if tag == "clip-path":
                cid = self.uid()
                self.defs.append(f'<clipPath id="{cid}"><path d="{ch.get(A + "pathData")}"/></clipPath>')
                clip = cid
            elif tag == "group":
                tx, ty = float(ch.get(A + "translateX", 0)), float(ch.get(A + "translateY", 0))
                px, py = float(ch.get(A + "pivotX", 0)), float(ch.get(A + "pivotY", 0))
                sx, sy = ch.get(A + "scaleX", "1"), ch.get(A + "scaleY", "1")
                rot = ch.get(A + "rotation", "0")
                tr = f"translate({tx + px} {ty + py}) rotate({rot}) scale({sx} {sy}) translate({-px} {-py})"
                out.append(f'<g transform="{tr}">{self.vchildren(ch)}</g>')
            elif tag == "path":
                d = ch.get(A + "pathData")
                if not d:
                    continue
                fill, fa = self.paint(ch, "fillColor")
                stroke, sa = self.paint(ch, "strokeColor")
                attrs = [f'd="{d}"', f'fill="{fill or "none"}"']
                if fill:
                    attrs.append(f'fill-opacity="{fa * float(ch.get(A + "fillAlpha", 1))}"')
                if ch.get(A + "fillType", "nonZero").lower() == "evenodd":
                    attrs.append('fill-rule="evenodd"')
                if stroke:
                    attrs += [f'stroke="{stroke}"', f'stroke-opacity="{sa * float(ch.get(A + "strokeAlpha", 1))}"',
                              f'stroke-width="{ch.get(A + "strokeWidth", 0)}"',
                              f'stroke-linecap="{ch.get(A + "strokeLineCap", "butt").lower()}"',
                              f'stroke-linejoin="{ch.get(A + "strokeLineJoin", "miter").lower()}"']
                out.append(f'<path {" ".join(attrs)}/>')
        inner = "".join(out)
        return f'<g clip-path="url(#{clip})">{inner}</g>' if clip else inner

    def shape(self, root):
        g = root.find("gradient")
        if g is not None:
            fill = self.gradient(g)
        else:
            s = root.find("solid")
            fill = self.p.color(s.get(A + "color"))[0] if s is not None else "none"
        if root.get(A + "shape", "rectangle") == "oval":
            return f'<ellipse cx="54" cy="54" rx="54" ry="54" fill="{fill}"/>'
        return f'<rect width="108" height="108" fill="{fill}"/>'

    def layer(self, ref, inset=0):
        if ref.startswith("#") or ref.startswith("@color/") or ref.startswith("@android:color/"):
            c, a = self.p.color(ref)
            return f'<rect width="108" height="108" fill="{c}" fill-opacity="{a}"/>'
        path = self.p.resolve(ref)
        if not path.endswith(".xml"):
            data = base64.b64encode(open(path, "rb").read()).decode()
            mime = "image/png" if path.endswith(".png") else "image/webp"
            return f'<image width="108" height="108" href="data:{mime};base64,{data}"/>'
        root = ET.parse(path).getroot()
        if root.tag == "vector":
            return self.vector(root)
        if root.tag == "shape":
            return self.shape(root)
        if root.tag == "inset":
            return self.layer(root.get(A + "drawable"))
        if root.tag == "layer-list":
            return "".join(self.layer(it.get(A + "drawable")) for it in root.findall("item") if it.get(A + "drawable"))
        raise ValueError(f"unsupported drawable {root.tag} in {path}")


def render(project_dir, out, size=512):
    import cairosvg
    p = Project(project_dir)
    ref = p.icon_ref()
    path = p.resolve(ref)
    s = Svg(p)
    if path.endswith(".xml"):
        root = ET.parse(path).getroot()
        if root.tag == "adaptive-icon":
            parts = []
            for name in ("background", "foreground"):
                el = root.find(name)
                if el is None:
                    continue
                if el.get(A + "drawable"):
                    parts.append(s.layer(el.get(A + "drawable")))
                else:  # inline drawable
                    child = list(el)[0]
                    parts.append(s.vector(child) if child.tag == "vector" else s.shape(child))
            body, view = "".join(parts), "18 18 72 72"
        else:
            body, view = s.layer(ref), "0 0 108 108"
    else:
        body, view = s.layer(ref), "0 0 108 108"
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="{view}">'
           f'<defs>{"".join(s.defs)}</defs>{body}</svg>')
    cairosvg.svg2png(bytestring=svg.encode(), write_to=out, output_width=size, output_height=size)


if __name__ == "__main__":
    render(sys.argv[1], sys.argv[2], int(sys.argv[3]) if len(sys.argv) > 3 else 512)
