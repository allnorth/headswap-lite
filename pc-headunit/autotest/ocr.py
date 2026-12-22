"""Local frame recognition with Tesseract TSV output."""
from __future__ import annotations

import subprocess
import re
import unicodedata
from dataclasses import dataclass

import numpy as np

Rect = tuple[int, int, int, int]            # x, y, w, h в пикселях видео


@dataclass
class Word:
    text: str
    rect: Rect
    line: int                               # номер строки OCR: слова одной строки идут подряд

    @property
    def center(self) -> tuple[int, int]:
        x, y, w, h = self.rect
        return x + w // 2, y + h // 2


# OCR путает одинаковые на вид кириллицу и латиницу («1280х720» с кириллической х): сравниваем по латинскому двойнику
_HOMOGLYPHS = str.maketrans("асеорхукмтвн", "aceopxykmtbh")


_CJK = "⺀-鿿豈-﫿＀-￯　-〿"
_CJK_SPACE = re.compile(rf"(?<=[{_CJK}])\s+|\s+(?=[{_CJK}])")
_RTL = re.compile(r"[֐-ࣿיִ-﷿ﹰ-﻿]")
_PUNCT_END = ".…。:：!！"


def norm(text: str) -> str:
    """Для сравнения: регистр, диакритика (ё/е, é/e, харакат), двойники кириллица/латиница, лишние пробелы, пробелы
    вокруг иероглифов, точка в конце. OCR путает регистр первой буквы («домой»), буквы-двойники, теряет акценты
    (английский движок на французском) и режет китайскую фразу на слова-иероглифы."""
    t = unicodedata.normalize("NFKD", text.casefold())
    t = "".join(ch for ch in t if unicodedata.category(ch) != "Mn")
    t = t.translate(_HOMOGLYPHS)
    t = re.sub(r"\s+", " ", t).strip()
    t = _CJK_SPACE.sub("", t)
    return t.rstrip(_PUNCT_END).strip()


def is_rtl(text: str) -> bool:
    return bool(_RTL.search(text))


def union(rects: list[Rect]) -> Rect:
    x0 = min(r[0] for r in rects)
    y0 = min(r[1] for r in rects)
    x1 = max(r[0] + r[2] for r in rects)
    y1 = max(r[1] + r[3] for r in rects)
    return x0, y0, x1 - x0, y1 - y0


def edit_distance(a: str, b: str) -> int:
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]


def _match(got: str, want: str, partial: bool, fuzz: int) -> bool:
    if got == want or (partial and want in got):
        return True
    if fuzz and len(want) >= 5 and not partial:
        return abs(len(got) - len(want)) <= fuzz and edit_distance(got, want) <= fuzz
    return False


def truncated(words: list[Word], text: str) -> str | None:
    """Строка OCR, которая похожа на обрезанную многоточием фразу text («Nothing is playi...»), или None."""
    want = norm(text)
    for line in lines_text(words):
        t = line.strip()
        m = re.match(r"^(.*?)\s*(\.{2,}|…)$", t)
        if m and len(norm(m.group(1))) >= 4 and want.startswith(norm(m.group(1))) and norm(m.group(1)) != want:
            return t
    return None


def find_in(words: list[Word], text: str, partial: bool = False, fuzz: int = 0) -> list[Rect]:
    """Где на кадре фраза text: подряд идущие слова одной строки, склеенные пробелом, равны фразе
    (partial=True: фраза - подстрока склейки; fuzz - сколько букв OCR может ошибиться, для движка не своего языка).
    Чистая функция, без OCR."""
    want = norm(text)
    if not want:
        return []
    lines: dict[int, list[Word]] = {}
    for w in words:
        lines.setdefault(w.line, []).append(w)
    hits: list[Rect] = []
    seqs = list(lines.values())
    seqs += _wrapped(lines)                 # подпись, перенесённая на вторую строку («Анимации / кнопок»)
    if is_rtl(text):                        # арабский: порядок слов в строке OCR не гарантирован - пробуем оба
        seqs += [ws[::-1] for ws in lines.values() if len(ws) > 1]
    for ws in seqs:
        n = len(ws)
        for i in range(n):
            for j in range(i, n):
                got = norm(" ".join(w.text for w in ws[i:j + 1]))
                if _match(got, want, partial, fuzz):
                    hits.append(union([w.rect for w in ws[i:j + 1]]))
                    break                   # самая короткая склейка от слова i
                if len(got) > len(want) + 2 + fuzz and not partial:
                    break
    hits = list(dict.fromkeys(hits))
    # partial: от разных i могли найтись вложенные рамки - оставляем самые узкие
    hits.sort(key=lambda r: r[2])
    out: list[Rect] = []
    for r in hits:
        if not any(_inside(o, r) for o in out):
            out.append(r)
    out.sort(key=lambda r: (r[1], r[0]))
    return out


