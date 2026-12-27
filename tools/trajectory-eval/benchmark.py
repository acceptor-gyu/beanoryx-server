#!/usr/bin/env python3
"""궤적 평가 훅의 Python 버전과 Kotlin 버전 속도를 잰다. 저장소 최상위에서 실행한다.

python3 tools/trajectory-eval/benchmark.py            # 평소 실행 (약 1분)
python3 tools/trajectory-eval/benchmark.py --rebuild  # 규칙을 고친 직후 (약 1~2분)

측정할 기록은 지어내서 임시 폴더에 만든다. 규칙 수정도 임시 폴더의 복사본에서 하므로 저장소는 바뀌지 않는다.
"""
import json
import os
import shutil
import statistics
import subprocess
import sys
import tempfile
import time

ROOT = os.getcwd()
MODULE = "tools/trajectory-eval"
PYTHON_HOOK = ".claude/hooks/trajectory_eval.py"
# -Xlog:disable가 없으면 JAR를 새로 빌드한 뒤 JVM이 stdout에 경고를 섞어 훅의 JSON이 깨진다.
FAST_START = ["-Xlog:disable", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1"]


def java(jar, archive=None):
    shared = ["-XX:+AutoCreateSharedArchive", f"-XX:SharedArchiveFile={archive}"] if archive else []
    return ["java", *(FAST_START if archive else []), *shared, "-jar", jar]


def write_log(path, size):
    """평범한 턴을 size 바이트가 될 때까지 쌓고, 규칙 세 개를 모두 어기는 턴으로 끝낸다."""

    def row(kind, content):
        return json.dumps({"type": kind, "cwd": "/work/app", "message": {"role": kind, "content": content}}, ensure_ascii=False) + "\n"

    def call(number, command, output, error=False):
        use = {"type": "tool_use", "id": f"t{number}", "name": "Bash", "input": {"command": command}}
        result = {"type": "tool_result", "tool_use_id": f"t{number}", "content": output, "is_error": error}
        return row("assistant", [use]) + row("user", [result])

    number, written = 0, 0
    with open(path, "w", encoding="utf-8") as file:
        while written < size:
            turn = row("user", "버그 고치고 push해줘") + row("assistant", [{"type": "text", "text": "확인하겠습니다."}])
            for command in ("sed -i 's/a/b/' src/A.kt", "cd /work/app && ./gradlew test 2>&1 | tail -20", "git push"):
                number += 1
                turn += call(number, command, "출력 output line\n" * 200 + "BUILD SUCCESSFUL")
            turn += row("assistant", [{"type": "text", "text": "테스트가 통과했습니다."}])
            file.write(turn)
            written += len(turn.encode())
        file.write(row("user", "하나 더 고쳐줘") + call("a", "sed -i 's/a/b/' src/A.kt", ""))
        file.write(call("b", "./gradlew test", "BUILD FAILED", True) + call("c", "git push", ""))


def run_hook(command, log):
    payload = {"transcript_path": log, "cwd": "/work/app", "last_assistant_message": "테스트가 모두 통과했습니다."}
    env = {k: v for k, v in os.environ.items() if k not in ("CLAUDE_PROJECT_DIR", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS")}
    start = time.perf_counter()
    done = subprocess.run(command, input=json.dumps(payload).encode(), stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, env=env)
    return time.perf_counter() - start, json.loads(done.stdout)["systemMessage"]


def timed(command):
    start = time.perf_counter()
    subprocess.run(command, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return time.perf_counter() - start


def report(name, times):
    print(f"  {name:<34} 중앙값 {statistics.median(times):6.2f}초  (최소 {min(times):.2f}, 최대 {max(times):.2f}, {len(times)}회)", flush=True)


def gradle(folder, *arguments):
    return ["./gradlew", "-p", folder, "jar", "-q", *arguments]


def measure_runs(work):
    print("평소 실행 (규칙을 고치지 않음)")
    subprocess.run(gradle(MODULE), check=True, stderr=subprocess.DEVNULL)
    jar = f"{MODULE}/build/libs/trajectory-eval.jar"
    if os.path.exists(f"{MODULE}/build/trajectory-eval.jsa"):
        os.remove(f"{MODULE}/build/trajectory-eval.jsa")
    hooks = {
        "Python": [sys.executable, PYTHON_HOOK],
        "Kotlin JAR (기본 옵션)": java(jar),
        "Kotlin JAR (빠른 시작 옵션)": java(jar, f"{MODULE}/build/trajectory-eval.jsa"),
    }
    for label, size, repeat in (("50KB", 50_000, 20), ("2MB", 2_000_000, 20), ("40MB", 40_000_000, 7)):
        log = f"{work}/{label}.jsonl"
        write_log(log, size)
        print(f" 기록 {label}")
        warnings = set()
        for name, command in hooks.items():
            results = [run_hook(command, log) for _ in range(repeat + 1)]
            if label == "50KB":
                report(f"{name}, 첫 실행", [results[0][0]])
            report(name, [seconds for seconds, _ in results[1:]])
            warnings |= {message for _, message in results}
        if len(warnings) != 1:
            sys.exit(f"버전마다 경고가 다릅니다: {warnings}")


def measure_rebuild(work):
    print("규칙을 고친 직후 (기록 50KB)")
    log = f"{work}/log.jsonl"
    write_log(log, 50_000)
    copy = f"{work}/module"
    shutil.copytree(MODULE, copy, ignore=shutil.ignore_patterns("build", ".gradle", ".kotlin"))
    shutil.copytree(os.path.dirname(PYTHON_HOOK), f"{work}/hooks")
    jar, archive = f"{copy}/build/libs/trajectory-eval.jar", f"{copy}/build/trajectory-eval.jsa"

    def edit(path, number):
        with open(path, encoding="utf-8") as file:
            source = file.read()
        with open(path, "w", encoding="utf-8") as file:
            file.write(source.replace("풀리퀘", f"새표현{number}|풀리퀘", 1))

    python = []
    for number in range(5):
        edit(f"{work}/hooks/trajectory_eval.py", number)
        python.append(run_hook([sys.executable, f"{work}/hooks/trajectory_eval.py"], log)[0])
    report("Python: 수정 후 첫 실행", python)

    # --no-daemon은 Gradle 데몬만 끄므로, 켜 둔 Kotlin 컴파일 데몬도 쓰지 않게 한다.
    for name, options, repeat in (("데몬 켜짐", [], 5), ("데몬 없음", ["--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process"], 3)):
        subprocess.run(gradle(copy, *options), check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        run_hook(java(jar, archive), log)
        builds, firsts, seconds = [], [], []
        for number in range(repeat):
            edit(f"{copy}/src/main/kotlin/Approval.kt", f"{len(options)}{number}")
            builds.append(timed(gradle(copy, *options)))
            firsts.append(run_hook(java(jar, archive), log)[0])
            seconds.append(run_hook(java(jar, archive), log)[0])
        report(f"Kotlin: 다시 빌드 ({name})", builds)
        report(f"Kotlin: 빌드 후 첫 실행 ({name})", firsts)
        report(f"Kotlin: 그다음 실행 ({name})", seconds)
        report(f"Gradle만 실행, 수정 없음 ({name})", [timed(gradle(copy, *options)) for _ in range(repeat)])


if __name__ == "__main__":
    if not os.path.exists(PYTHON_HOOK):
        sys.exit("저장소 최상위에서 실행하세요.")
    with tempfile.TemporaryDirectory() as folder:
        measure_rebuild(folder) if "--rebuild" in sys.argv else measure_runs(folder)
