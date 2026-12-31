#!/usr/bin/env python3
"""Populate ../local-maven with the full dependency closure of ICE.

The build sandbox blocks direct TCP from Java processes, so Gradle cannot
download from Google Maven / Maven Central itself. This script (Python,
which may use the HTTP proxy) mirrors every POM, Gradle module metadata
file, and artifact Gradle will need into a local Maven repository, after
which `gradle --offline` resolves everything from disk.
"""
import concurrent.futures
import json
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

LOCAL = Path(__file__).resolve().parent.parent / "local-maven"
REPOS = {
    "google": "https://dl.google.com/dl/android/maven2/",
    "central": "https://repo.maven.apache.org/maven2/",
    "portal": "https://plugins.gradle.org/m2/",
}

SEEDS = [
    # Gradle plugins (markers + implementations are pulled in transitively)
    "com.android.application:com.android.application.gradle.plugin:8.5.2",
    "org.jetbrains.kotlin.android:org.jetbrains.kotlin.android.gradle.plugin:2.0.20",
    "org.jetbrains.kotlin.plugin.compose:org.jetbrains.kotlin.plugin.compose.gradle.plugin:2.0.20",
    "com.google.devtools.ksp:com.google.devtools.ksp.gradle.plugin:2.0.20-1.0.25",
    # App dependencies (keep in sync with app/build.gradle.kts)
    "androidx.core:core-ktx:1.13.1",
    "io.github.junkfood02.youtubedl-android:library:0.18.1",
    "io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1",
    "androidx.activity:activity-compose:1.9.2",
    "androidx.compose.ui:ui:1.7.2",
    "androidx.compose.ui:ui-graphics:1.7.2",
    "androidx.compose.ui:ui-tooling-preview:1.7.2",
    "androidx.compose.ui:ui-tooling:1.7.2",
    "androidx.compose.material3:material3:1.3.0",
    "androidx.compose.foundation:foundation:1.7.2",
    "androidx.lifecycle:lifecycle-runtime-ktx:2.8.4",
    "androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4",
    "androidx.media3:media3-exoplayer:1.4.1",
    "androidx.media3:media3-session:1.4.1",
    "androidx.media3:media3-ui:1.4.1",
    "androidx.media3:media3-common:1.4.1",
    "androidx.room:room-runtime:2.6.1",
    "androidx.room:room-ktx:2.6.1",
    "androidx.room:room-compiler:2.6.1",
    "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1",
    "org.jetbrains.kotlin:kotlin-stdlib:2.0.20",
    "org.jetbrains.kotlin:kotlin-compose-compiler-plugin-embeddable:2.0.20",
    "org.jetbrains:annotations:23.0.0",
    "org.jetbrains:annotations:13.0",
    # Pulled in by Gradle/AGP version alignment rather than POM dependencies
    "org.jetbrains.kotlin:kotlin-reflect:1.9.22",
    "org.jetbrains.kotlin:kotlin-stdlib:1.9.22",
    "jakarta.xml.bind:jakarta.xml.bind-api:2.3.2",
    "com.sun.istack:istack-commons-runtime:3.0.8",
    "org.jvnet.staxex:stax-ex:1.8.1",
    "com.sun.xml.fastinfoset:FastInfoset:1.2.16",
    "jakarta.activation:jakarta.activation-api:1.2.1",
    "com.android.tools.build:aapt2:8.5.2-11315950:linux",
    "org.jetbrains.kotlin:kotlin-build-tools-impl:2.0.20",
    "org.jetbrains.kotlin:kotlin-build-tools-api:2.0.20",
    "com.google.devtools.ksp:symbol-processing:2.0.20-1.0.25",
    "com.google.devtools.ksp:symbol-processing-aa-embeddable:2.0.20-1.0.25",
]


def repo_order(group):
    if group.startswith(("androidx.", "com.android", "com.google.android")):
        return ["google", "central", "portal"]
    if group.endswith(".gradle.plugin") or ".gradle.plugin" in group:
        return ["portal", "central", "google"]
    return ["central", "google", "portal"]