def _wrapped(lines: dict[int, list[Word]]) -> list[list[Word]]:
    """Пары строк OCR, где вторая стоит прямо под первой (зазор меньше высоты строки, колонки пересекаются):
    склейка «верхняя + нижняя» как одна строка."""
    boxes = {k: union([w.rect for w in ws]) for k, ws in lines.items() if ws}
    out: list[list[Word]] = []
    for a, ra in boxes.items():
        for b, rb in boxes.items():
            if a == b:
                continue
            gap = rb[1] - (ra[1] + ra[3])
            hmax = max(ra[3], rb[3])
            overlap = min(ra[0] + ra[2], rb[0] + rb[2]) - max(ra[0], rb[0])
            if -hmax * 0.3 <= gap <= hmax * 0.8 and overlap > 0:
                out.append(lines[a] + lines[b])
    return out


def _inside(a: Rect, b: Rect) -> bool:
    """a целиком внутри b."""
    return a[0] >= b[0] and a[1] >= b[1] and a[0] + a[2] <= b[0] + b[2] and a[1] + a[3] <= b[1] + b[3]


OCR_LANGS = {"ru": "rus", "en": "eng", "fr": "fra", "ar": "ara", "zh-CN": "chi_sim"}


class TesseractOcr:
    def __init__(self, lang: str = "ru", upscale: float = 1.5):
        self.lang = OCR_LANGS[lang]
        self.upscale = upscale
        try:
            available = subprocess.run(["tesseract", "--list-langs"], check=True, timeout=10,
                                       capture_output=True, text=True).stdout.splitlines()
        except FileNotFoundError as e:
            raise RuntimeError("Install tesseract-ocr before running the stand") from e
        if self.lang not in available:
            raise RuntimeError(f"Missing Tesseract language data: {self.lang}")

    def read(self, rgb: np.ndarray, region: Rect | None = None) -> list[Word]:
        """Run OCR in memory and map word boxes back to the full frame."""
        import cv2
        height, width = rgb.shape[:2]
        x, y, w, h = region if region is not None else (0, 0, width, height)
        left, top = max(x, 0), max(y, 0)
        right, bottom = min(x + w, width), min(y + h, height)
        if right <= left or bottom <= top:
            return []
        gray = cv2.cvtColor(rgb[top:bottom, left:right], cv2.COLOR_RGB2GRAY)
        scale = min(self.upscale, 4096 / max(gray.shape))
        size = tuple(max(1, round(n * scale)) for n in gray.shape[::-1])
        scaled = cv2.resize(gray, size, interpolation=cv2.INTER_CUBIC if scale > 1 else cv2.INTER_AREA)
        ok, png = cv2.imencode(".png", scaled)
        if not ok:
            raise RuntimeError("Could not encode OCR frame")
        result = subprocess.run(["tesseract", "stdin", "stdout", "-l", self.lang, "--psm", "11", "tsv"],
                                input=png.tobytes(), capture_output=True, timeout=20)
        if result.returncode:
            raise RuntimeError(result.stderr.decode(errors="replace").strip())
        sx, sy = gray.shape[1] / size[0], gray.shape[0] / size[1]
        words = []
        lines = {}
        for row in result.stdout.decode().splitlines()[1:]:
            cols = row.split("\t", 11)
            if len(cols) != 12 or cols[0] != "5" or not cols[11].strip():
                continue
            line = lines.setdefault(tuple(cols[1:5]), len(lines))
            x, y, w, h = map(int, cols[6:10])
            rect = (left + round(x * sx), top + round(y * sy), max(1, round(w * sx)), max(1, round(h * sy)))
            words.append(Word(cols[11], rect, line))
        return words


def lines_text(words: list[Word]) -> list[str]:
    """Текст кадра по строкам OCR (для отчёта и сообщений об ошибках)."""
    lines: dict[int, list[str]] = {}
    for w in words:
        lines.setdefault(w.line, []).append(w.text)
    return [" ".join(v) for _, v in sorted(lines.items())]
