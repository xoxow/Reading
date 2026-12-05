#!/usr/bin/env python3
"""
PDF 글자층(ToUnicode) 진단·보정 도구.

문제: 화면에는 기호가 제대로 그려지는데, 글자를 뽑으면 엉뚱한 문자가 나온다.
원인: PDF 안의 "글리프 → 유니코드" 표(ToUnicode)가 비었거나 틀렸다.
  - Word가 만든 PDF(Cambria Math 등): 위첨자용 작은 글자·큰 괄호 같은 '변형 글리프'가
    표에서 빠져, MuPDF가 글리프 번호(GID)를 그대로 문자로 내놓는다 (예: GID 4666 → U+123A 'ሺ').
  - TeX가 만든 PDF(Fourier 등): 'parenleftBig' 같은 비표준 글리프 이름에 표가 없어
    사용 영역(PUA) 문자가 나온다.
해결: 표에 빠진 항목을 채워 넣은 새 PDF를 만든다. 쪽 모양은 한 픽셀도 바뀌지 않는다.

  python3 pdffix.py diagnose 책.pdf            # 무엇이 깨졌는지 보고
  python3 pdffix.py sheet 책.pdf 출력폴더        # 표에 없는 글리프를 그림으로 (새 표 만들 때)
  python3 pdffix.py fix 책.pdf 고친책.pdf       # tables/*.json으로 보정
"""
import hashlib
import io
import json
import re
import sys
import unicodedata
from collections import Counter
from pathlib import Path

import pymupdf
from fontTools.pens.boundsPen import BoundsPen
from fontTools.ttLib import TTFont

# 앱과 같은 보정표를 쓴다 (앱은 책을 열 때 같은 보정을 한다: fix/GlyphFix.kt)
TABLES = Path(__file__).resolve().parents[2] / "app/src/main/assets/glyph-tables"


# ---------- ToUnicode CMap 읽기·쓰기 ----------

def _utf16(h):
    return bytes.fromhex(h.replace(" ", "")).decode("utf-16-be", "replace")


def parse_cmap(text):
    """ToUnicode CMap → {코드: 문자열}."""
    m = {}
    for blk in re.findall(r"beginbfchar(.*?)endbfchar", text, re.S):
        for a, b in re.findall(r"<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f ]+)>", blk):
            m[int(a, 16)] = _utf16(b)
    for blk in re.findall(r"beginbfrange(.*?)endbfrange", text, re.S):
        for a, b, rest in re.findall(r"<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*(\[[^\]]*\]|<[0-9A-Fa-f ]+>)", blk):
            lo, hi = int(a, 16), int(b, 16)
            if rest.startswith("["):
                for i, h in enumerate(re.findall(r"<([0-9A-Fa-f ]+)>", rest)):
                    m[lo + i] = _utf16(h)
            else:
                base = _utf16(rest[1:-1])
                for i in range(hi - lo + 1):
                    m[lo + i] = base[:-1] + chr(ord(base[-1]) + i)
    return m


def write_cmap(m, two_byte):
    w = 4 if two_byte else 2
    lines = [
        "/CIDInit /ProcSet findresource begin", "12 dict begin", "begincmap",
        "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def",
        "/CMapName /Adobe-Identity-UCS def", "/CMapType 2 def",
        "1 begincodespacerange", f"<{'0' * w}><{'F' * w}>", "endcodespacerange",
    ]
    items = sorted(m.items())
    for i in range(0, len(items), 100):
        chunk = items[i:i + 100]
        lines.append(f"{len(chunk)} beginbfchar")
        for code, s in chunk:
            lines.append(f"<{code:0{w}X}><{s.encode('utf-16-be').hex().upper()}>")
        lines.append("endbfchar")
    lines += ["endcmap", "CMapName currentdict /CMap defineresource pop", "end", "end"]
    return "\n".join(lines).encode("ascii")


# ---------- 글꼴 살펴보기 ----------

