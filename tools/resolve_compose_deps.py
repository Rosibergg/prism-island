#!/usr/bin/env python3
"""Resolve e baixa a árvore Compose + Miuix Glass (spike 2026-12-26),
sem Gradle, pra libs-compose/ (NÃO mistura em libs/ do AdMob).

Diferença pro resolve_ads_deps.py: POM puro NÃO serve aqui. Os
artefatos KMP (androidx.compose.ui:ui, runtime, collection,
navigationevent-compose, miuix-*, org.jetbrains.compose.*) publicam
no POM dependências com nome raiz, e a variante Android de verdade
(ui-android, runtime-android...) só aparece no Gradle module
metadata (.module), via "available-at". Resolver só pelo POM baixa
ui E ui-android -> duplicate class no d8. Então este resolver:

- lê o .module quando existe e escolhe as variantes java-api/
  java-runtime de plataforma androidJvm (fallback: jvm, depois
  módulo Java/Android comum sem platform.type);
- segue available-at (raiz KMP -> artefato -android/-jvm);
- sem .module, cai pro POM (como o resolver do AdMob);
- conflito de versão: maior vence, com fixpoint (re-resolve a
  árvore inteira até estabilizar, pra dep só da versão perdedora
  não ficar órfã na lista);
- dependencyConstraints do .module valem como piso de versão pra
  artefato que já está na árvore (é o que alinha core-ktx 1.19 com
  core 1.19 e activity-ktx 1.13.1 com activity 1.13.1; sem isso
  os -ktx velhos duplicam classes que foram fundidas nos pais);
- kotlin-stdlib fica fora (vem da toolchain kotlin-2.5.0, igual o
  build.sh já faz com a 2.4.21: cp + d8 separados).

Uso: python3 tools/resolve_compose_deps.py
Baixa pra libs-compose/ e grava libs-compose/deps-compose.txt
(group:artifact:version:ext:fname, mesmo formato de libs/deps.txt).
"""
import json
import os
import re
import subprocess
from concurrent.futures import ThreadPoolExecutor
import sys
import xml.etree.ElementTree as ET
from collections import deque

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIBS = os.path.join(ROOT, "libs-compose")
REPOS = [
    "https://dl.google.com/dl/android/maven2",
    "https://repo.maven.apache.org/maven2",
]
ROOT_DEPS = [
    ("top.yukonga.miuix.kmp", "miuix-glass-android", "0.9.5-rc06"),
    # Última estável em 2026-12-26 (1.14.0 só alpha); alinhada com
    # activity 1.13.1 e core-ktx 1.18.0 que ela mesma pede.
    ("androidx.activity", "activity-compose", "1.13.1"),
]
SKIP = {("org.jetbrains.kotlin", "kotlin-stdlib")}
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
_cache = {}


CACHE = os.path.join(LIBS, ".cache")


def fetch(path):
    """Bytes do primeiro repo que tiver o arquivo, ou None.
    Metadados (.module/.pom) ficam em libs-compose/.cache/ pra
    re-rodar o resolver não custar centenas de curls de novo."""
    if path in _cache:
        return _cache[path]
    cache_file = None
    if path.endswith((".module", ".pom")):
        cache_file = os.path.join(CACHE, path)
        if os.path.exists(cache_file + ".404"):
            _cache[path] = None
            return None
        if os.path.exists(cache_file):
            with open(cache_file, "rb") as f:
                _cache[path] = f.read()
            return _cache[path]
    # androidx/com.google vivem no repo do Google; o resto, no Central.
    repos = REPOS if path.startswith(("androidx/", "com/google/")) \
        else REPOS[::-1]
    data = None
    for repo in repos:
        r = subprocess.run(
            ["curl", "-fsSL", "--max-time", "180", f"{repo}/{path}"],
            capture_output=True,
        )
        if r.returncode == 0 and r.stdout:
            data = r.stdout
            break
    if cache_file:
        os.makedirs(os.path.dirname(cache_file), exist_ok=True)
        if data is None:
            open(cache_file + ".404", "w").close()
        else:
            with open(cache_file, "wb") as f:
                f.write(data)
    _cache[path] = data
    return data


def version_key(v):
    # 1.13.1 > 1.13.0-rc01 > 1.13.0-alpha03; 0.9.5-rc06 > 0.9.5-rc05.
    # Qualificador (alpha/beta/rc) perde pra release da mesma base.
    parts = re.split(r"[.\-]", v)
    key = []
    for p in parts:
        m = re.fullmatch(r"([a-zA-Z]+)(\d*)", p)
        if p.isdigit():
            key.append((2, int(p), ""))
        elif m:
            rank = {"alpha": 0, "beta": 1, "rc": 2, "cr": 2}.get(
                m.group(1).lower(), 1)
            key.append((rank, int(m.group(2) or 0), m.group(1).lower()))
        else:
            key.append((1, 0, p))
    return key


