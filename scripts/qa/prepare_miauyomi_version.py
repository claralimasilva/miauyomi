"""Prepare an Android patch version without publishing or rewriting a tag."""
import argparse
import json
import re
from pathlib import Path

TAG = re.compile(r"miauyomi-v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})")
NAME = re.compile(r'(?m)^([ \t]*versionName[ \t]*=[ \t]*)"([0-9]+\.[0-9]+\.[0-9]+)"([ \t]*)$')
CODE = re.compile(r"(?m)^([ \t]*versionCode[ \t]*=[ \t]*)([1-9][0-9]{0,9})([ \t]*)$")
MAX_CODE = 2_100_000_000


def read_version(source: str) -> tuple[tuple[int, ...], int]:
    names, codes = list(NAME.finditer(source)), list(CODE.finditer(source))
    if len(names) != 1 or len(codes) != 1:
        raise ValueError("Esperava uma versão e um código estáveis no Gradle.")
    tag = TAG.fullmatch("miauyomi-v" + names[0][2])
    code = int(codes[0][2])
    if tag is None or code > MAX_CODE:
        raise ValueError("Versão ou código Android fora do intervalo.")
    return tuple(map(int, tag.groups())), code


def plan(current: str, released: str, tag: str) -> tuple[str, dict]:
    version, code = read_version(current)
    release_version, release_code = read_version(released)
    expected = "miauyomi-v" + ".".join(map(str, release_version))
    if tag != expected:
        raise ValueError("A tag não corresponde à versão do APK publicado.")
    if version != release_version or code != release_code:
        raise ValueError("A main já tem outra versão ou um código divergente. Confira antes de avançar.")
    if code >= MAX_CODE or version[2] >= 999_999_999:
        raise ValueError("Não dá para avançar automaticamente o código ou o patch.")
    formatted = f"{version[0]}.{version[1]}.{version[2]+1}"
    next_code = code + 1
    updated = NAME.sub(lambda m: f'{m[1]}"{formatted}"{m[3]}', current)
    updated = CODE.sub(lambda m: f"{m[1]}{next_code}{m[3]}", updated)
    return updated, {
        "tag": f"miauyomi-v{formatted}",
        "versionName": formatted,
        "versionCode": next_code,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--file", type=Path, required=True)
    parser.add_argument("--released-file", type=Path, required=True)
    parser.add_argument("--released-tag", required=True)
    parser.add_argument("--write", action="store_true")
    args = parser.parse_args()
    try:
        updated, descriptor = plan(
            args.file.read_text(), args.released_file.read_text(), args.released_tag
        )
    except ValueError as error:
        parser.exit(2, f"{error}\n")
    if args.write:
        args.file.write_text(updated)
    print(json.dumps(descriptor, ensure_ascii=True))


if __name__ == "__main__":
    main()
