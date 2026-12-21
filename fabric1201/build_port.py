"""Build against the installed Utopia Fabric release with Yarn names, then remap back to intermediary."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent
BUILD = ROOT / "build"
sys.path.insert(0,str(ROOT.parent))
from test_lifecycle import lease

# Validation builds can be consumed by both verifiers without overwriting a released JAR or its reports.
DIST = BUILD/'validation-dist' if os.getenv('AI_PARTNER_STAGING')=='1' else ROOT.parent/'dist'
INSTANCE = None
MOD = "ai-partner-bridge-0.12.4+1.20.1.jar"
LIGHT = "ai-partner-lights-1.0.1+1.20.1.jar"
JAVA = Path(os.environ.get("JAVA_HOME",".")) / "bin"
if not (JAVA/"javac.exe").is_file(): JAVA = Path(shutil.which("javac")).parent
FABRIC = "https://maven.fabricmc.net/net/fabricmc/"

def artifact(url, name):
    dest = BUILD / name
    if not dest.exists():
        data = urllib.request.urlopen(url, timeout=45).read()
        digest = urllib.request.urlopen(url + ".sha1", timeout=20).read().decode().strip().split()[0]
        assert hashlib.sha1(data).hexdigest() == digest
        dest.write_bytes(data)
    return dest

def libraries():
    manifest = json.loads((INSTANCE / (INSTANCE.name + ".json")).read_text(encoding="utf-8-sig"))
    result = []
    for lib in manifest["libraries"]:
        os_rules = lib.get("rules", [])
        if os_rules and not any(r.get("action")=="allow" and r.get("os",{}).get("name","windows")=="windows" for r in os_rules):
            continue
        parts = lib["name"].split(":")
        group, name, ver = parts[:3]
        rel = lib.get("downloads",{}).get("artifact",{}).get("path")
        classifier = "-" + parts[3] if len(parts)>3 else ""
        if classifier and classifier != "-natives-windows": continue
        jar = INSTANCE.parent.parent / "libraries" / (rel or f"{group.replace('.','/')}/{name}/{ver}/{name}-{ver}{classifier}.jar")
        if jar.is_file() and jar not in result: result.append(jar)
    return result

def remap(src, dest, ns1, ns2, cp):
    subprocess.run([str(JAVA/"java.exe"),"-Xmx1800M","-jar",str(BUILD/"remapper.jar"),str(src),str(dest),
                    str(BUILD/"yarn.tiny"),ns1,ns2,*map(str,cp),"--ignoreConflicts"],check=True)

def prepare():
    BUILD.mkdir(exist_ok=True)
    artifact(FABRIC+"tiny-remapper/0.10.4/tiny-remapper-0.10.4-fat.jar","remapper.jar")
    yarn = artifact(FABRIC+"yarn/1.20.1+build.10/yarn-1.20.1+build.10-v2.jar","yarn.jar")
    with zipfile.ZipFile(yarn) as z:
        target=BUILD/'yarn.tiny'
        mappings=z.read('mappings/mappings.tiny')
        if not target.is_file() or target.read_bytes()!=mappings:target.write_bytes(mappings)
    named = BUILD/"named.jar"
    if not named.exists() or not (BUILD/"compile-intermediary.jar").exists():
        game, = (INSTANCE/".fabric/remappedJars").glob("minecraft-1.20.1-*/client-intermediary.jar")
        carpet, = (INSTANCE/"mods").glob("*fabric-carpet*.jar")
        api, = (INSTANCE/"mods").glob("fabric-api-*.jar")
        seen = set()
        def merge(src, out):
            with zipfile.ZipFile(src) as z:
                for n in z.namelist():
                    if n.endswith(".class") and not n.startswith("META-INF/") and n not in seen:
                        out.writestr(n,z.read(n)); seen.add(n)
        with zipfile.ZipFile(BUILD/"compile-intermediary.jar","w") as combined, zipfile.ZipFile(api) as bundle:
            merge(game,combined); merge(carpet,combined)
            for n in bundle.namelist():
                if n.startswith("META-INF/jars/") and n.endswith(".jar"): merge(io.BytesIO(bundle.read(n)),combined)
        tmp = BUILD/"named.tmp.jar"
        remap(BUILD/"compile-intermediary.jar",tmp,"intermediary","named",libraries())
        tmp.replace(named)
    # Compile the optional Trinkets adapter against the pack's API; never bundle it.
    trinkets, = (INSTANCE/"mods").glob("trinkets-*.jar")
    trinkets_named = BUILD/("named-" + trinkets.name)
    if not trinkets_named.exists():
        local_copy = BUILD/trinkets.name
        shutil.copyfile(trinkets,local_copy)
        remap(local_copy,trinkets_named,"intermediary","named",[BUILD/"compile-intermediary.jar",*libraries()])
    # Compile optional integration annotations only; the IPN implementation is never bundled.
    ipn = BUILD/'ipn.jar'
    if not ipn.exists():shutil.copyfile(next((INSTANCE/'mods').glob('InventoryProfilesNext-*.jar')),ipn)
    return [named,trinkets_named,ipn,*libraries()]

def compile_jar(sources,name,resources):
    cp = prepare()
    if name != MOD:
        cp.append(BUILD/("dev-"+MOD))
    classes = BUILD/("classes-"+name)
    if classes.exists():
        for f in classes.rglob("*.class"): f.unlink()
    classes.mkdir(exist_ok=True)
    subprocess.run([str(JAVA/"javac.exe"),"--release","17","-encoding","UTF-8","-proc:none","-classpath",
                    os.pathsep.join(map(str,cp)),"-d",str(classes),*map(str,sources)],check=True)
    dev = BUILD/("dev-"+name)
    with zipfile.ZipFile(dev,"w",zipfile.ZIP_DEFLATED) as jar:
        for root in (classes,resources):
            for f in root.rglob("*"):
                if f.is_file(): jar.write(f,f.relative_to(root).as_posix())
    DIST.mkdir(parents=True,exist_ok=True)
    out = (DIST if name in {MOD,LIGHT} else BUILD)/name
    remap(dev,out,"named","intermediary",cp)
    return out

def main():
    global INSTANCE
    args=argparse.ArgumentParser()
    args.add_argument("--prepare",action="store_true")
    args.add_argument("--instance",type=Path,required=True,help="Installed Minecraft 1.20.1 Fabric instance")
    options=args.parse_args()
    INSTANCE=options.instance.expanduser().resolve(strict=True)
    if options.prepare: prepare()
    else:
        source = list((ROOT/"src").rglob("*.java")) + [ROOT.parent/"src/local/aipartner/client/CompanionHostLifecycle.java"]
        print(compile_jar(source,MOD,ROOT/"resources"))
        print(compile_jar((ROOT/"lights/src").rglob("*.java"),LIGHT,ROOT/"lights/resources"))

if __name__ == "__main__":
    with lease('fabric1201'):main()
