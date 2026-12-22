#!/usr/bin/env bash
# ☕ Bot UI Java 1.0 실행 스크립트
# Galaxy S22+ / 8GB RAM 기기에서 JDA + Lavaplayer 가 쾌적하게 돌도록
# JVM 메모리를 -Xms256m -Xmx768m 로 설정합니다. (JAVA_OPTS 로 덮어쓸 수 있어요)
# `?업데이트` 가 성공하면 종료 코드 0 으로 프로세스가 끝나고, 이 스크립트가
# 자동으로 다시 빌드해서 재시작합니다.

set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

JAR="build/libs/discord-music-bot-java-1.0-all.jar"
JAVA_OPTS="${JAVA_OPTS:--Xms256m -Xmx768m}"

if ! command -v java >/dev/null 2>&1; then
  echo "❌ java 를 찾을 수 없어요. ./setup_termux.sh 를 먼저 실행해 주세요."
  exit 1
fi

if [ ! -f "$JAR" ]; then
  echo "📦 빌드된 jar 가 없어 gradle build 를 먼저 실행합니다..."
  gradle build -x test --no-daemon --console=plain || {
    echo "❌ 빌드에 실패했어요."
    exit 1
  }
fi

if command -v termux-wake-lock >/dev/null 2>&1; then
  termux-wake-lock || true
fi

echo "☕ Bot UI Java 1.0 시작 (JAVA_OPTS=$JAVA_OPTS)"

while true; do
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
