#!/bin/sh
# Claude Code의 Stop 훅. 만들어 둔 JAR를 바로 실행하고, 실행할 수 없으면 이유를 알린다.
# 어떤 경우에도 작업을 막지 않도록 0으로 끝난다.
module=$(cd "$(dirname "$0")" && pwd)
jar=$module/build/libs/trajectory-eval.jar
build='./gradlew -p tools/trajectory-eval hook'

say() {
    printf '{"systemMessage":"궤적 평가를 실행하지 못했습니다: %s"}\n' "$1"
    exit 0
}

[ -f "$jar" ] || say "JAR가 없습니다. 저장소 최상위에서 $build 를 실행하세요."

# 마지막 빌드 뒤에 바뀐 소스가 있으면 옛 규칙으로 검사하는 것이므로 함께 알린다.
stale=false
if [ ! -f "$module/build/built" ] ||
    [ -n "$(find "$module/src/main" "$module/build.gradle.kts" -newer "$module/build/built" 2>/dev/null | head -n 1)" ]; then
    stale=true
fi

# 빠른 시작용 캐시. 만들 수 없는 곳에서 만들게 하면 java가 검사를 마치고도 실패로 끝난다.
cache=$module/build/trajectory-eval.jsa
if [ -f "$cache" ] || [ -w "$module/build" ]; then
    set -- -XX:+AutoCreateSharedArchive "-XX:SharedArchiveFile=$cache"
else
    set --
fi

# -Xlog:disable가 없으면 JVM이 stdout에 경고를 섞어 JSON이 깨질 수 있다.
output=$(java -Xlog:disable -XX:+UseSerialGC -XX:TieredStopAtLevel=1 \
    "$@" -Dtrajectory.stale=$stale -jar "$jar" 2>/dev/null) || say "JAR를 실행할 수 없습니다. java -version이 21 이상인지 확인하고 $build 로 다시 빌드하세요."
[ -z "$output" ] || printf '%s\n' "$output"
