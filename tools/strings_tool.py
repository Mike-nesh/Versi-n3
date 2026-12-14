#!/usr/bin/env python3
"""Textos de GameBooster en los 18 idiomas de app/src/main/res (Python 3, sin dependencias).

  python3 tools/strings_tool.py uso <clave>
  python3 tools/strings_tool.py paridad
  python3 tools/strings_tool.py renombrar <vieja> <nueva>
  python3 tools/strings_tool.py mover <clave...> --a <archivo.xml> [--antes-de <clave>]
  python3 tools/strings_tool.py borrar <clave...> [--forzar]
Opción común: --prueba (simulacro, no escribe).
Salida: 0 correcto · 1 desfase o borrado rechazado · 2 error. No toca privileged/res ni el código.
"""
import argparse
import collections
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app/src/main/res")
OTHER_RES = os.path.join(ROOT, "privileged/src/main/res")
LANGS = "ar de es fr hi in it ja ko pl pt ru th tr vi zh-rCN zh-rTW".split()
FOLDERS = ["values"] + ["values-" + lang for lang in LANGS]

# Los grupos 1 = etiqueta, 2 = atributos. Se aplica sobre texto con comentarios y CDATA tapados.
ELEMENT = re.compile(
    r"""<(string-array|string|plurals)(?=[\s/>])((?:[^>"'/]|/(?!>)|"[^"]*"|'[^']*')*)(?:/>|>.*?</\1\s*>)""", re.S)
Entry = collections.namedtuple("Entry", "path key tag attrs start end")


class ToolError(Exception):
    pass


def mask(text):
    return re.sub(r"<!--.*?-->|<!\[CDATA\[.*?\]\]>", lambda m: re.sub(r"[^\n]", " ", m.group()), text, flags=re.S)


def entries(path, text):
    """Bloques completos (con su sangría y salto de línea) en orden de aparición."""
    out = []
    for m in ELEMENT.finditer(mask(text)):
        name = re.search(r'(?<![\w:])name\s*=\s*"([^"]*)"', m.group(2))
        if not name:
            continue
        start, end = m.start(), m.end()
        line = text.rfind("\n", 0, start) + 1
        tail = re.compile(r"[ \t]*\r?\n").match(text, end)
        if not text[line:start].strip() and tail:
            start, end = line, tail.end()
        out.append(Entry(path, name.group(1), m.group(1), m.group(2), start, end))
    return out


class Store:
    """Los XML de las 18 carpetas en memoria; solo se escriben los que cambian."""

    def __init__(self):
        self.text = {}
        for folder in FOLDERS:
            directory = os.path.join(RES, folder)
            if not os.path.isdir(directory):
                raise ToolError("falta la carpeta " + directory)
            for path in sorted(glob.glob(os.path.join(directory, "*.xml"))):
                with open(path, encoding="utf-8", newline="") as f:
                    self.text[path] = f.read()
        self.original = dict(self.text)

    def entries(self, folder):
        prefix = os.path.join(RES, folder) + os.sep
        return [e for p in sorted(self.text) if p.startswith(prefix) for e in entries(p, self.text[p])]

    def find(self, folder, key):
        return [e for e in self.entries(folder) if e.key == key]

    def base_keys(self):
        return {e.key: e for e in self.entries("values")}

    def cut(self, entry):
        text = self.text[entry.path]
        block = text[entry.start:entry.end]
        self.text[entry.path] = text[:entry.start] + text[entry.end:]
        return block

    def drop_if_empty(self, path):
        empty = r"\ufeff?\s*(<\?xml[^>]*\?>)?\s*<resources[^>]*(/>|>\s*</resources>)\s*"
        if re.fullmatch(empty, self.text.get(path, "")):
            del self.text[path]

    def paste(self, path, block, source_text, before=None):
        if path not in self.text:
            self.text[path] = '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n</resources>\n'
        text = self.text[path]
        # Espacios de nombres que el bloque necesita (tools:, xliff:) y el destino no declara.
        for prefix in sorted(set(re.findall(r"(?:<|\s)([A-Za-z]\w*):[A-Za-z]", block))):
            declared = re.search(r'xmlns:%s\s*=\s*"[^"]*"' % prefix, source_text)
            if declared and "xmlns:%s" % prefix not in text:
                text = re.sub(r"<resources\b", lambda m: m.group() + " " + declared.group(), text, count=1)
        if not block.endswith("\n"):
            block = "    " + block.lstrip() + "\n"
        anchor = [e for e in entries(path, text) if e.key == before]
        if anchor:
            at = anchor[0].start
        else:
            close = mask(text).rfind("</resources>")
            if close < 0:
                raise ToolError("no encuentro </resources> en " + path)
            line = text.rfind("\n", 0, close) + 1
            if text[line:close].strip():  # </resources> comparte línea con contenido
                at, block = close, "\n" + block
            else:
                at = line
        self.text[path] = text[:at] + block + text[at:]

    def save(self, dry_run):
        changed = sorted(p for p in self.text if self.text[p] != self.original.get(p))
        removed = sorted(p for p in self.original if p not in self.text)
        for path in changed:  # validar TODO antes de escribir nada
            try:
                ET.fromstring(self.text[path].lstrip("\ufeff").encode("utf-8"))
            except ET.ParseError as error:
                raise ToolError("el resultado no sería XML válido: %s (%s)" % (path, error))
        for path in changed:
            verb = "modificar" if path in self.original else "crear"
            print("  %s %s" % (verb, os.path.relpath(path, ROOT)))
        for path in removed:
            print("  eliminar (queda vacío) %s" % os.path.relpath(path, ROOT))
        if dry_run:
            print("SIMULACRO: no se ha escrito nada (%d cambios)." % (len(changed) + len(removed)))
            return
        for path in changed:
            with open(path, "w", encoding="utf-8", newline="") as f:
                f.write(self.text[path].lstrip("\ufeff"))
        for path in removed:
            os.remove(path)
        print("Hecho: %d archivos escritos, %d eliminados." % (len(changed), len(removed)))


