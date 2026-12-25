#!/usr/bin/env python3
"""Generate Mihon/Tachimanga extension store index (index.json + gzipped index.pb)."""
import gzip
import json
import os
import pathlib

BASE = "https://raw.githubusercontent.com/eoull3/yuri-extensions/main/repo"
SIGNING_KEY = os.environ.get("SIGNING_KEY_FINGERPRINT", "4c4c88bc84b6345faa0485affcc51cb02af73edf582ff7bb4028efd4436c1d65")

STORE = {
    "name": "Eclipsyn Yuri",
    "badgeLabel": "YURI",
    "signingKey": SIGNING_KEY,
    "contact": {"website": "https://github.com/eoull3/yuri-extensions"},
    "iconUrl": f"{BASE}/icon/yurimoonsub.png",
    "extensionList": {
        "extensions": [
            {
                "name": "YuriMoonSub",
                "packageName": "eu.kanade.tachiyomi.extension.ar.yurimoonsub",
                "resources": {
                    "apkUrl": f"{BASE}/apk/yurimoonsub.apk",
                    "iconUrl": f"{BASE}/icon/yurimoonsub.png",
                    "jarUrl": f"{BASE}/apk/yurimoonsub.jar",
                },
                "extensionLib": "1.6",
                "versionCode": "106002",
                "versionName": "1.6.2",
                "contentWarning": "CONTENT_WARNING_NSFW",
                "sources": [
                    {
                        "id": "1683687206447702520",
                        "name": "YuriMoonSub",
                        "language": "ar",
                        "homeUrl": "https://yurimoonsub.blogspot.com",
                    }
                ],
            },
            {
                "name": "Niji Translations",
                "packageName": "eu.kanade.tachiyomi.extension.ar.nijitranslations",
                "resources": {
                    "apkUrl": f"{BASE}/apk/nijitranslations.apk",
                    "iconUrl": f"{BASE}/icon/nijitranslations.png",
                    "jarUrl": f"{BASE}/apk/nijitranslations.jar",
                },
                "extensionLib": "1.6",
                "versionCode": "106004",
                "versionName": "1.6.4",
                "contentWarning": "CONTENT_WARNING_NSFW",
                "sources": [
                    {
                        "id": "2102294221965772686",
                        "name": "Niji Translations",
                        "language": "ar",
                        "homeUrl": "https://niji-translations.com",
                    }
                ],
            },
            {
                "name": "YuriVan",
                "packageName": "eu.kanade.tachiyomi.extension.ar.yurivan",
                "resources": {
                    "apkUrl": f"{BASE}/apk/yurivan.apk",
                    "iconUrl": f"{BASE}/icon/yurivan.png",
                    "jarUrl": f"{BASE}/apk/yurivan.jar",
                },
                "extensionLib": "1.6",
                "versionCode": "106002",
                "versionName": "1.6.2",
                "contentWarning": "CONTENT_WARNING_NSFW",
                "sources": [
                    {
                        "id": "3673792149155180387",
                        "name": "YuriVan",
                        "language": "ar",
                        "homeUrl": "https://www.yurivan.com/ar",
                    }
                ],
            },
            {
                "name": "Rocks Manga",
                "packageName": "eu.kanade.tachiyomi.extension.ar.rocksmanga",
                "resources": {
                    "apkUrl": f"{BASE}/apk/rocksmanga.apk",
                    "iconUrl": f"{BASE}/icon/rocksmanga.png",
                    "jarUrl": f"{BASE}/apk/rocksmanga.jar",
                },
                "extensionLib": "1.6",
                "versionCode": "106001",
                "versionName": "1.6.1",
                "contentWarning": "CONTENT_WARNING_MIXED",
                "sources": [
                    {
                        "id": "3301038340499911137",
                        "name": "Rocks Manga",
                        "language": "ar",
                        "homeUrl": "https://rocksmanga.com",
                    }
                ],
            },
        ]
    },
}

WARNING_VALUES = {
    "CONTENT_WARNING_SAFE": 1,
    "CONTENT_WARNING_MIXED": 2,
    "CONTENT_WARNING_NSFW": 3,
}


def varint(value: int) -> bytes:
    out = bytearray()
    while True:
        byte = value & 0x7F
        value >>= 7
        if value:
            out.append(byte | 0x80)
        else:
            out.append(byte)
            return bytes(out)


def field_varint(number: int, value: int) -> bytes:
    return varint(number << 3) + varint(value)


def field_bytes(number: int, payload: bytes) -> bytes:
    return varint((number << 3) | 2) + varint(len(payload)) + payload


def field_str(number: int, text: str) -> bytes:
    return field_bytes(number, text.encode("utf-8"))


def encode_store(store: dict) -> bytes:
    out = b""
    out += field_str(1, store["name"])
    out += field_str(2, store["badgeLabel"])
    out += field_str(3, store["signingKey"])
    contact = b""
    if store["contact"].get("website"):
        contact += field_str(1, store["contact"]["website"])
    if store["contact"].get("discord"):
        contact += field_str(2, store["contact"]["discord"])
    out += field_bytes(4, contact)
    out += field_str(5, store["iconUrl"])

    extension_list = b""
    for ext in store["extensionList"]["extensions"]:
        resources = b""
        resources += field_str(1, ext["resources"]["apkUrl"])
        resources += field_str(2, ext["resources"]["iconUrl"])
        resources += field_str(501, ext["resources"]["jarUrl"])

        encoded = b""
        encoded += field_str(1, ext["name"])
        encoded += field_str(2, ext["packageName"])
        encoded += field_bytes(3, resources)
        encoded += field_str(4, ext["extensionLib"])
        encoded += field_varint(5, int(ext["versionCode"]))
        encoded += field_str(6, ext["versionName"])
        encoded += field_varint(7, WARNING_VALUES[ext["contentWarning"]])
        for source in ext["sources"]:
            encoded_source = b""
            encoded_source += field_varint(1, int(source["id"]))
            encoded_source += field_str(2, source["name"])
            encoded_source += field_str(3, source["language"])
            encoded_source += field_str(4, source["homeUrl"])
            encoded += field_bytes(8, encoded_source)
        extension_list += field_bytes(1, encoded)
    out += field_bytes(101, extension_list)
    return out


def main() -> None:
    repo_dir = pathlib.Path(__file__).resolve().parent.parent / "repo"
    repo_dir.mkdir(parents=True, exist_ok=True)
    # Only list extensions whose files were actually built/published, so the
    # index never points at missing APK/JAR/icon files.
    extensions = []
    for ext in STORE["extensionList"]["extensions"]:
        resources = ext["resources"]
        paths = [
            repo_dir / "apk" / pathlib.PurePosixPath(resources["apkUrl"]).name,
            repo_dir / "apk" / pathlib.PurePosixPath(resources["jarUrl"]).name,
            repo_dir / "icon" / pathlib.PurePosixPath(resources["iconUrl"]).name,
        ]
        if all(p.is_file() for p in paths):
            extensions.append(ext)
        else:
            print("skipping", ext["name"], "(files not built yet)")
    STORE["extensionList"]["extensions"] = extensions
    (repo_dir / "index.json").write_text(
        json.dumps(STORE, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    (repo_dir / "index.pb").write_bytes(gzip.compress(encode_store(STORE), mtime=0))
    print("wrote", repo_dir / "index.json", repo_dir / "index.pb")


if __name__ == "__main__":
    main()
