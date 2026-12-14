#!/usr/bin/env python3
"""Verificador de UI de GameBooster (sin Gradle). Uso: python3 tools/verificar_ui.py [--detalle]
Imprime métricas y sale con código 1 si hay errores duros (strings que faltan, llaves desbalanceadas)."""
import re, sys, glob, os, collections

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA = os.path.join(ROOT, "app/src/main/java/com/thapp/gamebooster")
RES = os.path.join(ROOT, "app/src/main/res")
DET = "--detalle" in sys.argv

def kt(sub=""):
    return sorted(glob.glob(os.path.join(JAVA, sub, "**/*.kt"), recursive=True))

def rel(p):
    return os.path.relpath(p, JAVA)

def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()

def strip_code(s):
    s = re.sub(r"/\*.*?\*/", "", s, flags=re.S)
    s = re.sub(r'"""(.*?)"""', '""', s, flags=re.S)
    s = re.sub(r"//[^\n]*", "", s)
    s = re.sub(r"'(\\.|[^'\\])'", "''", s)
    s = re.sub(r'"(\\.|[^"\\\n])*"', '""', s)
    return s

def show(title, items, limit=15):
    print(f"  {title}: {len(items)}")
    if DET:
        for it in items[:limit]:
            print(f"     - {it}")
        if len(items) > limit:
            print(f"     ... +{len(items)-limit}")

errors = 0
ui_files = kt("ui")
all_files = kt()
print(f"== VERIFICADOR UI ==  archivos ui: {len(ui_files)}  líneas ui: {sum(read(f).count(chr(10)) for f in ui_files)}")

# 1. Llaves/paréntesis
bad = []
for f in all_files:
    raw = read(f)
    c = strip_code(raw)
    def desbalanceado(t):
        return t.count("{") != t.count("}") or t.count("(") != t.count(")") or t.count("[") != t.count("]")
    # Solo es error si el texto crudo Y el texto sin strings/comentarios están desbalanceados (evita falsos positivos)
    if desbalanceado(raw) and desbalanceado(c):
        bad.append(rel(f))
show("[ERROR] archivos con llaves/paréntesis desbalanceados", bad)
errors += len(bad)

# 1b. Imports de com.thapp.gamebooster.ui.* que no resuelven (sustituto de Gradle al mover archivos)
_MODS = (r"(?:(?:public|internal|private|protected|abstract|open|final|sealed|data|enum|annotation|inline|value|"
         r"const|lateinit|suspend|operator|infix|tailrec|external|expect|actual|fun)\s+)*")
_ANN = r"(?:@[A-Za-z_][\w.]*(?:\([^)\n]*\))?\s+)*"
_TOP = re.compile(
    r"^" + _ANN + r"((?:(?:public|internal|private|protected|abstract|open|final|sealed|data|enum|annotation|inline|"
    r"value|const|lateinit|suspend|operator|infix|tailrec|external|expect|actual)\s+)*)"
    r"(class|interface|object|typealias|fun\s+interface|fun|val|var)\s+(?:<[^>\n]*>\s*)?"
    r"(?:[\w<>?,.\s*]+?\.)?([A-Za-z_]\w*)", re.M)

def top_level(src):
    out = set()
    for m in _TOP.finditer(strip_code(src)):
        if "private" in m.group(1).split():
            continue
        out.add(m.group(3))
    return out

pkg_syms = collections.defaultdict(set)
for f in all_files:
    raw = read(f)
    pm = re.search(r"^package\s+([\w.]+)", raw, re.M)
    if pm:
        pkg_syms[pm.group(1)] |= top_level(raw)
ui_pkgs = {p for p in pkg_syms if p.startswith("com.thapp.gamebooster.ui")}
unresolved = []
for f in all_files:
    for m in re.finditer(r"^import\s+(com\.thapp\.gamebooster\.ui\.[\w.]+?)(\.\*)?\s*$", read(f), re.M):
        path, star = m.group(1), m.group(2)
        parts = path.split(".")
        ok = False
        for i in range(len(parts) - 1, 0, -1):          # prefijo más largo que sea un paquete conocido
            pkg = ".".join(parts[:i])
            if pkg in ui_pkgs:
                ok = parts[i] in pkg_syms[pkg]
                break
        if star and path in ui_pkgs:
            ok = True
        if not ok:
            unresolved.append(f"{rel(f)} -> {path}{star or ''}")