def strip_subset(name):
    name = name.lstrip("/")
    return name.split("+", 1)[1] if re.match(r"^[A-Z]{6}\+", name) else name


def _sha(s):
    return hashlib.sha1(s.encode("ascii")).hexdigest()[:16]


def glyph_hash(glyf, name, depth=0):
    """글리프 모양의 지문. 점 좌표를 풀어서 만든 정규 문자열의 해시라서, 같은 글꼴이면
    다른 부분집합에서도 같은 값이 나온다. 앱의 fix/TrueTypeGlyphs.kt와 같은 규칙이어야 한다."""
    g = glyf[name]
    if depth > 8 or g.numberOfContours == 0:
        return None
    if g.numberOfContours > 0:
        xs = [str(int(x)) for x, _ in g.coordinates]
        ys = [str(int(y)) for _, y in g.coordinates]
        on = "".join("1" if f & 1 else "0" for f in g.flags)
        ends = ",".join(map(str, g.endPtsOfContours))
        return _sha(f"S:{ends}:{on}:{','.join(xs)}:{','.join(ys)}")
    parts = []
    for c in g.components:
        xy = hasattr(c, "x")  # fontTools는 읽은 뒤 ARGS_ARE_XY_VALUES 플래그를 지운다
        a1, a2 = (c.x, c.y) if xy else (c.firstPt, c.secondPt)
        t = getattr(c, "transform", [[1, 0], [0, 1]])
        ti = [round(v * 16384) for v in (t[0][0], t[0][1], t[1][0], t[1][1])]
        ch = glyph_hash(glyf, c.glyphName, depth + 1) or "-"
        parts.append(f"{ch},{1 if xy else 0},{a1},{a2},{','.join(map(str, ti))}")
    return _sha("C:" + ";".join(parts))


class FontInfo:
    def __init__(self, doc, xref):
        self.doc, self.xref = doc, xref
        self.subtype = doc.xref_get_key(xref, "Subtype")[1]
        self.base = strip_subset(doc.xref_get_key(xref, "BaseFont")[1])
        tu = doc.xref_get_key(xref, "ToUnicode")
        self.tu_xref = int(tu[1].split()[0]) if tu[0] == "xref" else None
        self.tounicode = parse_cmap(doc.xref_stream(self.tu_xref).decode("latin1")) if self.tu_xref else {}
        self.two_byte = self.subtype == "/Type0"
        self.tt = None
        self.t1_encoding = None
        try:
            _, ext, _, buf = doc.extract_font(xref)
            if ext in ("ttf", "otf", "cff") and buf:
                self.tt = TTFont(io.BytesIO(buf))
        except Exception:
            pass
        if self.subtype == "/Type1" and self.tt is None:
            self.t1_encoding = self._type1_builtin_encoding()

    def _type1_builtin_encoding(self):
        fd = self.doc.xref_get_key(self.xref, "FontDescriptor")
        if fd[0] != "xref":
            return None
        ff = self.doc.xref_get_key(int(fd[1].split()[0]), "FontFile")
        if ff[0] != "xref":
            return None
        data = self.doc.xref_stream(int(ff[1].split()[0]))
        clear = data[:data.find(b"eexec")] if b"eexec" in data else data
        return {int(c): n.decode() for c, n in re.findall(rb"dup (\d+) /(\S+) put", clear)}

    def drawn_gids(self):
        """부분집합 글꼴에 모양이 실제로 들어 있는 글리프 = 문서에서 쓰인 글리프."""
        if self.tt is None or "glyf" not in self.tt:
            return []
        glyf, order = self.tt["glyf"], self.tt.getGlyphOrder()
        return [g for g, n in enumerate(order) if g and glyf[n].numberOfContours != 0]

    def gid_hash(self, gid):
        return glyph_hash(self.tt["glyf"], self.tt.getGlyphOrder()[gid])


