#!/usr/bin/env python3
"""Generates app/src/main/resources/mobileconfig/names.txt: labels for the
MobileConfig settings that Facebook ships without a name.

  mobileconfig_names.py SMALI ASSETS OUT [NAMES.json ...]

SMALI   folder with the disassembled base.apk (baksmali or apktool)
ASSETS  its assets folder (params_map.txt, params_names_v4_u0.txt)
NAMES   id_name_mapping.json files of other Meta apps. Settings have the same
        number in all of them, so their names are the real ones.

A setting without a real name gets a hint: the class that reads it, as far as
Facebook left its original name in the code, or a string next to it. The code
refers to a setting by a 64-bit number with its position in params_map.txt in
bits 32-47 and the number of the parameter in bits 16-31.

A line is "58766=real_name" or "58766~hint, hint", followed by a tab and
"2=real_name" or "2~hint" for each parameter.
"""
import collections
import json
import multiprocessing
import os
import random
import re
import sys

Counter = collections.Counter
READ = re.compile(r"const-wide v\d+, 0x(8[1-4][0-9a-f]{12})L")
STRING = re.compile(r'const-string(?:/jumbo)? [vp]\d+, "(.*)"')
CALL = re.compile(r"invoke-\S+ \{[^}]*\}, L([^;]+);->([^(]+\([^)]*\))")
CREATE = re.compile(r"new-instance [vp]\d+, L([^;]+);")
CLASS_NAME = re.compile(r"[A-Z][A-Za-z0-9]*[a-z][A-Za-z0-9]*$")
USEFUL_STRING = re.compile(r"^(?:(?:[A-Z][a-z0-9]+){2,6}|[a-z][a-z0-9]+(?:_[a-z0-9]+){1,6})$")
FILLER = set("the and for with fb4a facebook android impl util helper manager base controller activity "
             "fragment component view default enable enabled use should new spec plugin".split())


def scan(path):
    """Class, original name and its methods: (signature, reads, strings, calls, created)."""
    cls = original = method = None
    methods = []
    with open(path, errors="replace") as lines:
        for line in lines:
            line = line.strip()
            if not line:
                continue
            if line[0] == ".":
                if line.startswith(".class"):
                    cls = line.split(" L", 1)[1].rstrip(";")
                elif line.startswith(".method"):
                    signature = line.split(" ")[-1]
                    method = (signature[:signature.rindex(")") + 1], set(), set(), set(), set())
                elif line == ".end method":
                    if method and any(method[1:]):
                        methods.append(method)
                    method = None
                elif "__redex_internal_original_name" in line and '"' in line:
                    original = line.split('"')[1]
            elif method and line[0] == "c":
                if m := READ.match(line):
                    method[1].add(int(m[1], 16))
                elif m := STRING.match(line):
                    method[2].add(m[1][:80])
            elif method and line[0] == "i":
                if m := CALL.match(line):
                    method[3].add((m[1], m[2]))
            elif method and line[0] == "n":
                if m := CREATE.match(line):
                    method[4].add(m[1])
    return cls, original, methods


def read_settings(assets):
    """Numbers of all settings in order, and for those without a name their parameters."""
    order, unnamed, current = [], {}, None
    with open(os.path.join(assets, "params_map.txt")) as f:
        for line in f.read().split("\n")[1:]:
            fields = line.split(",")
            if line.startswith("*"):
                order.append(int(fields[2], 16))
                current = unnamed.setdefault(order[-1], set()) if re.match(r"\*_\d+$", fields[0]) else None
            elif current is not None and re.match(r"_\d+$", fields[0]):
                current.add(int(fields[0][1:]))
    return order, unnamed


def read_names(path):
    result = {}
    with open(path) as f:
        for entry in json.load(f):
            q = entry.split(":")
            result[int(q[0])] = (q[1], {int(k): v for k, v in zip(q[2::2], q[3::2])})
    return result


def simple(name):
    name = name.split("$")[0].split("/")[-1].split(".")[-1]
    name = re.sub(r"Kt$", "", name)
    return name if CLASS_NAME.match(name) and len(name) > 3 else None


def words(name):
    name = re.sub(r"([a-z0-9])([A-Z])", r"\1_\2", name)
    return [w for w in re.sub(r"([A-Z]+)([A-Z][a-z])", r"\1_\2", name).lower().split("_") if w]


