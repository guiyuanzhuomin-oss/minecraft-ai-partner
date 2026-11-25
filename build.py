"""Compile against the exact, unobfuscated Minecraft installation (no Gradle needed)."""
from pathlib import Path
import argparse
import os
import json
import subprocess
import shutil
import zipfile
import re
import platform

ROOT = Path(__file__).resolve().parent
DEFAULT_INSTANCE = Path(os.environ.get("MINECRAFT_INSTANCE", Path.home() / "AppData/Roaming/.minecraft"))
DEFAULT_JDK = Path.home() / "AppData/Roaming/.minecraft/runtime/java-runtime-epsilon"


def windows_rule_allows(entry):
    rules = entry.get('rules')
    if not rules:
        return True
    allowed = False
    for rule in rules:
        os_rule = rule.get('os', {})
        if os_rule.get('name', 'windows') != 'windows':
            continue
        if os_rule.get('arch', 'x86_64') not in ('x86_64', 'amd64'):
            continue
        if 'version' in os_rule and not re.search(os_rule['version'], platform.version()):
            continue
        if any(bool(expected) for expected in rule.get('features', {}).values()):
            continue
        allowed = rule['action'] == 'allow'
    return allowed


def client_jvm_args(instance, game_dir, classpath):
    """Use the installed version's JVM template, with isolated native caches."""
    manifest=json.loads((instance/(instance.name+'.json')).read_text(encoding='utf-8-sig'))
    natives=game_dir/'natives'
    for name in ('java','jna','lwjgl','netty'):
        (natives/name).mkdir(parents=True,exist_ok=True)
    replacements={'natives_directory':str(natives),'launcher_name':'Codex isolated verifier',
                  'launcher_version':'1','classpath':classpath,'library_directory':str(instance.parent.parent/'libraries'),
                  'classpath_separator':';','version_name':instance.name}
    args=[]
    for entry in manifest['arguments']['jvm']:
        if isinstance(entry,dict):
            if not windows_rule_allows(entry): continue
            value=entry['value']
        else: value=entry
        for arg in value if isinstance(value,list) else [value]:
            for key,replacement in replacements.items():
                arg=arg.replace('${'+key+'}',replacement)
            if '${' in arg: raise ValueError('Unresolved JVM template: '+arg)
            args.append(arg)
    return args


def prepare(instance):
    manifest = json.loads((instance / (instance.name + ".json")).read_text(encoding="utf-8-sig"))
    library_root = instance.parent.parent / "libraries"
    # javap/javac in this runtime cannot reliably open a JAR on a Chinese path.
    # Build from an unchanged local copy with an ASCII file name.
    game_copy = ROOT / "build/minecraft.jar"
    game_copy.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(instance / (instance.name + ".jar"), game_copy)
    classpath = [game_copy]
    for lib in manifest["libraries"]:
        if not windows_rule_allows(lib):
            continue
        artifact = lib.get("downloads", {}).get("artifact", {})
        relative = artifact.get("path")
        if not relative and lib.get("name"):
            parts = lib["name"].split(":")
            group, name, version = parts[:3]
            classifier = "-" + parts[3] if len(parts) > 3 else ""
            relative = f"{group.replace('.', '/')}/{name}/{version}/{name}-{version}{classifier}.jar"
        if relative:
            path = library_root / relative
            if path.exists():
                classpath.append(path)
    api_dir = ROOT / "build/api"
    api_dir.mkdir(parents=True, exist_ok=True)
    api_jars = list((instance / "mods").glob("fabric-api-*.jar"))
    if len(api_jars) != 1:
        raise RuntimeError("Expected exactly one Fabric API jar")
    with zipfile.ZipFile(api_jars[0]) as jar:
        for member in jar.namelist():
            if member.startswith("META-INF/jars/") and member.endswith(".jar"):
                dest = api_dir / Path(member).name
                dest.write_bytes(jar.read(member))
                classpath.append(dest)
    cp = ";".join(map(str, classpath))
    (ROOT / "build/classpath.txt").write_text(cp, encoding="utf-8")
    return cp


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--instance", type=Path, required=True, help="Installed 26.3 version folder with matching JSON/JAR and flattened library metadata")
    parser.add_argument("--jdk", type=Path, default=DEFAULT_JDK)
    parser.add_argument("--prepare-only", action="store_true")
    args = parser.parse_args()
    cp = prepare(args.instance)
    if args.prepare_only:
        print("Prepared installed game + loader + library + Fabric API classpath")
        return
    classes = ROOT / "build/classes"
    if classes.exists():
        if classes.is_symlink() or not classes.resolve().is_relative_to((ROOT / "build").resolve()):
            raise RuntimeError("Refusing to clean a classes directory outside this build workspace")
        shutil.rmtree(classes)
    # Fabric makes these exact menu signatures public when the game loads.
    # Compile-only stubs mirror that access; the original game JAR stays unchanged.
    stubs = ROOT / "build/compile-api"
    stubs.mkdir(parents=True, exist_ok=True)
    subprocess.run([str(args.jdk / "bin/javac.exe"), "--release", "25", "-encoding", "UTF-8", "-cp", cp,
                    "-d", str(stubs), *map(str, (ROOT / "compile-api").rglob("*.java"))], check=True)
    classes.mkdir(parents=True, exist_ok=True)
    sources = list((ROOT / "src").rglob("*.java"))
    if not sources:
        raise RuntimeError("No sources")
    result = subprocess.run([str(args.jdk / "bin/javac.exe"), "--release", "25", "-encoding", "UTF-8", "-cp", str(stubs) + ";" + cp, "-d", str(classes), *map(str, sources)])
    if result.returncode:
        raise SystemExit(result.returncode)
    dist = ROOT / "dist"
    dist.mkdir(exist_ok=True)
    target = dist / "ai-partner-bridge-0.11.0+26.3.jar"
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED) as jar:
        for path in classes.rglob("*.class"):
            jar.write(path, path.relative_to(classes).as_posix())
        for path in (ROOT / "resources").rglob("*"):
            if path.is_file():
                jar.write(path, path.relative_to(ROOT / "resources").as_posix())
    print("Built:", target)


if __name__ == "__main__":
    main()
