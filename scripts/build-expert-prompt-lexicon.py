#!/usr/bin/env python3
"""Filter attributed Wiktionary translation glosses against the exact Pointify model vocab."""
import argparse
import hashlib
import html
import json
import re
import unicodedata
from collections import defaultdict
from pathlib import Path

TOKEN = r"[a-z0-9]+(?:[-'][a-z0-9]+)*"
GLOSS = re.compile(fr"{TOKEN}(?: {TOKEN}){{0,2}}", re.ASCII)
TAGS = re.compile(r"<[^>]*>")
SENSES = re.compile(r"<li>(.*?)</li>", re.IGNORECASE)
PARTS = {"adj", "noun", "verb", "adv", "phrase", "num", "name", "prep"}

# Visual phrases and gender variants with known meanings take precedence over imported data.
CURATED = {
    "he": {
        "דרקון כחול": "blue dragon", "דרקון אדום": "red dragon",
        "דרקון ירוק": "green dragon", "דרקון זהוב": "golden dragon",
        "דרקון": "dragon", "דרקונים": "dragons", "אש": "fire",
        "להבה": "flame", "להבות": "flames", "טבעת ירוקה חלולה": "hollow green ring",
        "טבעת ירוקה": "green ring", "טבעת חלולה": "hollow ring",
        "טבעת": "ring", "עיפרון צהוב": "yellow pencil", "עיפרון": "pencil",
        "חץ לבן": "white arrow", "חץ כחול": "blue arrow", "חץ": "arrow",
        "כוכב": "star", "ירח": "moon", "שמש": "sun", "ענן": "cloud",
        "חתול": "cat", "חתולה": "cat", "כלב": "dog", "כלבה": "dog", "סוס": "horse",
        "פרפר": "butterfly", "ציפור": "bird", "פינגווין": "penguin",
        "פרח": "flower", "עלה": "leaf", "דינוזאור": "dinosaur",
        "חללית": "spaceship", "חרב": "sword", "מגן": "shield",
        "כתר": "crown", "לב": "heart", "גולגולת": "skull",
        "לבן": "white", "לבנה": "white", "שחור": "black", "שחורה": "black",
        "כחול": "blue", "כחולה": "blue", "אדום": "red", "אדומה": "red",
        "ירוק": "green", "ירוקה": "green", "צהוב": "yellow", "צהובה": "yellow",
        "סגול": "purple", "סגולה": "purple", "ורוד": "pink", "ורודה": "pink",
        "כתום": "orange", "כתומה": "orange", "אפור": "gray", "אפורה": "gray",
        "זהב": "gold", "זהוב": "golden", "זהובה": "golden",
        "כסף": "silver", "כסוף": "silver", "זכוכית": "glass",
        "בדולח": "crystal", "קרח": "ice", "מתכת": "metal", "עץ": "tree",
        "נייר": "paper", "חמוד": "cute", "חמודה": "cute",
        "סמן": "pointer", "מעוגל": "rounded", "וחמוד": "and cute",
        "זוהר": "glowing", "זוהרת": "glowing", "קווי מתאר": "outline",
        "מבט מלמעלה": "top-down", "מבט מהצד": "side-view",
        "עם": "with", "ו": "and", "קטן": "small", "קטנה": "small", "גדול": "large",
    },
    "es": {
        "dragón azul": "blue dragon", "dragón rojo": "red dragon",
        "dragón verde": "green dragon", "dragón dorado": "golden dragon",
        "dragón": "dragon", "dragones": "dragons", "fuego": "fire",
        "llama": "flame", "llamas": "flames", "anillo verde hueco": "hollow green ring",
        "anillo verde": "green ring", "anillo hueco": "hollow ring", "anillo": "ring",
        "lápiz amarillo": "yellow pencil", "lápiz": "pencil",
        "flecha blanca": "white arrow", "flecha azul": "blue arrow", "flecha": "arrow",
        "estrella": "star", "luna": "moon", "sol": "sun", "nube": "cloud",
        "gato": "cat", "gata": "cat", "perro": "dog", "perra": "dog",
        "mariposa": "butterfly", "pájaro": "bird", "pingüino": "penguin",
        "flor": "flower", "hoja": "leaf", "dinosaurio": "dinosaur",
        "nave espacial": "spaceship", "espada": "sword", "escudo": "shield",
        "corona": "crown", "corazón": "heart", "calavera": "skull",
        "blanco": "white", "blanca": "white", "negro": "black", "negra": "black",
        "azul": "blue", "rojo": "red", "roja": "red", "verde": "green",
        "amarillo": "yellow", "amarilla": "yellow", "morado": "purple",
        "morada": "purple", "púrpura": "purple", "rosado": "pink", "rosada": "pink",
        "naranja": "orange", "gris": "gray", "oro": "gold", "dorado": "golden",
        "dorada": "golden", "plata": "silver", "plateado": "silver", "vidrio": "glass",
        "cristal": "crystal", "hielo": "ice", "madera": "wood", "árbol": "tree",
        "papel": "paper", "lindo": "cute", "linda": "cute", "brillante": "glowing",
        "contorno": "outline", "vista lateral": "side-view", "vista superior": "top-down",
        "pequeño": "small", "pequeña": "small", "grande": "large", "con": "with",
    },
}