def collect_hints(classes, order):
    """hints[setting][parameter] = Counter of names, the ones from strings in a separate Counter."""
    names, inner = {}, {}
    for cls, original, _ in classes:
        if original:
            if name := simple(original):
                names[cls] = name
                if "$" in original:
                    inner[cls] = name
        elif cls.startswith("com/"):
            if name := simple(cls):
                names[cls] = name
    # A class that creates "Foo$bar$1" is Foo.
    for cls, _, methods in classes:
        if cls in names:
            continue
        created = Counter(inner[c] for m in methods for c in m[4] if c in inner)
        if created and created.most_common(1)[0][1] / sum(created.values()) >= .6:
            names[cls] = created.most_common(1)[0][0]

    readers = {(cls, m[0]) for cls, _, methods in classes for m in methods if m[1]}
    callers = collections.defaultdict(set)
    for cls, _, methods in classes:
        for m in methods:
            for target in m[3]:
                callers[target].add((cls, m[0]))
    strings = lambda m: {s for s in m[2] if 6 < len(s) <= 48 and USEFUL_STRING.match(s) and not s.endswith("Exception")}
    uses = Counter(s for _, _, methods in classes for m in methods for s in strings(m))

    by_class = collections.defaultdict(lambda: collections.defaultdict(Counter))
    by_string = collections.defaultdict(lambda: collections.defaultdict(Counter))
    read = set()
    for cls, _, methods in classes:
        for m in methods:
            found = {(order[s >> 32 & 0xffff], s >> 16 & 0xffff) for s in m[1] if s >> 32 & 0xffff < len(order)}
            if not found:
                continue
            read |= found
            if cls in names:
                hints = {names[cls]: 3}
            else:
                near = callers[(cls, m[0])]
                hints, weight = {names[c] for c, _ in near if c in names}, 1.5
                if not hints:
                    hints, weight = {names[c] for n in near for c, _ in callers.get(n, ()) if c in names}, 1
                hints = {h: weight / len(hints) for h in hints} if len(hints) <= 4 else {}
            for setting, parameter in found:
                for h, w in hints.items():
                    by_class[setting][parameter][h] += w / len(found) ** .5
                if len(found) <= 6:
                    for s in strings(m):
                        if uses[s] <= 6:
                            by_string[setting][parameter][s] += uses[s] ** -.5 / len(found) ** .5
    return by_class, by_string, read


def best(hints, setting, count, parameter=None):
    """The best names; strings only where no class is known."""
    for source in hints:
        total = Counter()
        for p, c in source.get(setting, {}).items():
            if parameter is None or p == parameter:
                total.update(c)
        top = sorted(total.items(), key=lambda i: (-i[1], i[0]))[:count]
        if top:
            return [n for n, w in top if w >= top[0][1] / 3]
    return []


def evaluate(hints, known, label):
    """How often a hint shares a word with the real name, where that is known."""
    given, real = [], []
    for setting, (name, parameters) in sorted(known.items()):
        if found := best(hints, setting, 2):
            stem = lambda n: {w.rstrip("s") for w in words(n) if len(w) > 2} - FILLER
            given.append(set().union(*map(stem, found)))
            real.append(set().union(stem(name), *map(stem, parameters.values())))
    shuffled = real[:]
    random.Random(1).shuffle(shuffled)
    share = lambda other: sum(bool(a & b) for a, b in zip(given, other)) / max(1, len(given))
    print(f"{label}: {len(given)} of {len(known)} known settings labelled, "
          f"{share(real):.0%} share a word with the real name (by chance {share(shuffled):.0%})")


def main():
    smali, assets, out = sys.argv[1:4]
    order, unnamed = read_settings(assets)
    real = {}
    for path in sys.argv[4:]:
        real.update(read_names(path))
    files = [os.path.join(d, f) for d, _, fs in os.walk(smali) for f in fs if f.endswith(".smali")]
    with multiprocessing.Pool() as pool:
        classes = [c for c in pool.map(scan, sorted(files), chunksize=400) if c[0]]
    by_class, by_string, read = collect_hints(classes, order)
    known = read_names(os.path.join(assets, "params_names_v4_u0.txt"))
    evaluate((by_class,), known, "classes")
    evaluate((by_string,), known, "strings")
    evaluate((by_class, by_string), known, "both")

    lines, counts = [], Counter()
    for setting, parameters in sorted(unnamed.items()):
        name, names = real.get(setting, (None, {}))
        hints = (by_class, by_string)
        text = lambda found: ", ".join(dict.fromkeys(" ".join(words(h)) for h in found))
        line = f"{setting}={name}" if name else f"{setting}~{text(best(hints, setting, 2))}"
        counts["real" if name else "hint" if line[-1] != "~" else "number"] += 1
        for p in sorted(parameters):
            if p in names:
                line += f"\t{p}={names[p]}"
                counts["real parameters"] += 1
            elif hint := text(best(hints, setting, 1, p)):
                line += f"\t{p}~{hint}"
                counts["hint parameters"] += 1
        if line[-1] != "~":
            lines.append(line)
    counts["read in code"] = len({s for s, _ in read} & set(unnamed))
    os.makedirs(os.path.dirname(out) or ".", exist_ok=True)
    with open(out, "w") as f:
        f.write("\n".join(lines) + "\n")
    print(f"{len(unnamed)} settings without a name:", dict(counts))


if __name__ == "__main__":
    main()