show("[ERROR] imports de com.thapp.gamebooster.ui.* que no resuelven", unresolved)
errors += len(unresolved)

# 2. Strings: definidas vs usadas
defined = {}
for x in glob.glob(os.path.join(RES, "values/*.xml")):
    for m in re.finditer(r'<(string|plurals|string-array)\s+name="([^"]+)"', read(x)):
        defined[m.group(2)] = os.path.basename(x)
used = collections.Counter()
for f in all_files:
    for m in re.finditer(r"R\s*\.\s*(?:string|plurals|array)\s*\.\s*([A-Za-z0-9_]+)", read(f)):
        used[m.group(1)] += 1
xml_refs = set()
for x in glob.glob(os.path.join(RES, "**/*.xml"), recursive=True) + [os.path.join(ROOT, "app/src/main/AndroidManifest.xml")]:
    for m in re.finditer(r"@(?:string|plurals|array)/([A-Za-z0-9_]+)", read(x)):
        xml_refs.add(m.group(1))
missing = sorted(k for k in used if k not in defined)
unused = sorted(k for k in defined if k not in used and k not in xml_refs)
show("[ERROR] R.string usados pero NO definidos en values/", missing)
errors += len(missing)
show("strings definidos sin uso (candidatos a borrar en todos los idiomas)", unused)
print(f"  strings definidos en values/: {len(defined)}  | archivos de strings en values/: {len(glob.glob(os.path.join(RES,'values/*.xml')))}")

# 3. Paridad de idiomas
# Las claves translatable="false" solo deben estar en values/
fijas = set()
for x in glob.glob(os.path.join(RES, "values/*.xml")):
    fijas |= set(re.findall(r'<(?:string|plurals|string-array)\s+name="([^"]+)"[^>]*translatable="false"', read(x)))
base = set(defined) - fijas
par = []
for d in sorted(glob.glob(os.path.join(RES, "values-*"))):
    if not re.search(r"values-[a-z]{2}(-r[A-Z]{2})?$", d):
        continue
    keys = set()
    for x in glob.glob(os.path.join(d, "*.xml")):
        keys |= set(re.findall(r'<(?:string|plurals|string-array)\s+name="([^"]+)"', read(x)))
    falta = len(base - keys)
    sobra = len(keys - base)
    par.append(f"{os.path.basename(d)}: faltan {falta}, sobran {sobra}")
show("idiomas con desfase de claves (faltan/sobran vs values/)", [p for p in par if "faltan 0, sobran 0" not in p], 20)

# 4. Estilo: fuera de ui/design y ui/theme
def fuera_diseno(f):
    r = rel(f)
    return not (r.startswith("ui/design/") or r.startswith("ui/theme/"))
ui_ext = [f for f in ui_files if fuera_diseno(f)]
dp = []
for f in ui_ext:
    n = len(re.findall(r"\b\d+(?:\.\d+)?\.dp\b", strip_code(read(f))))
    if n:
        dp.append(f"{rel(f)} ({n})")
print(f"  [ESTILO] literales .dp fuera de design/theme: {sum(int(re.search(r'\((\d+)\)$', d).group(1)) for d in dp)} en {len(dp)} archivos")
if DET:
    for d in dp[:15]: print(f"     - {d}")

dlg = [rel(f) for f in ui_ext if re.search(r"\b(AlertDialog|Dialog|ModalBottomSheet|BasicAlertDialog)\(", strip_code(read(f)))]
show("[ESTILO] archivos con diálogo/hoja crudos fuera de design/ (meta: 0)", dlg)

