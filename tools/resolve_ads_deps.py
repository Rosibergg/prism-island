#!/usr/bin/env python3
"""Resolve e baixa as dependências do Google Mobile Ads SDK (AdMob)
direto dos repositórios Maven do Google / Maven Central, sem Gradle.

Por que sem Gradle: neste ambiente, conexões TCP locais de processos
Java são interceptadas pelo runtime ("Other TCP connections is turned
off"), então o daemon do Gradle nunca conversa com o cliente
(confirmado em 2026-12-20, Gradle 9.2.1 e 8.14.3, JDK 17 e 21).
O build.sh faz o merge de manifesto/recursos dos AARs na mão
(tools/merge_manifests.py + aapt2 --extra-packages).

Uso: python3 tools/resolve_ads_deps.py
Baixa AARs/JARs pra libs/ e grava libs/deps.txt (lista travada).
Só precisa rodar de novo pra atualizar a versão do SDK.
"""
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from collections import deque

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
LIBS = os.path.join(ROOT, "libs")
REPOS = [
    "https://dl.google.com/dl/android/maven2",
    "https://repo.maven.apache.org/maven2",
]
ROOT_DEP = ("com.google.android.gms", "play-services-ads", "25.6.0")
# Já temos kotlin-stdlib 2.2.20 no build; incluir outra duplicaria classes.
SKIP = {("org.jetbrains.kotlin", "kotlin-stdlib")}
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def fetch(path):
    last = None
    for attempt in range(3):
        for repo in REPOS:
            try:
                # curl: urllib quebra em download grande via proxy daqui.
                return subprocess.run(
                    ["curl", "-fsSL", "--max-time", "120", f"{repo}/{path}"],
                    check=True, capture_output=True,
                ).stdout
            except Exception as e:  # tenta o próximo repo / de novo
                last = e
    raise RuntimeError(f"não baixou {path}: {last}")


def version_key(v):
    parts = re.split(r"[.\-]", v)
    key = []
    for p in parts:
        key.append((0, int(p), "") if p.isdigit() else (1, 0, p))
    return key


def clean_version(v):
    return v.strip().strip("[]()").split(",")[0].strip()


def pom_deps(g, a, v):
    path = f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom"
    root = ET.fromstring(fetch(path))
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
        optional = txt("optional") == "true"
        dtype = txt("type") or "jar"
        if scope in ("test", "provided", "system") or optional:
            continue
        for k, val in props.items():
            dv = dv.replace("${" + k + "}", val)
        if not dv or "${" in dv:
            print(f"  aviso: versão não resolvida {dg}:{da}:{dv}, pulando")
            continue
        deps.append((dg, da, clean_version(dv), dtype))
    return deps


def main():
    os.makedirs(LIBS, exist_ok=True)
    chosen = {}  # (g,a) -> (v, type)
    queue = deque()
    g, a, v = ROOT_DEP
    queue.append((g, a, v, "aar"))
    while queue:
        g, a, v, dtype = queue.popleft()
        if (g, a) in SKIP:
            continue
        cur = chosen.get((g, a))
        if cur and version_key(cur[0]) >= version_key(v):
            continue
        chosen[(g, a)] = (v, dtype)
        print(f"{g}:{a}:{v} ({dtype})")
        try:
            for dep in pom_deps(g, a, v):
                queue.append(dep)
        except Exception as e:
            print(f"  aviso: sem POM legível pra {g}:{a}:{v}: {e}")

    lines = []
    for (g, a), (v, dtype) in sorted(chosen.items()):
        ext = "aar" if dtype == "aar" else "jar"
        fname = f"{a}-{v}.{ext}"
        dest = os.path.join(LIBS, fname)
        if not os.path.exists(dest):
            try:
                data = fetch(f"{g.replace('.', '/')}/{a}/{v}/{fname}")
            except RuntimeError:
                # POM às vezes declara jar pra artefato que só existe
                # como AAR (ex.: androidx.work:work-runtime).
                ext = "jar" if ext == "aar" else "aar"
                fname = f"{a}-{v}.{ext}"
                dest = os.path.join(LIBS, fname)
                data = fetch(f"{g.replace('.', '/')}/{a}/{v}/{fname}")
            with open(dest, "wb") as f:
                f.write(data)
            print(f"baixado {fname} ({len(data)//1024} KB)")
        lines.append(f"{g}:{a}:{v}:{ext}:{fname}")
    with open(os.path.join(LIBS, "deps.txt"), "w") as f:
        f.write("\n".join(lines) + "\n")
    print(f"\n{len(lines)} dependências em libs/ (lista em libs/deps.txt)")


if __name__ == "__main__":
    sys.exit(main())