def normalize(text):
    lowered = unicodedata.normalize("NFD", text.casefold().replace("’", "'"))
    return "".join(ch for ch in lowered if not unicodedata.category(ch).startswith("M")).strip()


def source_key(text, language):
    key = normalize(text)
    if not 2 <= len(key) <= 64 or not 1 <= len(key.split()) <= 4:
        return None
    pattern = r"[א-ת]+(?:[-'][א-ת]+)*(?: [א-ת]+(?:[-'][א-ת]+)*){0,3}"
    if language == "es":
        pattern = fr"{TOKEN}(?: {TOKEN}){{0,3}}"
    return key if re.fullmatch(pattern, key) else None


def bare_gloss(sense):
    value = html.unescape(TAGS.sub("", sense)).strip().lower().rstrip(".")
    value = re.sub(r"^\((?:colour|color|colours|colors)\) ", "", value)
    return value if GLOSS.fullmatch(value) else None


def build(source, language, model, visual_core=()):
    matches = defaultdict(set)
    ambiguous = set()
    with source.open(encoding="utf-8") as rows:
        for row in rows:
            head, sep, info = row.rstrip("\n").partition("\t")
            if not sep or not any(info.startswith(f"<i>{kind}</i>") for kind in PARTS):
                continue
            values = [bare_gloss(s) for s in SENSES.findall(info)]
            if not values:
                continue
            for key in (source_key(w, language) for w in head.split("|")):
                if key is None or key in model:
                    continue
                if None in values or len(set(values)) != 1:
                    ambiguous.add(key)
                else:
                    matches[key].update(values)
    result = {
        word: next(iter(values))
        for word, values in matches.items()
        if word not in ambiguous and len(values) == 1
        and all(part in model for part in next(iter(values)).split())
    }
    for word, target in CURATED[language].items():
        if all(part in model for part in target.split()):
            result[normalize(word)] = target
    column = 1 if language == "he" else 2
    for row in visual_core:
        target = row[0]
        if target not in model:
            continue
        for alias in row[column].split("|"):
            key = source_key(alias, language)
            if key and key not in model:
                # Keep preexisting dictionary/curated meanings and English input intact.
                result.setdefault(key, target)
    return result


def load_visual_core():
    path = Path(__file__).with_name("expert-visual-core.tsv")
    rows = [
        line.split("\t")
        for line in path.read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#")
    ]
    if any(len(row) != 3 or not re.fullmatch(TOKEN, row[0]) for row in rows):
        raise SystemExit("Invalid Expert visual glossary row")
    if len({row[0] for row in rows}) != len(rows):
        raise SystemExit("Duplicate Expert visual glossary term")
    return rows


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--vocab", type=Path, required=True)
    p.add_argument("--hebrew", type=Path, required=True)
    p.add_argument("--spanish", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    a = p.parse_args()
    expected = "a4568a00cc140e9b321f26a31bbed91dd15e9a664fa3f65b90e269d228456178"
    if hashlib.sha256(a.vocab.read_bytes()).hexdigest() != expected:
        raise SystemExit("Pointify Expert vocabulary digest mismatch")
    model = {k for k, v in json.loads(a.vocab.read_bytes()).items() if v >= 3}
    visual_core = load_visual_core()
    a.output.mkdir(parents=True, exist_ok=True)
    for locale, source in (("he", a.hebrew), ("es", a.spanish)):
        result = build(source, locale, model, visual_core)
        path = a.output / f"{locale}.tsv"
        path.write_text("".join(f"{k}\t{result[k]}\n" for k in sorted(result)), encoding="utf-8")
        print(locale, len(result), path.stat().st_size, source.stat().st_size, hashlib.sha256(source.read_bytes()).hexdigest())


if __name__ == "__main__":
    main()
