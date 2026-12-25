#!/usr/bin/env python3
"""Keep only the lines of committed Gradle lockfiles that ship, so OSV-Scanner checks what the release carries.

A committed gradle.lockfile lists every locked configuration: test, lint and annotation-processor classpaths as well as
the runtime classpaths that end up in the APK. A line is kept when at least one of its configurations is a shipping
runtime classpath, judged by the words of its camelCase name exactly as rules/gradle/assay-lockfiles.init.gradle judges
them. Lines without configurations, comments and `empty=` are kept. Prints how many lines it set aside per file.

    lockfile-shipping.py <root>
"""
import pathlib
import re
import sys

NOT_SHIPPING = {"test", "debug", "benchmark", "lint", "kapt", "ksp", "processor", "instrumented", "baseline"}


def ships(config: str) -> bool:
    words = [w.lower() for w in re.split(r"(?<=[a-z0-9])(?=[A-Z])", config)]
    return config.lower().endswith("runtimeclasspath") and not any(w in NOT_SHIPPING for w in words)


def keep(line: str) -> bool:
    text = line.strip()
    if not text or text.startswith("#") or text.startswith("empty=") or "=" not in text:
        return True
    configs = [c for c in text.split("=", 1)[1].split(",") if c]
    return not configs or any(ships(c) for c in configs)


def main(root: str) -> None:
    for lockfile in sorted(pathlib.Path(root).rglob("gradle.lockfile")):
        if lockfile.is_symlink() or not lockfile.is_file():
            continue
        lines = lockfile.read_text(encoding="utf-8", errors="replace").splitlines()
        kept = [l for l in lines if keep(l)]
        if len(kept) != len(lines):
            lockfile.write_text("\n".join(kept) + "\n", encoding="utf-8")
            print(f"{lockfile.relative_to(root)}: set aside {len(lines) - len(kept)} line(s) used only by tests, lint or build tools")


if __name__ == "__main__":
    main(sys.argv[1])