def usages(key):
    """(referencias, avisos) en código y XML de todos los módulos."""
    name = re.escape(key)
    code_ref = re.compile(r"\b\w*R\s*\.\s*(?:string|plurals|array)\s*\.\s*%s\b" % name)  # admite salto de línea
    xml_ref = re.compile(r"@(?:[\w.]+:)?(?:string|plurals|array)/%s\b" % name)
    word, literal = re.compile(r"\b%s\b" % name), re.compile(r'"%s"' % name)
    refs, warnings = [], []
    for directory, subdirs, files in os.walk(ROOT):
        skip = {"build", ".gradle", ".idea", ".git"} | ({"tools"} if directory == ROOT else set())  # ui/tools sí
        subdirs[:] = sorted(set(subdirs) - skip)
        for filename in sorted(files):
            if not filename.endswith((".kt", ".java", ".xml")):
                continue
            path = os.path.join(directory, filename)
            with open(path, encoding="utf-8", errors="replace") as f:
                text = f.read()
            if key not in text:
                continue

            def where(match, file=os.path.relpath(path, ROOT), body=text):
                return "%s:%d" % (file, body.count("\n", 0, match.end()) + 1)

            is_xml = filename.endswith(".xml")
            refs += [where(m) for m in (xml_ref if is_xml else code_ref).finditer(text)]
            if is_xml:
                if not os.path.basename(directory).startswith("values"):
                    warnings += ["nombre en XML fuera de values*: " + where(m) for m in word.finditer(text)]
                continue
            if filename.startswith("CatalogTextResources"):
                warnings += ["mapa dinámico del catálogo (catalogText): " + where(m) for m in word.finditer(text)]
            warnings += ["nombre como texto literal (¿getIdentifier?): " + where(m) for m in literal.finditer(text)]
    return refs, warnings


def print_usages(key, refs, warnings):
    print("%s: %d referencias, %d avisos" % (key, len(refs), len(warnings)))
    for ref in refs:
        print("  uso   " + ref)
    for warning in warnings:
        print("  AVISO " + warning)


def require(store, key):
    if key not in store.base_keys():
        raise ToolError("la clave '%s' no existe en values/" % key)


def cmd_uso(args):
    refs, warnings = usages(args.clave)
    if args.clave not in Store().base_keys():
        print("Nota: '%s' no está definida en app/…/values/." % args.clave)
    print_usages(args.clave, refs, warnings)
    return 0


def cmd_borrar(args):
    store = Store()
    blocked = False
    for key in args.claves:
        require(store, key)
        refs, warnings = usages(key)
        if (refs or warnings) and not args.forzar:
            print_usages(key, refs, warnings)
            blocked = True
    if blocked:
        print("NO se ha borrado nada: hay claves en uso (--forzar para borrar igualmente).")
        return 1
    for key in args.claves:
        for folder in FOLDERS:
            found = store.find(folder, key)
            while found:
                store.cut(found[0])
                store.drop_if_empty(found[0].path)
                found = store.find(folder, key)
    store.save(args.prueba)
    return 0


