#!/usr/bin/env python3
"""Merge manual de manifestos: app + AARs de libs/ -> manifesto final.

Substitui o manifest merger do AGP (Gradle não roda neste ambiente:
TCP local de processo Java é interceptado pelo runtime). Regras:
- Manifesto do app manda; biblioteca só adiciona o que falta.
- uses-permission / permission / uses-feature: união por android:name.
- queries: filhos unidos (dedupe por XML serializado).
- application: atributos do app ficam; appComponentFactory da
  biblioteca entra se o app não tiver (androidx.core precisa).
- Componentes (activity/service/receiver/provider/meta-data):
  união por (tag, android:name); se repetir, funde os filhos
  (ex.: meta-data dentro do InitializationProvider do androidx.startup
  vindo de várias bibliotecas).
- ${applicationId} substituído pelo pacote do app.
- tools:* removido (tools:node="remove" só pula aquela declaração;
  se outra biblioteca declara o mesmo item normalmente, ele entra —
  ex.: RECEIVE_BOOT_COMPLETED do WorkManager).
- uses-sdk das bibliotecas é ignorado (min/target vêm do build.sh).

Uso: merge_manifests.py <app-manifest> <saida> <aar-extraido-dir>...
Imprime os pacotes das bibliotecas (pro aapt2 --extra-packages).
"""
import copy
import os
import sys
import xml.etree.ElementTree as ET

ANDROID = "http://schemas.android.com/apk/res/android"
TOOLS = "http://schemas.android.com/tools"
ET.register_namespace("android", ANDROID)
ET.register_namespace("tools", TOOLS)
APP_ID = "com.prismisland.app"


def aname(el):
    return el.get(f"{{{ANDROID}}}name")


def clean(el):
    """Remove atributos tools:* e substitui ${applicationId}."""
    for k in list(el.attrib):
        if k.startswith(f"{{{TOOLS}}}"):
            del el.attrib[k]
        elif "${applicationId}" in el.attrib[k]:
            el.attrib[k] = el.attrib[k].replace("${applicationId}", APP_ID)
    for child in el:
        clean(child)
    return el


def is_remove(el):
    return el.get(f"{{{TOOLS}}}node") == "remove"


def merge_children(dst_parent, src_children):
    """Une filhos por (tag, android:name), fundindo netos."""
    index = {}
    for child in dst_parent:
        index.setdefault((child.tag, aname(child)), child)
    for src in src_children:
        if is_remove(src):
            continue
        key = (src.tag, aname(src))
        if key in index and aname(src) is not None:
            merge_children(index[key], list(src))
        elif key in index and ET.tostring(src) == ET.tostring(index[key]):
            continue
        else:
            new = clean(copy.deepcopy(src))
            dst_parent.append(new)
            index.setdefault(key, new)


def main():
    app_manifest, out_path, lib_dirs = sys.argv[1], sys.argv[2], sys.argv[3:]
    tree = ET.parse(app_manifest)
    root = tree.getroot()
    app_el = root.find("application")
    queries_el = root.find("queries")
    packages = []

    for lib_dir in lib_dirs:
        mf = os.path.join(lib_dir, "AndroidManifest.xml")
        if not os.path.exists(mf):
            continue
        lib = ET.parse(mf).getroot()
        pkg = lib.get("package")
        if pkg and pkg != APP_ID and pkg not in packages:
            packages.append(pkg)
        for child in lib:
            if child.tag == "uses-sdk":
                continue
            if child.tag in ("uses-permission", "permission",
                             "uses-feature", "uses-permission-sdk-23"):
                if is_remove(child):
                    continue
                exists = any(
                    e.tag == child.tag and aname(e) == aname(child)
                    for e in root
                )
                if not exists:
                    # Antes de <application>, como manda o formato.
                    root.insert(list(root).index(app_el),
                                clean(copy.deepcopy(child)))
            elif child.tag == "queries":
                if queries_el is None:
                    queries_el = ET.Element("queries")
                    root.insert(list(root).index(app_el), queries_el)
                seen = {ET.tostring(c) for c in queries_el}
                for q in child:
                    if ET.tostring(q) not in seen:
                        queries_el.append(clean(copy.deepcopy(q)))
            elif child.tag == "application":
                factory = child.get(f"{{{ANDROID}}}appComponentFactory")
                if factory and app_el.get(
                        f"{{{ANDROID}}}appComponentFactory") is None:
                    app_el.set(f"{{{ANDROID}}}appComponentFactory", factory)
                merge_children(app_el, list(child))
            else:
                print(f"aviso: tag {child.tag} de {lib_dir} ignorada",
                      file=sys.stderr)

    tree.write(out_path, encoding="utf-8", xml_declaration=True)
    print(":".join(packages))


if __name__ == "__main__":
    main()