def fonts(doc):
    for x in range(1, doc.xref_length()):
        try:
            st = doc.xref_get_key(x, "Subtype")[1]
            if doc.xref_get_key(x, "Type")[1] == "/Font" and st in ("/Type0", "/Type1", "/TrueType"):
                yield FontInfo(doc, x)
        except Exception:
            continue


# ---------- 보정표 ----------

def load_tables():
    tables = {}
    for p in sorted(TABLES.glob("*.json")):
        t = json.loads(p.read_text(encoding="utf-8"))
        tables.setdefault(t["font"], []).append(t)
    return tables


def glyphname_char(rules, name):
    """Fourier처럼 이름에 뜻이 담긴 글리프: 긴 접두어부터 맞춰 본다."""
    for prefix in sorted(rules, key=len, reverse=True):
        if name.startswith(prefix):
            return rules[prefix]
    return None


def additions(f, tables):
    """이 글꼴의 ToUnicode에 더할 항목 {코드: 문자}, 그리고 표로도 못 고친 것."""
    add, unknown = {}, []
    ts = tables.get(f.base, [])
    if f.two_byte and f.tt is not None and f.doc.xref_get_key(f.xref, "Encoding")[1] == "/Identity-H":
        by_hash = {e["hash"]: e["char"] for t in ts if t["kind"] == "glyph" for e in t["glyphs"]}
        for g in f.drawn_gids():
            if g in f.tounicode:
                continue
            ch = by_hash.get(f.gid_hash(g))
            if ch is not None:
                add[g] = ch
            else:
                unknown.append(g)
    elif f.t1_encoding and f.tu_xref is None:
        rules = {k: v for t in ts if t["kind"] == "glyphname" for k, v in t["rules"].items()}
        for code, name in f.t1_encoding.items():
            ch = glyphname_char(rules, name)
            if ch is not None:
                add[code] = ch
            elif rules:
                unknown.append(name)
    return add, unknown


# ---------- 명령 ----------

def garbage_report(doc):
    """MuPDF(앱과 같은 엔진)로 글자를 뽑아 이상한 문자를 센다."""
    bad, total, pages, by_font = Counter(), 0, set(), Counter()
    for page in doc:
        for b in page.get_text("rawdict")["blocks"]:
            for ln in b.get("lines", []):
                for s in ln["spans"]:
                    for ch in s["chars"]:
                        c = ch["c"]
                        total += 1
                        if is_garbage(c):
                            bad[c] += 1
                            pages.add(page.number)
                            by_font[s["font"]] += 1
    return total, bad, pages, by_font


# 수학 원서에 정상적으로 나올 리 없는 문자 영역: 인도계·에티오피아 문자(GID가 그대로 나온 흔적), 사용 영역, 대체 문자
_SUSPECT = [(0x0900, 0x0DFF), (0x1200, 0x139F), (0xE000, 0xF8FF), (0xFFFD, 0xFFFD)]


def is_garbage(c):
    o = ord(c)
    if any(lo <= o <= hi for lo, hi in _SUSPECT):
        return True
    return unicodedata.category(c) in ("Co", "Cn") or (unicodedata.category(c) == "Cc" and c not in "\t\n\r")


def cmd_diagnose(path):
    doc = pymupdf.open(path)
    tables = load_tables()
    total, bad, pages, by_font = garbage_report(doc)
    print(f"{path}: {doc.page_count}쪽, 글자 {total}개, 깨진 글자 {sum(bad.values())}개 ({len(pages)}쪽)")
    if by_font:
        print("  깨진 글자가 나온 글꼴:", ", ".join(f"{k} {v}" for k, v in by_font.most_common()))
    for f in fonts(doc):
        add, unknown = additions(f, tables)
        if add or unknown:
            print(f"  [{f.xref}] {f.base} {f.subtype}: 표로 고칠 수 있음 {len(add)}, 모름 {len(unknown)}"
                  + (f" → {unknown[:15]}" if unknown else ""))
    return 0 if not bad else 1


