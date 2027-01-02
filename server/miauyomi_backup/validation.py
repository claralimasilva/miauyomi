"""Bounded V1 DTO/gzip validation reused from the reviewed #24 fixture."""
from hashlib import sha256
import json
import zlib

import math
import re
from urllib.parse import urlsplit


def shape(value, required, optional=()):
    if type(value) is not dict or not set(required) <= value.keys() <= set(required) | set(optional):
        raise ValueError("unexpected snapshot fields")


def text(value, maximum, nonblank=False):
    if type(value) is not str or (nonblank and not value.strip()) or len(value.encode("utf-16-le")) > maximum * 2:
        raise ValueError("invalid snapshot text")
    return value


def array(value):
    if type(value) is not list:
        raise ValueError("expected snapshot array")
    return value


def unique(values):
    result = set()
    for value in values:
        if value in result:
            raise ValueError("duplicate snapshot item")
        result.add(value)
    return result


def integer(value, minimum=-(2**63)):
    if type(value) is not int or not minimum <= value < 2**63:
        raise ValueError("invalid snapshot integer")


def source_id(value):
    if type(value) is not str or not re.fullmatch(r"0|-?[1-9][0-9]{0,18}", value):
        raise ValueError("invalid source ID")
    integer(int(value))
    return value


def locator(value):
    text(value, 2048, nonblank=True)
    if (
        any(ord(c) < 32 or 127 <= ord(c) <= 159 or c in "\\?#" for c in value)
        or value.lower().startswith(("//", "/storage/", "/sdcard/", "/data/", "/mnt/"))
        or ".." in value.split("/")
    ):
        raise ValueError("private or invalid locator")
    if ":" in value:
        url = urlsplit(value)
        if url.scheme != "https" or not url.hostname or url.username is not None or url.password is not None:
            raise ValueError("private or invalid locator")
    return value


def validate_chapter(chapter):
    shape(chapter, ("locator", "title", "read", "page", "version", "number", "order"))
    text(chapter["title"], 512)
    integer(chapter["page"], 0)
    integer(chapter["version"], 0)
    integer(chapter["order"])
    number = chapter["number"]
    if type(chapter["read"]) is not bool or type(number) not in (int, float) or not math.isfinite(number):
        raise ValueError("invalid chapter progress")
    return locator(chapter["locator"])


def validate_work(work, categories):
    shape(work, ("sourceId", "locator", "title", "favorite", "favoriteChangedAt", "addedAt"), ("categories", "chapters"))
    identifier = source_id(work["sourceId"])
    text(work["title"], 512, nonblank=True)
    integer(work["favoriteChangedAt"], 0)
    integer(work["addedAt"], 0)
    if identifier == "0" or type(work["favorite"]) is not bool:
        raise ValueError("invalid work")
    if any(text(category, 256) not in categories for category in array(work.get("categories", []))):
        raise ValueError("unregistered category")
    unique(validate_chapter(chapter) for chapter in array(work.get("chapters", [])))
    return identifier, locator(work["locator"])


def validate_source(source):
    shape(source, ("id", "name"), ("language", "extensionName", "extensionPackage"))
    text(source["name"], 256)
    text(source.get("language", ""), 32)
    if source.get("extensionName") is not None:
        text(source["extensionName"], 256)
    package = source.get("extensionPackage")
    if package is not None and not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+", text(package, 256)):
        raise ValueError("invalid extension package")
    return source_id(source["id"])


def validate_snapshot(payload):
    categories = unique(text(category, 256, True) for category in payload["categories"])
    unique(validate_source(source) for source in payload["sources"])
    unique(validate_work(work, categories) for work in payload["manga"])


MAX_COMPRESSED = 6 * 1024 * 1024
MAX_EXPANDED = 24 * 1024 * 1024


def validate_gzip(data, size, digest):
    if not 0 < size <= MAX_COMPRESSED or len(data) != size or sha256(data).hexdigest() != digest:
        raise ValueError("object integrity")
    if data[:4] != bytes((31, 139, 8, 0)):
        raise ValueError("gzip header")
    decoder = zlib.decompressobj(wbits=31)
    raw = decoder.decompress(data, MAX_EXPANDED + 1)
    if len(raw) > MAX_EXPANDED or not decoder.eof or decoder.unused_data:
        raise ValueError("gzip boundary")

    def unique_fields(pairs):
        fields = dict(pairs)
        if len(fields) != len(pairs):
            raise ValueError("duplicate JSON field")
        return fields

    payload = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_fields)
    if (
        type(payload) is not dict or payload.keys() != {"schema", "manga", "categories", "sources"}
        or type(payload["schema"]) is not int or payload["schema"] != 1
        or any(type(payload[name]) is not list for name in ("manga", "categories", "sources"))
    ):
        raise ValueError("snapshot shape")
    return payload