def clean_version(v):
    return v.strip().strip("[]()").split(",")[0].strip()


def dep_version(spec):
    if isinstance(spec, str):
        return clean_version(spec)
    for k in ("strictly", "requires", "prefers"):
        if spec.get(k):
            return clean_version(spec[k])
    return None


def module_deps(g, a, v):
    """(deps, files) via .module, ou None se não houver .module.
    deps: [(g,a,v)]; files: [nome do arquivo .aar/.jar]."""
    raw = fetch(f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.module")
    if raw is None:
        return None
    mod = json.loads(raw)
    cands = []
    for var in mod.get("variants", []):
        at = var.get("attributes", {})
        if at.get("org.gradle.usage") not in ("java-api", "java-runtime"):
            continue
        if "sources" in var["name"].lower() or at.get("org.gradle.docstype"):
            continue
        plat = at.get("org.jetbrains.kotlin.platform.type")
        env = at.get("org.gradle.jvm.environment")
        if plat == "androidJvm" or env == "android":
            prio = 0
        elif plat == "jvm" or env == "standard-jvm":
            prio = 1
        elif plat is None and env is None:
            prio = 2  # módulo Android/Java comum (activity-compose etc.)
        else:
            continue  # common/native/js/wasm
        cands.append((prio, var))
    if not cands:
        return None
    best = min(p for p, _ in cands)
    deps, files, constraints = [], [], []
    for prio, var in cands:
        if prio != best:
            continue
        avail = var.get("available-at")
        if avail:
            deps.append((avail.get("group", g), avail["module"],
                         dep_version(avail.get("version", v)),
                         frozenset()))
            continue
        for f in var.get("files", []):
            if f["url"].endswith((".aar", ".jar")) and \
                    "-sources" not in f["url"] and "-javadoc" not in f["url"]:
                files.append(f["url"])
        for d in var.get("dependencies", []):
            dv = dep_version(d.get("version", {}))
            if dv:
                excl = frozenset(
                    (e.get("group", "*"), e.get("module", "*"))
                    for e in d.get("excludes", []))
                deps.append((d["group"], d["module"], dv, excl))
        for c in var.get("dependencyConstraints", []):
            cv = dep_version(c.get("version", {}))
            if cv:
                constraints.append((c["group"], c["module"], cv))
    return deps, sorted(set(files)), constraints


def pom_deps(g, a, v):
    raw = fetch(f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom")
    if raw is None:
        raise RuntimeError(f"sem .module nem POM: {g}:{a}:{v}")
    root = ET.fromstring(raw)
    packaging = root.findtext("m:packaging", "jar", NS) or "jar"
    props = {}
    props_el = root.find("m:properties", NS)
    if props_el is not None:
        for child in props_el:
            props[child.tag.split("}")[-1]] = child.text or ""
    deps = []
    for dep in root.findall("m:dependencies/m:dependency", NS):
        def txt(tag):
            el = dep.find(f"m:{tag}", NS)
            return el.text.strip() if el is not None and el.text else ""
        dg, da, dv = txt("groupId"), txt("artifactId"), txt("version")
        scope = txt("scope") or "compile"
        if scope in ("test", "provided", "system") or txt("optional") == "true":
            continue
        for k, val in props.items():
            dv = dv.replace("${" + k + "}", val)
        if not dv or "${" in dv:
            print(f"  aviso: versão não resolvida {dg}:{da}:{dv}, pulando")
            continue
        deps.append((dg, da, clean_version(dv), frozenset()))
    constraints = []
    for dep in root.findall(
            "m:dependencyManagement/m:dependencies/m:dependency", NS):
        def txt2(tag):
            el = dep.find(f"m:{tag}", NS)
            return el.text.strip() if el is not None and el.text else ""
        if txt2("version"):
            constraints.append(
                (txt2("groupId"), txt2("artifactId"),
                 clean_version(txt2("version"))))
    if packaging == "pom":  # BOM/plataforma: sem arquivo próprio
        return deps, [], constraints
    ext = "aar" if packaging == "aar" else "jar"
    return deps, [f"{a}-{v}.{ext}"], constraints


def _node_deps(node):
    g, a, v, _excl = node
    got = module_deps(g, a, v)
    if got is None:
        got = pom_deps(g, a, v)
    return node, got


def resolve_once(chosen):
    """Uma passada BFS a partir das raízes usando as versões já
    escolhidas quando maiores que as pedidas. Devolve (vistos,
    arquivos) onde vistos[(g,a)] = maior versão pedida na árvore.
    Excludes do .module propagam pelo caminho, como no Gradle."""
    seen = {}
    files = {}
    constraints = {}
    frontier = [(g, a, v, frozenset()) for g, a, v in ROOT_DEPS]
    visited = set()
    while frontier:
        batch = []
        for g, a, v, excl in frontier:
            if (g, a) in SKIP or (g, a) in excl or ("*", "*") in excl:
                continue
            cur = chosen.get((g, a))
            if cur and version_key(cur) > version_key(v):
                v = cur
            if (g, a) not in seen or \
                    version_key(v) > version_key(seen[(g, a)]):
                seen[(g, a)] = v
            node = (g, a, v, excl)
            if node not in visited:
                visited.add(node)
                batch.append(node)
        frontier = []
        if not batch:
            break
        with ThreadPoolExecutor(max_workers=8) as pool:
            for (g, a, v, excl), (deps, fl, cons) in \
                    pool.map(_node_deps, batch):
                if seen.get((g, a)) == v:
                    files[(g, a)] = fl
                for cg, ca, cv in cons:
                    if (cg, ca) not in constraints or version_key(cv) > \
                            version_key(constraints[(cg, ca)]):
                        constraints[(cg, ca)] = cv
                for dg, da, dv, dexcl in deps:
                    frontier.append((dg, da, dv, excl | dexcl))
    return seen, files, constraints


def main():
    os.makedirs(LIBS, exist_ok=True)
    chosen = {}
    for rodada in range(1, 11):
        seen, files, constraints = resolve_once(chosen)
        # Constraint só sobe versão de quem já está na árvore.
        for (g, a), cv in constraints.items():
            if (g, a) in seen and version_key(cv) > version_key(seen[(g, a)]):
                seen[(g, a)] = cv
        if seen == chosen:
            print(f"fixpoint na rodada {rodada}: {len(seen)} artefatos")
            break
        for (g, a), v in sorted(seen.items()):
            if chosen.get((g, a)) != v:
                print(f"  {g}:{a}:{chosen.get((g, a), '-')} -> {v}")
        chosen = seen
    else:
        raise RuntimeError("resolução não estabilizou em 10 rodadas")

    # Nome do arquivo leva o grupo: androidx.compose.ui:ui-android e
    # org.jetbrains.compose.ui:ui-android têm o MESMO nome de arquivo
    # no Maven; numa pasta plana um sobrescreveria o outro.
    jobs = []
    for (g, a), v in sorted(chosen.items()):
        fl = files.get((g, a), [])
        if not fl:
            print(f"  sem arquivo (redireciona/BOM): {g}:{a}:{v}")
            continue
        for fname in fl:
            jobs.append((g, a, v, fname))

    def download(job):
        g, a, v, fname = job
        ext = fname.rsplit(".", 1)[-1]
        local = f"{g}__{fname}"
        dest = os.path.join(LIBS, local)
        if not os.path.exists(dest):
            data = fetch(f"{g.replace('.', '/')}/{a}/{v}/{fname}")
            if data is None:
                raise RuntimeError(f"não baixou {g}:{a}:{v}/{fname}")
            with open(dest, "wb") as f:
                f.write(data)
            print(f"baixado {local} ({len(data)//1024} KB)")
        return f"{g}:{a}:{v}:{ext}:{local}", os.path.getsize(dest)

    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(download, jobs))
    lines = [r[0] for r in results]
    total = sum(r[1] for r in results)
    # libs-compose/ é do resolver: arquivo fora da lista é resto de
    # resolução anterior (ex.: -ktx velho) e sairia duplicando classe
    # se um dia o build varrer a pasta em vez da lista.
    listed = {line.rsplit(":", 1)[-1] for line in lines}
    for fname in os.listdir(LIBS):
        if fname.endswith((".aar", ".jar")) and fname not in listed:
            os.remove(os.path.join(LIBS, fname))
            print(f"removido resto fora da lista: {fname}")
    with open(os.path.join(LIBS, "deps-compose.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    print(f"\n{len(lines)} arquivos, {total//1024//1024} MB em libs-compose/ "
          f"(lista em libs-compose/deps-compose.txt)")


if __name__ == "__main__":
    sys.exit(main())