crudo = re.compile(r"\b(Card|ElevatedCard|OutlinedCard|Surface|Button|OutlinedButton|TextButton|FilledTonalButton|IconButton|Switch|Checkbox|RadioButton|FilterChip|AssistChip|OutlinedTextField|TextField|Divider|HorizontalDivider|Scaffold|TopAppBar|NavigationBar)\(")
cr = []
for f in ui_ext:
    n = len(crudo.findall(strip_code(read(f))))
    if n:
        cr.append(f"{rel(f)} ({n})")
print(f"  [ESTILO] componentes Material crudos fuera de design/: {sum(int(re.search(r'\((\d+)\)$', d).group(1)) for d in cr)} en {len(cr)} archivos (meta: 0 salvo excepciones anotadas en PROGRESO)")
if DET:
    for d in cr[:15]: print(f"     - {d}")

hexs = []
for f in ui_ext:
    if re.search(r"Color\(0x[0-9A-Fa-f]+\)", read(f)):
        hexs.append(rel(f))
show("[ESTILO] colores hex fuera de theme/ (meta: 0)", hexs)

# 4b. Literales dentro de design/ y theme/ (los archivos de tokens son el único sitio permitido)
TOKEN_FILES = {"ui/theme/Dimens.kt", "ui/theme/Color.kt", "ui/theme/Type.kt", "ui/theme/Shapes.kt", "ui/theme/Motion.kt"}
lit = []
for f in ui_files:
    r = rel(f)
    if fuera_diseno(f) or r in TOKEN_FILES:
        continue
    t = strip_code(read(f))
    n = len(re.findall(r"\b\d+(?:\.\d+)?\.(?:dp|sp)\b", t)) + len(re.findall(r"\b0x[0-9A-Fa-f]{6,8}", t))
    if n:
        lit.append(f"{r} ({n})")
print(f"  [ESTILO] literales .dp/.sp/hex dentro de design/ y theme/ sin contar archivos de tokens (meta: 0): {sum(int(re.search(r'\((\d+)\)$', d).group(1)) for d in lit)} en {len(lit)} archivos")
if DET:
    for d in lit[:15]: print(f"     - {d}")

sueltos = [rel(f) for f in ui_files if re.match(r"ui/(adaptive/|design/[^/]+\.kt$)", rel(f))]
show("[ESTRUCTURA] archivos sueltos en ui/design/*.kt o en ui/adaptive/ (meta: 0)", sueltos)

# 5. Duplicados de nombre de composable (misma firma de nombre en archivos distintos)
defs = collections.defaultdict(set)
for f in ui_files:
    s = strip_code(read(f))
    for m in re.finditer(r"@Composable[^\n]*\n(?:\s*@[^\n]*\n)*\s*(?:private |internal |public )?fun\s+(?:[A-Za-z<>.?]+\.)?([A-Z][A-Za-z0-9]+)\s*\(", s):
        defs[m.group(1)].add(rel(f))
dup = [f"{k}: {', '.join(sorted(v))}" for k, v in defs.items() if len(v) > 1]
show("[DUP] composables con el mismo nombre en archivos distintos", dup)
print(f"  composables totales en ui/: {len(defs)} nombres únicos")

# 6. Archivos grandes
grandes = [f"{rel(f)} ({read(f).count(chr(10))})" for f in ui_files if read(f).count(chr(10)) > 400]
show("[TAMAÑO] archivos ui/ con más de 400 líneas (meta: 0)", grandes)

# 7. Navegación: rutas definidas vs composable() en el grafo
routes = re.findall(r'^    ([A-Z_]+)\("', read(os.path.join(JAVA, "ui/navigation/Destination.kt")), re.M)
nav = read(os.path.join(JAVA, "ui/navigation/AppNavGraph.kt"))
print(f"  [NAV] rutas en Routes.kt: {len(routes)} -> {', '.join(r.lower() for r in routes)}")

print("== RESULTADO:", "ERRORES DUROS" if errors else "sin errores duros", f"({errors}) ==")
sys.exit(1 if errors else 0)
