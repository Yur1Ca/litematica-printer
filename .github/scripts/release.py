"""Validate or publish a numbered GitHub Release for the checked-out commit."""

import argparse
import json
import os
import re
import subprocess
import zipfile
from pathlib import Path


# Versions through RC11 were issued before releases moved back to GitHub.
LAST_LEGACY_RC = 11
RC = re.compile(r"RC([1-9][0-9]*)")


def github_list(repo, resource):
    pages = subprocess.check_output([
        "gh", "api", "--paginate", "--slurp", f"repos/{repo}/{resource}?per_page=100"
    ])
    return [item for page in json.loads(pages) for item in page]


def check_release(tag, sha, tags, releases):
    commits = {item["name"]: item["commit"]["sha"] for item in tags}
    matching = [item for item in releases if item["tag_name"] == tag]
    if tag in commits and commits[tag] != sha:
        raise SystemExit(f"{tag} already points to a different commit. Rerun the original workflow.")
    if any(not item["draft"] for item in matching):
        raise SystemExit(f"{tag} is already published. Published releases cannot be replaced.")
    if matching:
        draft = matching[0]
        if (len(matching) != 1 or tag not in commits or draft["name"] != f"Hana-{tag}"
                or draft["target_commitish"] != sha):
            raise SystemExit(f"Cannot safely resume the existing draft for {tag}.")

    names = set(commits) | {item["tag_name"] for item in releases}
    used = [int(m[1]) for name in names - {tag} if (m := RC.fullmatch(name))]
    expected = f"RC{max([LAST_LEGACY_RC, *used]) + 1}"
    if tag != expected:
        raise SystemExit(f"Expected {expected}, got {tag}.")
    return tag in commits, bool(matching)


def release_files(tag):
    version = f"Hana-{tag}"
    libs = Path("fabricWrapper/build/libs")
    targets = sorted(p.parent.name for p in Path("versions").glob("*/gradle.properties"))
    if not targets:
        raise SystemExit("No Minecraft targets found.")
    files = [libs / f"Litematica-Printer-{version}.jar"]
    files.extend(libs / "jars" / f"Litematica-Printer-{mc}-{version}.jar" for mc in targets)
    for path in files:
        with zipfile.ZipFile(path) as jar:
            if json.loads(jar.read("fabric.mod.json"))["version"] != version:
                raise SystemExit(f"Unexpected mod version in {path}.")
    return files


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("check", "publish"))
    args = parser.parse_args()
    tag = os.environ["RELEASE_TAG"]
    if not RC.fullmatch(tag):
        raise SystemExit("Enter RC followed by a positive integer, e.g. RC12.")
    sha = os.environ["GITHUB_SHA"]
    repo = os.environ["GITHUB_REPOSITORY"]
    if subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip() != sha:
        raise SystemExit("The checkout does not match the workflow commit.")

    # Repeat the remote check after the build in case another release was published.
    tagged, draft = check_release(tag, sha, github_list(repo, "tags"), github_list(repo, "releases"))
    if args.action == "check":
        print(f"Validated {tag} for {sha}.")
        return

    files = release_files(tag)
    if not tagged:
        # Create only. Never move a tag, even if master advances during the build.
        subprocess.run([
            "gh", "api", "--method", "POST", f"repos/{repo}/git/refs",
            "-f", f"ref=refs/tags/{tag}", "-f", f"sha={sha}",
        ], check=True)

    release = ["gh", "release"]
    if draft:
        # Only a matching, unpublished draft can be repaired after an interrupted upload.
        subprocess.run([*release, "upload", tag, "--repo", repo, "--clobber", *files], check=True)
        subprocess.run([*release, "edit", tag, "--repo", repo, "--draft=false",
                        "--prerelease=false", "--latest"], check=True)
    else:
        subprocess.run([*release, "create", tag, "--repo", repo, "--verify-tag", "--target", sha,
                        "--title", f"Hana-{tag}", "--generate-notes", "--latest", *files], check=True)


if __name__ == "__main__":
    main()