def path_for(group, artifact, version, filename):
    return LOCAL / group.replace(".", "/") / artifact / version / filename


def url_for(repo, group, artifact, version, filename):
    return REPOS[repo] + "/".join(
        [group.replace(".", "/"), artifact, version, filename]
    )


def download(url, dest, binary=True):
    """Download url to dest. Returns True on success, False on 404."""
    if dest.exists() and dest.stat().st_size > 0:
        return True
    dest.parent.mkdir(parents=True, exist_ok=True)
    for attempt in range(3):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "ICE-fetch/1.0"})
            with urllib.request.urlopen(req, timeout=90) as resp:
                data = resp.read()
            if not data:
                return False
            tmp = dest.with_suffix(dest.suffix + ".tmp")
            tmp.write_bytes(data)
            tmp.replace(dest)
            return True
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return False
            if attempt == 2:
                print(f"  ! HTTP {e.code} {url}", flush=True)
                return False
        except Exception as e:  # noqa: BLE001
            if attempt == 2:
                print(f"  ! {type(e).__name__} {url}: {e}", flush=True)
                return False
    return False


def fetch_file(group, artifact, version, filename):
    """Fetch one file from the first repo that has it. Returns local path or None."""
    dest = path_for(group, artifact, version, filename)
    if dest.exists() and dest.stat().st_size > 0:
        return dest
    for repo in repo_order(group):
        if download(url_for(repo, group, artifact, version, filename), dest):
            return dest
    return None


def strip_ns(tag):
    return tag.rsplit("}", 1)[-1]


def child_text(elem, name):
    for c in elem:
        if strip_ns(c.tag) == name:
            return (c.text or "").strip()
    return None


def children(elem, name):
    return [c for c in elem if strip_ns(c.tag) == name]


def first_child(elem, name):
    for c in elem:
        if strip_ns(c.tag) == name:
            return c
    return None


class Pom:
    def __init__(self, group, artifact, version, root):
        self.group = group
        self.artifact = artifact
        self.version = version
        self.root = root
        self.packaging = child_text(root, "packaging") or "jar"
        self.parent = None
        parent_el = first_child(root, "parent")
        if parent_el is not None:
            pg = child_text(parent_el, "groupId")
            pa = child_text(parent_el, "artifactId")
            pv = child_text(parent_el, "version")
            if pg and pa and pv:
                self.parent = (pg, pa, pv)
        self.properties = {}
        props_el = first_child(root, "properties")
        if props_el is not None:
            for p in props_el:
                self.properties[strip_ns(p.tag)] = (p.text or "").strip()
        self.properties.update(
            {
                "project.groupId": group,
                "pom.groupId": group,
                "project.artifactId": artifact,
                "project.version": version,
                "pom.version": version,
                "project.parent.version": self.parent[2] if self.parent else version,
            }
        )


_pom_cache = {}


def load_pom(group, artifact, version):
    key = (group, artifact, version)
    if key in _pom_cache:
        return _pom_cache[key]
    path = fetch_file(group, artifact, version, f"{artifact}-{version}.pom")
    pom = None
    if path is not None:
        try:
            pom = Pom(group, artifact, version, ET.parse(path).getroot())
        except ET.ParseError as e:
            print(f"  ! bad POM {group}:{artifact}:{version}: {e}", flush=True)
    _pom_cache[key] = pom
    return pom


def resolve_props(value, props):
    if value is None:
        return None
    for _ in range(10):
        m = re.search(r"\$\{([^}]+)\}", value)
        if not m:
            break
        replacement = props.get(m.group(1))
        if replacement is None:
            return None
        value = value[: m.start()] + replacement + value[m.end() :]
    return value.strip()


def clean_version(version):
    if not version:
        return None
    version = version.strip()
    if version.startswith(("[", "(")):
        # Version range: take the lower bound (or upper if open-ended low).
        inner = version.strip("[]()")
        parts = [p.strip() for p in inner.split(",") if p.strip()]
        if not parts:
            return None
        return parts[0]
    return version