def cmd_fix(src, dst):
    doc = pymupdf.open(src)
    tables = load_tables()
    before = garbage_report(doc)
    changed = 0
    for f in list(fonts(doc)):
        add, _ = additions(f, tables)
        if not add:
            continue
        merged = dict(f.tounicode)
        merged.update(add)
        data = write_cmap(merged, f.two_byte)
        if f.tu_xref:
            doc.update_stream(f.tu_xref, data)
        else:
            x = doc.get_new_xref()
            doc.update_object(x, "<<>>")
            doc.update_stream(x, data)
            doc.xref_set_key(f.xref, "ToUnicode", f"{x} 0 R")
        changed += 1
        print(f"  [{f.xref}] {f.base}: {len(add)}개 항목 보정")
    doc.save(dst, garbage=1, deflate=True, use_objstms=1)
    after = garbage_report(pymupdf.open(dst))
    print(f"깨진 글자 {sum(before[1].values())} → {sum(after[1].values())} (글꼴 {changed}개 수정) → {dst}")
    if after[1]:
        print("  남은 것:", [(hex(ord(c)), n) for c, n in after[1].most_common(10)])
    return 0


def cmd_sheet(path, outdir):
    """표에 없는 글리프를 번호와 함께 그림으로 그린다. 새 보정표를 만들 때 쓴다."""
    from fontTools.pens.svgPathPen import SVGPathPen
    doc = pymupdf.open(path)
    tables = load_tables()
    out = Path(outdir)
    out.mkdir(parents=True, exist_ok=True)
    for f in fonts(doc):
        _, unknown = additions(f, tables)
        if not unknown or f.tt is None:
            continue
        gs, order = f.tt.getGlyphSet(), f.tt.getGlyphOrder()
        cols, cell = 10, 120
        parts, listing = [], []
        for i, g in enumerate(unknown):
            pen = SVGPathPen(gs)
            gs[order[g]].draw(pen)
            bp = BoundsPen(gs)
            gs[order[g]].draw(bp)
            b = bp.bounds or (0, 0, 1, 1)
            sc = 80 / max(b[2] - b[0], b[3] - b[1], 1)
            x, y = (i % cols) * cell, (i // cols) * cell
            parts.append(f'<g transform="translate({x + 20 - b[0] * sc},{y + 95 + b[1] * sc}) scale({sc},{-sc})">'
                         f'<path d="{pen.getCommands()}"/></g>'
                         f'<text x="{x + 2}" y="{y + 12}" font-size="11" fill="red">{g}</text>')
            listing.append({"gid": g, "hash": f.gid_hash(g), "char": ""})
        rows = (len(unknown) + cols - 1) // cols
        svg = (f'<svg xmlns="http://www.w3.org/2000/svg" width="{cols * cell}" height="{rows * cell}">'
               f'<rect width="100%" height="100%" fill="white"/>{"".join(parts)}</svg>')
        stem = f"{f.base}-{f.xref}"
        pdf = pymupdf.open("pdf", pymupdf.open("svg", svg.encode()).convert_to_pdf())
        pdf[0].get_pixmap(dpi=72).save(out / f"{stem}.png")
        (out / f"{stem}.json").write_text(json.dumps(
            {"font": f.base, "kind": "glyph", "source": Path(path).name, "glyphs": listing},
            ensure_ascii=False, indent=1), encoding="utf-8")
        print(f"  {stem}: 글리프 {len(unknown)}개 → {out / stem}.png / .json ('char'를 채워 tables/에 넣는다)")
    return 0


def main(argv):
    if len(argv) >= 2 and argv[0] == "diagnose":
        return max(cmd_diagnose(p) for p in argv[1:])
    if len(argv) == 3 and argv[0] == "fix":
        return cmd_fix(argv[1], argv[2])
    if len(argv) == 3 and argv[0] == "sheet":
        return cmd_sheet(argv[1], argv[2])
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