def cmd_renombrar(args):
    old, new = args.vieja, args.nueva
    store = Store()
    require(store, old)
    if not re.fullmatch(r"[A-Za-z_]\w*", new, re.A):
        raise ToolError("nombre de clave no válido: " + new)
    taken = [f for f in FOLDERS if store.find(f, new)]
    for path in glob.glob(os.path.join(OTHER_RES, "values*", "*.xml")):
        with open(path, encoding="utf-8") as f:
            if any(e.key == new for e in entries(path, f.read())):
                taken.append(os.path.relpath(path, ROOT))
    if taken:
        raise ToolError("'%s' ya existe (%s); no se pisa" % (new, ", ".join(taken[:4])))
    for folder in FOLDERS:
        found = store.find(folder, old)
        if not found:
            print("  aviso: %s no tiene '%s'" % (folder, old))
        for entry in reversed(found):  # de atrás adelante para no descuadrar posiciones
            text = store.text[entry.path]
            block = text[entry.start:entry.end]
            block = re.sub(r'((?<![\w:])name\s*=\s*")%s(")' % re.escape(old),
                           lambda m: m.group(1) + new + m.group(2), block, count=1)
            store.text[entry.path] = text[:entry.start] + block + text[entry.end:]
    refs, warnings = usages(old)
    store.save(args.prueba)
    if refs or warnings:
        print("ATENCIÓN: el código NO se modifica; actualiza estos usos a mano:")
        print_usages(old, refs, warnings)
    return 0


def cmd_mover(args):
    if not re.fullmatch(r"[a-z0-9_]+\.xml", args.a):
        raise ToolError("--a debe ser un nombre de archivo como strings_red.xml")
    store = Store()
    for key in args.claves:
        require(store, key)
    for key in args.claves:
        for folder in FOLDERS:
            found = store.find(folder, key)
            if not found:
                print("  aviso: %s no tiene '%s' (no se inventa)" % (folder, key))
                continue
            if len(found) > 1:
                raise ToolError("'%s' está duplicada en %s; arréglalo antes de mover" % (key, folder))
            source = found[0].path
            target = os.path.join(RES, folder, args.a)
            if source == target:
                continue
            source_text = store.text[source]
            block = store.cut(found[0])
            store.paste(target, block, source_text, args.antes_de)
            store.drop_if_empty(source)
    store.save(args.prueba)
    return 0


def cmd_paridad(args):
    store = Store()
    base = store.entries("values")
    fixed = {e.key for e in base if re.search(r'translatable\s*=\s*"false"', e.attrs)}
    expected = {e.key for e in base} - fixed
    bad = 0
    for folder in FOLDERS:
        found = store.entries(folder)
        keys = collections.Counter(e.key for e in found)
        missing = sorted(expected - set(keys)) if folder != "values" else []
        extra = sorted(set(keys) - expected) if folder != "values" else []
        duplicated = sorted(k for k, n in keys.items() if n > 1)
        if missing or extra or duplicated:
            bad += 1
            print("%s: faltan %d, sobran %d, duplicadas %d" % (folder, len(missing), len(extra), len(duplicated)))
            for label, items in (("falta", missing), ("sobra", extra), ("duplicada", duplicated)):
                for key in items[:10]:
                    files = sorted({os.path.basename(e.path) for e in found if e.key == key})
                    print("  %s %s %s" % (label, key, ", ".join(files)))
                if len(items) > 10:
                    print("  … +%d" % (len(items) - 10))
    print("claves base: %d traducibles + %d translatable=false · carpetas con desfase: %d de %d"
          % (len(expected), len(fixed), bad, len(FOLDERS)))
    return 1 if bad else 0


def main():
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument("--prueba", action="store_true", help="simulacro: no escribe")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    subs = parser.add_subparsers(dest="cmd", required=True)

    def add(name, function):
        sub = subs.add_parser(name, parents=[common])
        sub.set_defaults(run=function)
        return sub

    sub = add("borrar", cmd_borrar)
    sub.add_argument("claves", nargs="+")
    sub.add_argument("--forzar", action="store_true")
    sub = add("renombrar", cmd_renombrar)
    sub.add_argument("vieja")
    sub.add_argument("nueva")
    sub = add("mover", cmd_mover)
    sub.add_argument("claves", nargs="+")
    sub.add_argument("--a", required=True, metavar="ARCHIVO.xml")
    sub.add_argument("--antes-de", metavar="CLAVE", help="insertar antes de esta clave (por defecto, al final); las líneas en blanco no viajan")
    add("paridad", cmd_paridad)
    add("uso", cmd_uso).add_argument("clave")
    args = parser.parse_args()
    try:
        return args.run(args)
    except (ToolError, OSError, UnicodeError) as error:
        print("ERROR: %s" % error, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