def pom_dependencies(pom, depth=0):
    """Return (dependencies, extra_poms_to_fetch) for a POM, incl. parent/BOM mgmt."""
    deps = []
    extra = []
    if pom is None or depth > 12:
        return deps, extra
    props = dict(pom.properties)
    managed = {}

    # Parent POM: inherit properties + dependency management.
    if pom.parent:
        extra.append(pom.parent)
        parent_pom = load_pom(*pom.parent)
        if parent_pom is not None:
            pdeps, pextra = pom_dependencies(parent_pom, depth + 1)
            extra.extend(pextra)
            for k, v in parent_pom.properties.items():
                props.setdefault(k, v)
            # Parent's managed versions were encoded as deps with scope import
            # handling below; simpler: re-read its dependencyManagement.
            managed.update(managed_versions(parent_pom, props, depth + 1))

    managed.update(managed_versions(pom, props, depth))

    deps_el = first_child(pom.root, "dependencies")
    if deps_el is not None:
        for dep in children(deps_el, "dependency"):
            parsed = parse_dependency(dep, props, managed)
            if parsed:
                deps.append(parsed)
    return deps, extra


def managed_versions(pom, props, depth=0):
    managed = {}
    if pom is None or depth > 12:
        return managed
    mgmt_el = first_child(pom.root, "dependencyManagement")
    if mgmt_el is None:
        return managed
    deps_el = first_child(mgmt_el, "dependencies")
    if deps_el is None:
        return managed
    for dep in children(deps_el, "dependency"):
        g = resolve_props(child_text(dep, "groupId"), props)
        a = resolve_props(child_text(dep, "artifactId"), props)
        v = clean_version(resolve_props(child_text(dep, "version"), props))
        scope = child_text(dep, "scope")
        dtype = child_text(dep, "type") or "jar"
        if not (g and a and v):
            continue
        if scope == "import" and dtype == "pom":
            bom = load_pom(g, a, v)
            if bom is not None:
                bom_props = dict(bom.properties)
                bom_props.update(props)
                managed.update(managed_versions(bom, bom_props, depth + 1))
                if bom.parent:
                    parent_bom = load_pom(*bom.parent)
                    if parent_bom is not None:
                        managed.update(
                            managed_versions(parent_bom, dict(parent_bom.properties), depth + 1)
                        )
        else:
            managed[(g, a)] = v
    return managed


def parse_dependency(dep, props, managed):
    g = resolve_props(child_text(dep, "groupId"), props)
    a = resolve_props(child_text(dep, "artifactId"), props)
    if not (g and a):
        return None
    scope = child_text(dep, "scope") or "compile"
    if scope in ("test", "system"):
        return None
    v = clean_version(resolve_props(child_text(dep, "version"), props))
    if not v:
        v = managed.get((g, a))
    if not v:
        return None
    dtype = child_text(dep, "type") or "jar"
    classifier = resolve_props(child_text(dep, "classifier"), props)
    return (g, a, v, classifier, dtype)


def module_dependencies(group, artifact, version):
    """Parse Gradle .module metadata; returns (deps, files) or None if absent."""
    path = fetch_file(group, artifact, version, f"{artifact}-{version}.module")
    if path is None:
        return None
    try:
        data = json.loads(path.read_text())
    except Exception:  # noqa: BLE001
        return None
    deps = []
    files = []
    for variant in data.get("variants", []):
        name = variant.get("name", "")
        if "sources" in name or "javadoc" in name or "test" in name.lower():
            continue
        for section in ("dependencies", "dependencyConstraints"):
            for dep in variant.get(section, []):
                g = dep.get("group")
                a = dep.get("module")
                ver = dep.get("version", {})
                v = clean_version(
                    ver.get("requires") or ver.get("strictly") or ver.get("prefers")
                )
                if g and a and v:
                    deps.append((g, a, v, None, "jar"))
        for f in variant.get("files", []):
            fname = f.get("name")
            if fname and not fname.endswith(("-sources.jar", "-javadoc.jar")):
                # Variant files often live under a sibling artifact
                # (e.g. ui -> ../ui-android/1.7.2/ui-release.aar).
                files.append((fname, f.get("url") or fname))
    return deps, files


