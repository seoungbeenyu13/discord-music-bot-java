#!/usr/bin/env bash
# ☕ Bot UI Java 10.0 실행 스크립트
# Galaxy S22+ / 8GB RAM 기기에서 JDA + Lavaplayer 가 쾌적하게 돌도록
# JVM 메모리를 -Xms256m -Xmx768m 로 설정합니다. (JAVA_OPTS 로 덮어쓸 수 있어요)
# `?업데이트` 가 성공하면 종료 코드 0 으로 프로세스가 끝나고, 이 스크립트가
# 자동으로 다시 빌드해서 재시작합니다.

set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

VERSION="$(cat VERSION 2>/dev/null | tr -d '[:space:]')"
JAVA_OPTS="${JAVA_OPTS:--Xms256m -Xmx768m}"

# 버전이 바뀌어도 스크립트를 고칠 필요가 없도록 jar 이름을 하드코딩하지 않습니다.
# VERSION 에 맞는 jar 가 있으면 그것을, 없으면 build/libs 의 가장 최근 *-all.jar 를 고릅니다.
find_jar() {
  JAR=""
  if [ -n "$VERSION" ] && [ -f "build/libs/discord-music-bot-java-${VERSION}-all.jar" ]; then
    JAR="build/libs/discord-music-bot-java-${VERSION}-all.jar"
    return
  fi
  JAR="$(ls -1t build/libs/discord-music-bot-java-*-all.jar 2>/dev/null | head -n 1 || true)"
}

if ! command -v java >/dev/null 2>&1; then
  echo "❌ java 를 찾을 수 없어요. ./setup_termux.sh 를 먼저 실행해 주세요."
  exit 1
fi

find_jar
if [ -z "$JAR" ]; then
  echo "📦 빌드된 jar 가 없어 gradle build 를 먼저 실행합니다..."
  gradle build -x test --no-daemon --console=plain || {
    echo "❌ 빌드에 실패했어요."
    exit 1
  }
  find_jar
  if [ -z "$JAR" ]; then
    echo "❌ 빌드는 됐지만 build/libs/discord-music-bot-java-*-all.jar 파일을 찾지 못했어요."
    exit 1
  fi
fi

if command -v termux-wake-lock >/dev/null 2>&1; then
  termux-wake-lock || true
fi

echo "☕ Bot UI Java ${VERSION:-?} 시작 (JAVA_OPTS=$JAVA_OPTS, JAR=$JAR)"

while true; do
  find_jar
  if [ -z "$JAR" ]; then
    echo "❌ 실행할 jar 를 찾지 못했어요. gradle build -x test --no-daemon 을 실행해 주세요."
    exit 1
  fi
  # shellcheck disable=SC2086
  java $JAVA_OPTS -Dfile.encoding=UTF-8 -jar "$JAR" "$@"
  code=$?

  if [ "$code" -eq 0 ]; then
    echo ""
    echo "🔄 업데이트로 봇이 정상 종료됐어요. 3초 뒤 새 코드로 다시 시작합니다..."
    sleep 3
    if command -v gradle >/dev/null 2>&1; then
      echo "🔨 바뀐 코드를 다시 빌드하는 중..."
      gradle build -x test --no-daemon --console=plain || echo "⚠️ 다시 빌드하지 못했어요. 기존 jar 로 다시 시작합니다."
    fi
    continue
  fi

  echo ""
  echo "봇이 종료됐어요 (exit $code)."
  echo "💡 일반 종료(Ctrl+C) 또는 오류입니다. 다시 켜려면 ./run_termux.sh 를 실행해 주세요."
  break
done
