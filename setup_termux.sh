#!/usr/bin/env bash
# ☕ Bot UI Java 10.0 (JDA 6 + Lavaplayer + libdave-jvm) Termux 설치 스크립트
#
# 사용법 (Termux 안에서):
#   chmod +x setup_termux.sh
#   ./setup_termux.sh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

IS_TERMUX=0
if [ -d "/data/data/com.termux/files/usr" ]; then
  IS_TERMUX=1
fi

VERSION="$(cat VERSION 2>/dev/null | tr -d '[:space:]' || true)"
echo "☕ Bot UI Java ${VERSION:-10.0} (JDA 6 + Lavaplayer + libdave-jvm) Termux 설치를 시작합니다..."
echo "📂 설치 위치: $SCRIPT_DIR"

if [ "$IS_TERMUX" -eq 1 ]; then
  echo ""
  echo "📦 [1/4] 패키지 목록 업데이트..."
  pkg update -y

  echo "📦 [2/4] 필수 패키지 설치 중... (openjdk-17 · gradle · git · libopus)"
  if ! pkg install -y openjdk-17 gradle git libopus; then
    echo "⚠️ openjdk-17 설치에 실패해 openjdk-21 로 다시 시도합니다..."
    pkg install -y openjdk-21 gradle git libopus || {
      echo "❌ 패키지 설치에 실패했습니다. 인터넷 연결과 위 로그를 확인해 주세요."
      exit 1
    }
  fi
else
  echo ""
  echo "ℹ️ Termux가 아닌 환경으로 보여 pkg 설치는 건너뜁니다."
  if ! command -v java >/dev/null 2>&1; then
    echo "❌ java 를 찾을 수 없어요. Java 17 이상을 먼저 설치해 주세요."
    exit 1
  fi
fi

echo ""
echo "📝 [3/4] .env 파일 확인..."
if [ ! -f ".env" ]; then
  cp .env.example .env
  echo "   ✅ .env 파일을 새로 만들었습니다."
  echo "   ⚠️  DISCORD_TOKEN= 뒤에 봇 토큰을 붙여넣어 주세요. (nano .env → Ctrl+O, Enter, Ctrl+X)"
else
  if grep -q '^DISCORD_TOKEN=여기에' .env || ! grep -q '^DISCORD_TOKEN=.' .env; then
    echo "   ⚠️  .env 의 DISCORD_TOKEN 이 비어 있거나 예시 값이에요! nano .env 로 채워 주세요."
  else
    echo "   ✅ 기존 .env 파일을 그대로 둡니다."
  fi
fi

echo ""
echo "🔨 [4/4] Gradle 빌드 (gradle build -x test --no-daemon)..."
export GRADLE_OPTS="${GRADLE_OPTS:--Xmx768m}"
if ! gradle build -x test --no-daemon --console=plain; then
  echo "❌ Gradle 빌드에 실패했어요. 위 로그를 확인해 주세요."
  exit 1
fi
JAR=""
if [ -n "$VERSION" ] && [ -f "build/libs/discord-music-bot-java-${VERSION}-all.jar" ]; then
  JAR="build/libs/discord-music-bot-java-${VERSION}-all.jar"
else
  JAR="$(ls -1t build/libs/discord-music-bot-java-*-all.jar 2>/dev/null | head -n 1 || true)"
fi
if [ -z "$JAR" ]; then
  echo "❌ 빌드는 됐지만 build/libs/discord-music-bot-java-*-all.jar 파일을 찾지 못했어요."
  exit 1
fi
echo "✅ 빌드 완료: $JAR"

echo ""
echo "🔒 termux-wake-lock (백그라운드 종료 방지) 설정..."
if [ "$IS_TERMUX" -eq 1 ] && command -v termux-wake-lock >/dev/null 2>&1; then
  termux-wake-lock || true
  echo "   ✅ termux-wake-lock 을 켰습니다. (화면을 꺼도 봇이 계속 실행돼요)"
else
  echo "   💡 Termux에서는 실행 전에 'termux-wake-lock' 명령을 한 번 실행해 주세요."
fi

echo ""
echo "✅ 설치 완료! 이제 아래 순서로 실행하세요."
echo ""
echo "  1) nano .env          → DISCORD_TOKEN= 뒤에 봇 토큰을 붙여넣고 저장"
echo "  2) termux-wake-lock"
echo "  3) ./run_termux.sh"
echo ""
echo "💡 JVM 메모리는 기본 -Xms256m -Xmx768m (Galaxy S22+ / 8GB RAM 기준) 입니다."