visited_poms = set()
visited_files = set()
failures = []


def process(coord):
    """coord: (group, artifact, version, classifier, type). Returns new coords."""
    group, artifact, version, classifier, dtype = coord
    new_coords = []
    pom_key = (group, artifact, version)
    pom = load_pom(group, artifact, version)
    if pom is None:
        failures.append(f"{group}:{artifact}:{version} (no POM)")
        return new_coords

    if pom_key not in visited_poms:
        visited_poms.add(pom_key)
        deps, extra_poms = pom_dependencies(pom)
        for dep in deps:
            new_coords.append(dep)
        for pg, pa, pv in extra_poms:
            new_coords.append((pg, pa, pv, None, "pom"))
        mod = module_dependencies(group, artifact, version)
        if mod is not None:
            mdeps, mfiles = mod
            for dep in mdeps:
                new_coords.append(dep)
            for fname, furl in mfiles:
                module_dir = path_for(group, artifact, version, "x").parent
                dest = Path(os.path.normpath(module_dir / furl))
                key = ("file", str(dest))
                if key not in visited_files:
                    visited_files.add(key)
                    if dest.exists() and dest.stat().st_size > 0:
                        continue
                    fetched = False
                    for repo in repo_order(group):
                        rel = os.path.normpath(
                            "/".join([group.replace(".", "/"), artifact, version, furl])
                        )
                        if download(REPOS[repo] + rel, dest):
                            fetched = True
                            break
                    if not fetched:
                        failures.append(f"{group}:{artifact}:{version} file {furl}")

    # The artifact file itself.
    packaging = pom.packaging if dtype in (None, "jar") else dtype
    if (packaging == "pom" or dtype == "pom") and not classifier:
        return new_coords
    if packaging == "pom":
        packaging = "jar"
    ext = {"aar": "aar", "jar": "jar", "bundle": "jar"}.get(packaging, packaging)
    filename = f"{artifact}-{version}"
    if classifier:
        filename += f"-{classifier}"
    filename += f".{ext}"
    key = (group, artifact, version, filename)
    if key not in visited_files:
        visited_files.add(key)
        if fetch_file(group, artifact, version, filename) is None:
            # Some POMs declare jar packaging but ship an AAR via .module only;
            # the .module files pass above already fetched the real file.
            alt = f"{artifact}-{version}.aar"
            if ext == "jar" and fetch_file(group, artifact, version, alt) is not None:
                visited_files.add((group, artifact, version, alt))
            else:
                failures.append(f"{group}:{artifact}:{version} artifact {filename}")
    return new_coords


def main():
    extra_seeds = sys.argv[1:]
    if extra_seeds and extra_seeds[0] == "--only":
        seeds = extra_seeds[1:]
    else:
        seeds = SEEDS + extra_seeds
    queue = []
    seen = set()
    for seed in seeds:
        parts = seed.split(":")
        if len(parts) == 3:
            coord = (parts[0], parts[1], parts[2], None, "jar")
        elif len(parts) == 4:
            coord = (parts[0], parts[1], parts[2], parts[3], "jar")
        else:
            print(f"bad seed {seed}")
            continue
        if coord not in seen:
            seen.add(coord)
            queue.append(coord)

    round_no = 0
    while queue:
        round_no += 1
        print(f"round {round_no}: {len(queue)} coordinates", flush=True)
        next_queue = []
        with concurrent.futures.ThreadPoolExecutor(max_workers=12) as pool:
            for new_coords in pool.map(process, queue):
                for coord in new_coords:
                    if coord not in seen:
                        seen.add(coord)
                        next_queue.append(coord)
        queue = next_queue

    total_files = sum(1 for _ in LOCAL.rglob("*") if _.is_file())
    total_mb = sum(f.stat().st_size for f in LOCAL.rglob("*") if f.is_file()) / 1e6
    print(f"local-maven: {total_files} files, {total_mb:.0f} MB, {len(seen)} coordinates")
    if failures:
        print("failures:")
        for failure in sorted(set(failures)):
            print(f"  {failure}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
