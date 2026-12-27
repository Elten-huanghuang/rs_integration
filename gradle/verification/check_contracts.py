"""校验双语资源与统一通道编号。仅需 Python 3 和 JDK，不加载 Forge 或模组。"""
import argparse
import json
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
TABLE = "com.huanghuang.rsintegration.network.packet.NetworkPacketIds"
SOURCE = Path("src/main/java", *TABLE.split(".")).with_suffix(".java")
LANG = Path("src/main/resources/assets/rs_integration/lang")


def language_keys(path):
    def unique(pairs):
        result = {}
        for key, value in pairs:
            if key in result:
                raise ValueError(f"{path.name} 重复翻译键：{key}")
            result[key] = value
        return result

    table = json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique)
    if not isinstance(table, dict) or not all(isinstance(v, str) for v in table.values()):
        raise ValueError(f"{path.name} 必须是字符串翻译表")
    return table.keys()


def compare_languages(directory):
    en = language_keys(directory / "en_us.json")
    zh = language_keys(directory / "zh_cn.json")
    if en != zh:
        raise ValueError(f"zh_cn 缺少：{sorted(en - zh)}；en_us 缺少：{sorted(zh - en)}")
    return len(en)


def retired_ids(source):
    result = set()
    for line in source.splitlines():
        if not re.match(r"\s*//\s*@retired\b", line):
            continue
        match = re.fullmatch(r"\s*//\s*@retired\s+([0-9]+)(?:\s*-\s*([0-9]+))?\s*(?:[:：].*)?", line)
        if not match:
            raise ValueError(f"无效退役标记：{line.strip()}")
        start, end = int(match[1]), int(match[2] or match[1])
        if not 0 <= start <= end <= 255:
            raise ValueError(f"退役编号范围无效：{line.strip()}")
        ids = set(range(start, end + 1))
        if ids & result:
            raise ValueError(f"重复退役编号：{sorted(ids & result)}")
        result.update(ids)
    return result


def active_ids(source):
    # javac 求常量值（包括十六进制和常量表达式），javap 读取而不执行目标字节码。
    with tempfile.TemporaryDirectory() as tmp:
        file = Path(tmp, "NetworkPacketIds.java")
        file.write_text(source, encoding="utf-8")
        subprocess.run(["javac", "-encoding", "UTF-8", "-proc:none", "-d", tmp, str(file)], check=True)
        output = subprocess.check_output(["javap", "-public", "-constants", "-classpath", tmp, TABLE],
                                         encoding="utf-8")
    result = {}
    for line in output.splitlines():
        declaration = line.strip()
        if not (declaration.startswith("public ") and declaration.endswith(";") and "(" not in declaration):
            continue
        field = re.fullmatch(r"public static final int ([^\s=;]+) = (-?\d+);", declaration)
        if field is None:
            raise ValueError(f"包编号必须是公开的 int 编译期常量：{declaration}")
        name, raw = field.groups()
        value = int(raw)
        if not 0 <= value <= 255:
            raise ValueError(f"{name} 的编号 {value} 不在 0..255")
        if value in result:
            raise ValueError(f"{name} 和 {result[value]} 重复使用编号 {value}")
        result[value] = name
    if not result:
        raise ValueError("没有读到任何公开包编号")
    return result


def check_ids(source, previous=None):
    active = active_ids(source)
    retired = retired_ids(source)
    if active.keys() & retired:
        raise ValueError(f"已退役编号不得复用：{sorted(active.keys() & retired)}")
    if previous is not None:
        # 直接读取 PR 目标提交：清掉退役注释或删除活跃编号而不留档都不能过关。
        prior_retired = retired_ids(previous)
        prior_active = active_ids(previous)
        current_numbers = {name: value for value, name in active.items()}
        for value, name in prior_active.items():
            if name in current_numbers and current_numbers[name] != value:
                raise ValueError(f"{name} 的稳定编号从 {value} 变为 {current_numbers[name]}")
            # 同一次变更中删除旧包再分配给新包，编号集合不变，也必须拒绝。
            if value in active and active[value] != name:
                raise ValueError(f"稳定编号 {value} 不得从 {name} 直接转给 {active[value]}")
        lost = (prior_active.keys() | prior_retired) - active.keys() - retired
        if lost:
            raise ValueError(f"丢失历史编号，请补退役标记：{sorted(lost)}")
        recycled = active.keys() & prior_retired
        if recycled:
            raise ValueError(f"复用了基线退役编号：{sorted(recycled)}")
    return len(active), len(retired)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", help="PR 目标提交；传入时同时校验历史编号")
    args = parser.parse_args()
    if args.base is not None and not args.base.strip():
        parser.error("--base 不得为空")
    count = compare_languages(ROOT / LANG)
    previous = (subprocess.check_output(["git", "show", f"{args.base}:{SOURCE.as_posix()}"],
                                        cwd=ROOT, encoding="utf-8") if args.base is not None else None)
    active, retired = check_ids((ROOT / SOURCE).read_text(encoding="utf-8"), previous)
    print(f"双语键 {count} 个；活跃编号 {active} 个；退役编号 {retired} 个。")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        sys.exit(str(exc))
