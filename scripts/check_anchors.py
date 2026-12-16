#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
微信锚点自检（离线、无需真机）。

从源码自动提取 DexKit 字符串锚点（usingEqStrings / usingStrings 调用里的字面量，
含本文件内 val 常量与 listOf 展开），然后扫描微信 APK 的 classes*.dex 字符串表，
报告每个锚点在目标版本里是否还存在。锚点串消失 = 该定位在新版微信必挂，
抢在用户报障前发现。

用法:
    python3 scripts/check_anchors.py wechat.apk [more.apk ...]
    python3 scripts/check_anchors.py wechat.apk --src app/src/main/java --json report.json

退出码: 0 = 全部锚点在位；1 = 有锚点缺失（或参数错误）。

说明:
- 只做"锚点字符串是否仍存在"的预检（AND 组内任一缺失即视为该组危险）。
  DexKit 的结构条件（参数形状/类名前缀）不在本工具范围，真机日志为准。
- 过短(<6)或疑似正则(含 * 、以 (? 开头)的锚点跳过，单独列出。
"""

import argparse
import json
import re
import struct
import sys
import zipfile
from pathlib import Path

CALL_RE = re.compile(r"using(?:Eq)?Strings\s*\(")
STR_RE = re.compile(r'"((?:[^"\\]|\\.)*)"')
CONST_RE = re.compile(r'(?:const\s+)?val\s+(\w+)\s*=\s*"((?:[^"\\]|\\.)*)"')
LISTVAL_RE = re.compile(r'(?:const\s+)?val\s+(\w+)\s*=\s*listOf\s*\(')
IDENT_RE = re.compile(r'[A-Za-z_][A-Za-z0-9_]*')

MIN_LEN = 6


def unescape(s: str) -> str:
    return (
        s.replace("${'$'}", "$")
        .replace(r"\'", "'")
        .replace(r"\"", '"')
        .replace(r"\\", "\\")
        .replace(r"\$", "$")
    )


def extract_call_args(src: str, start: int) -> str:
    """从 '(' 开始做括号配平，返回参数串。"""
    depth = 0
    i = start
    while i < len(src):
        c = src[i]
        if c == "(":
            depth += 1
        elif c == ")":
            depth -= 1
            if depth == 0:
                return src[start + 1 : i]
        i += 1
    return src[start + 1 :]


def strip_comments(src: str) -> str:
    """剥掉 // 与 /* */ 注释（字符串内的 // 保留），避免注释里的锚点被统计。"""
    out = []
    i, n = 0, len(src)
    in_str = False
    while i < n:
        c = src[i]
        if in_str:
            out.append(c)
            if c == "\\" and i + 1 < n:
                out.append(src[i + 1])
                i += 2
                continue
            if c == '"':
                in_str = False
            i += 1
            continue
        if c == '"':
            in_str = True
            out.append(c)
            i += 1
            continue
        if c == "/" and i + 1 < n and src[i + 1] == "/":
            while i < n and src[i] != "\n":
                i += 1
            continue
        if c == "/" and i + 1 < n and src[i + 1] == "*":
            i += 2
            while i + 1 < n and not (src[i] == "*" and src[i + 1] == "/"):
                if src[i] == "\n":
                    out.append("\n")
                i += 1
            i += 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def parse_file(path: Path):
    src = strip_comments(path.read_text(encoding="utf-8", errors="replace"))
    consts = {m.group(1): unescape(m.group(2)) for m in CONST_RE.finditer(src)}
    # val X = listOf("a", "b")  ->  常量列表（用于 *X 展开）
    list_consts = {}
    for m in LISTVAL_RE.finditer(src):
        blob = extract_call_args(src, m.end() - 1)
        list_consts[m.group(1)] = [unescape(s) for s in STR_RE.findall(blob)]

    sites = []  # (line, [literals], [unresolved], [skipped])
    for m in CALL_RE.finditer(src):
        args = extract_call_args(src, m.end() - 1)
        line = src.count("\n", 0, m.start()) + 1
        lits, unresolved, skipped = [], [], []
        # 字面量
        for s in STR_RE.findall(args):
            lits.append(unescape(s))
        # 去掉字符串字面量后扫描裸标识符 / *展开
        stripped = STR_RE.sub('""', args)
        for idm in IDENT_RE.finditer(stripped):
            name = idm.group(0)
            if name in ("listOf", "to", "String"):
                continue
            if name in consts:
                lits.append(consts[name])
            elif name in list_consts:
                lits.extend(list_consts[name])
            else:
                unresolved.append(name)
        sites.append((line, lits, unresolved, skipped))
    return sites


def classify(lit: str):
    if not lit or len(lit) < MIN_LEN:
        return "generic"
    if "*" in lit or lit.startswith("(?"):
        return "regex"
    return "anchor"


def dex_strings(data: bytes):
    """解析 dex 的 string_ids → 字符串集合（MUTF-8 按 UTF-8 近似解码足够）。"""
    if data[:4] != b"dex\n":
        return set()
    string_ids_size = struct.unpack_from("<I", data, 56)[0]
    string_ids_off = struct.unpack_from("<I", data, 60)[0]
    out = set()
    for i in range(string_ids_size):
        (off,) = struct.unpack_from("<I", data, string_ids_off + 4 * i)
        p = off
        shift = 0
        while True:
            b = data[p]
            p += 1
            if not (b & 0x80):
                break
            shift += 7
        end = data.find(b"\x00", p)
        if end < 0:
            continue
        out.add(data[p:end].decode("utf-8", "replace"))
    return out


def apk_strings(apk: Path):
    total = set()
    raw = bytearray()
    dex_count = 0
    with zipfile.ZipFile(apk) as z:
        for name in z.namelist():
            if name.startswith("classes") and name.endswith(".dex"):
                dex_count += 1
                data = z.read(name)
                raw += data
                total |= dex_strings(data)
    return total, bytes(raw), dex_count


def present(needle: str, strings, raw) -> bool:
    """字面量在 string 表里，或在 dex 原始字节的任意形态（类名描述符 Lcom/…; 等）里。"""
    if needle in strings:
        return True
    b = needle.encode("utf-8")
    if b in raw:
        return True
    return needle.replace(".", "/").encode("utf-8") in raw


def main():
    p = argparse.ArgumentParser(description="微信 DexKit 锚点离线自检")
    p.add_argument("apks", nargs="+", help="微信 APK（可多个，逐个出报告）")
    p.add_argument("--src", default="app/src/main/java", help="锚点源码目录")
    p.add_argument("--json", help="输出 JSON 报告路径")
    args = p.parse_args()
    src_root = Path(args.src)

    # 1) 提取锚点
    sites = []  # (relpath, line, lits, unresolved)
    skipped = []
    for f in sorted(src_root.rglob("*")):
        if f.suffix not in (".kt", ".java"):
            continue
        for line, lits, unresolved, _ in parse_file(f):
            anchors, generic, regexy = [], [], []
            for lit in lits:
                c = classify(lit)
                (anchors if c == "anchor" else generic if c == "generic" else regexy).append(lit)
            skipped.extend((str(f.relative_to(src_root)), line, regexy))
            if anchors:
                sites.append((str(f.relative_to(src_root)), line, anchors, unresolved))
            if generic:
                skipped.append((str(f.relative_to(src_root)), line, generic))

    # 2) 逐 APK 校验
    report = {}
    any_miss = False
    for apk_path in args.apks:
        apk = Path(apk_path)
        print(f"== 锚点自检: {apk.name} ({apk.stat().st_size // 1024 // 1024} MB)")
        strings, raw, dex_count = apk_strings(apk)
        print(f"   dex {dex_count} 个, 字符串 {len(strings)} 条")
        misses = []
        ok = 0
        for rel, line, anchors, unresolved in sites:
            missing = [a for a in anchors if not present(a, strings, raw)]
            if missing:
                any_miss = True
                misses.append({"file": rel, "line": line, "missing": missing, "total": len(anchors)})
                print(f"[MISS] {rel}:{line}  {len(anchors) - len(missing)}/{len(anchors)}  缺: {missing[:4]}")
            else:
                ok += 1
        print(f"   结果: {ok} 组在位, {len(misses)} 组有缺失")
        report[apk.name] = {"dex": dex_count, "strings": len(strings), "ok": ok, "misses": misses}

    if args.json:
        Path(args.json).write_text(
            json.dumps({"report": report, "checked": len(sites)}, ensure_ascii=False, indent=2),
            encoding="utf-8",
        )
        print(f"JSON 报告: {args.json}")

    sys.exit(1 if any_miss else 0)


if __name__ == "__main__":
    main()
