# ☕ Bot UI Java 10.0 — 디스코드 뮤직·유틸리티 봇 (JDA 6 + Lavaplayer + DAVE)

> **`𝓑𝓸𝓽 𝓤𝓘 *𝟏𝟎.𝟎*`**
> Termux(안드로이드 폰)에서 도는 **Java 17** 기반 디스코드 노래봇입니다.
> 기존 Python 판(`seoungbeenyu13/discord-music-bot-termux`)의 기능을 **전부** 옮기고,
> 오디오 엔진만 **Lavaplayer 2.2.7 + `dev.lavalink.youtube:v2` 1.18.2** 로 바꿔
> 더 빠르고 안정적인 유튜브 재생을 시험해 볼 수 있게 만든 신규 프로젝트입니다.
>
> **버전 규칙**: 기존 Python 판 **Bot UI 9.4** 에서 번호가 이어지며, 대형 자바 전환 업그레이드에 맞춰 **10.0** 으로 시작합니다.

---

## 1. 주요 라이브러리 (Maven Central / Lavalink Maven 검증 완료)

| 항목 | 좌표 | 버전 |
| --- | --- | --- |
| Discord API | `net.dv8tion:JDA` | **6.8.0** |
| DAVE(음성 E2EE) JDA 어댑터 | `moe.kyokobot.libdave:adapter-jda` | **0.2.1** |
| DAVE JNI 구현 | `moe.kyokobot.libdave:impl-jni` | **0.2.1** |
| DAVE 네이티브 (Termux bionic aarch64) | `moe.kyokobot.libdave:natives-linux-bionic-aarch64` | **0.2.1** |
| DAVE 네이티브 (리눅스 glibc aarch64 / x86-64) | `…:natives-linux-aarch64` / `…:natives-linux-x86-64` | **0.2.1** |
| 오디오 엔진 | `dev.arbjerg:lavaplayer` | **2.2.7** |
| YouTube 소스 | `dev.lavalink.youtube:v2` | **1.18.2** |
| SoundCloud 소스 | `lavaplayer` 내장 `SoundCloudAudioSourceManager` | **2.2.7** |
| JSON | `com.google.code.gson:gson` | **2.15.0** |
| HTML 파서 | `org.jsoup:jsoup` | **1.24.1** |
| 로깅 | `org.slf4j:slf4j-simple` | **2.0.20** |
| Rhino 취약점 패치 | `org.mozilla:rhino` | **1.7.15.1** |

- Java 호환: **Java 17** (`options.release = 17`)
- Gradle: **8.3 이상 · Gradle 9 모두 지원** (`com.gradleup.shadow` 8.3.11, Groovy DSL)
- Lavalink Maven 저장소: `https://maven.lavalink.dev/releases`
- YouTube 재생은 `YoutubeAudioSourceManager` 를 `TvHtml5SimplyWithThumbnail · MWebWithThumbnail · WebWithThumbnail · AndroidVrWithThumbnail · AndroidMusicWithThumbnail · WebEmbeddedWithThumbnail · IosWithThumbnail · AndroidWithThumbnail · MusicWithThumbnail` 클라이언트로 구성해
  썸네일·검색·플레이리스트를 지원합니다. (검색은 `ytsearch:` 접두사 → 첫 결과곡 재생 · 클라이언트는 왼쪽부터 순서대로 시도)
  `YOUTUBE_OAUTH=true` 를 켜면 OAuth2 전용 `Tv`(`TVHTML5`) 클라이언트가 맨 뒤에 추가됩니다.
  참고: `AndroidWithThumbnail`(`ANDROID`)은 youtube-source 1.18.2 자체가 시작 시 `ANDROID is broken with no known fix...` WARN 로그를 찍습니다. 그래서 목록 맨 뒤에 두었습니다.
- SoundCloud 소스(`SoundCloudAudioSourceManager.createDefault()`)가 함께 등록되어 있어 `https://soundcloud.com/...` URL을 바로 재생할 수 있습니다.
  검색어로 `?재생` 했을 때 유튜브가 로그인 확인(`AllClientsFailedException`) 등으로 실패하면 `scsearch:` 로 사운드클라우드에서 자동으로 대신 찾습니다.
- **sig 해독(원격 cipher 서버 기본 사용)**: youtube-source 1.18.2 의 로컬 추출기(`LocalSignatureCipherManager`)는 최신 유튜브 플레이어 스크립트(`/s/player/e03ac44d/player_embed_tcl.vflset/ko_KR/base.js` 등)에서 `Must find sig function from script` 로 실패합니다. (1.18.2 가 최신 릴리스이고, 이후 스냅샷에도 로컬 추출기 수정은 없이 업스트림이 원격 cipher 서버를 권장)
  그래서 `YoutubeSourceOptions.setRemoteCipher(url, password, userAgent)` 로 원격 [yt-cipher](https://github.com/kikkia/yt-cipher) 서버에 해독을 맡깁니다. 기본값은 공개 인스턴스 **`https://cipher.kikkia.dev/`** (`YOUTUBE_REMOTE_CIPHER_URL` 로 변경, `off` 로 끄기).
- **Opus 패스스루 (Android/Termux 에서 `libconnector.so` 없이 재생)**: Lavaplayer 2.2.7 의 네이티브 `libconnector.so`(AAC/MP3/Opus 디코더·인코더)는 Linux glibc 빌드뿐이라 안드로이드 bionic(Termux)에서 불러올 수 없습니다. 그래서 이 봇은 출력 포맷을 `StandardAudioDataFormats.DISCORD_OPUS` 로 두고 JDA 핸들러의 `isOpus()` 를 `true` 로 해서, **YouTube 가 주는 WebM/Opus(itag 251/250/249, 48kHz·스테레오) 프레임을 변환 없이 그대로 Discord 로 전달**합니다.
  `OpusPreferredClient` 로 모든 youtube-source 클라이언트를 감싸 포맷 선택 때 WebM/Opus 2채널만 후보로 남기므로, youtube-source 가 AAC(itag 140)를 골라 `MpegAudioTrack` → `AacDecoderLibrary` → `libconnector.so` 오류로 죽는 일이 없습니다.
  입력(Opus 48kHz·스테레오·960샘플)과 출력이 같고 볼륨이 100 이면 Lavaplayer 가 디코더/인코더를 아예 만들지 않습니다. 그래서 **볼륨 조절은 100% 로 고정**되며 `?볼륨`·플레이어 볼륨 버튼은 안내만 합니다(볼륨을 바꾸면 Lavaplayer 가 OpusDecoder/OpusEncoder → `libconnector.so` 를 부르기 때문). 음량은 디스코드/기기 볼륨으로 조절해 주세요.
  참고: SoundCloud·HTTP·로컬 파일 소스는 여전히 `libconnector.so`(디코더)가 필요해 Android(Termux) 에서는 재생되지 않습니다. (공식적으로 배포되는 Android bionic 용 Lavaplayer 네이티브는 없습니다 — `dev.arbjerg:lavaplayer-natives` 2.2.7 도 glibc/musl·Windows·macOS 만 제공)
- 재생 중 오류가 나도 디스코드에는 짧은 한 줄 안내만 보냅니다(2,000자 제한 방지). 자세한 오류 스택은 Termux 로그에서 확인할 수 있습니다.

---

## 2. Termux 설치 (Galaxy S22+ / 8GB RAM 기준)

```bash
# 1) 저장소 받기 (없으면)
pkg install -y git
git clone https://github.com/seoungbeenyu13/discord-music-bot-java.git
cd discord-music-bot-java

# 2) 한 번에 설치 (openjdk-17 · gradle · git · libopus 설치 + gradle build)
chmod +x setup_termux.sh run_termux.sh
./setup_termux.sh

# 3) 봇 토큰 넣기
nano .env      # DISCORD_TOKEN= 뒤에 봇 토큰 붙여넣기 (Ctrl+O, Enter, Ctrl+X)

# 4) 배터리 최적화 방지 + 실행
termux-wake-lock
./run_termux.sh
```

- `setup_termux.sh` 는 `.env` 가 없으면 `.env.example` 을 복사해 만들고,
  `gradle build -x test --no-daemon` 으로 `build/libs/discord-music-bot-java-10.0-all.jar` (fat jar) 를 만듭니다.
- `run_termux.sh`·`setup_termux.sh` 는 jar 파일명을 하드코딩하지 않고 `VERSION` 파일의 버전에 맞는
  `build/libs/discord-music-bot-java-<버전>-all.jar` 를 먼저 찾은 뒤, 없으면 가장 최근 `*-all.jar` 를 사용합니다.
  나중에 버전을 올려도 스크립트를 고칠 필요가 없습니다.
- `run_termux.sh` 는 `java -Xms256m -Xmx768m -jar ...` 로 실행하며,
  **`?업데이트` 가 성공해 종료 코드 0 으로 끝나면 자동으로 다시 빌드 → 재시작**합니다.
  (Ctrl+C 또는 비정상 종료 코드에서는 루프를 멈춥니다)
- Galaxy S22+ (8GB RAM) 기준 **`-Xms256m -Xmx768m`** 로 맞춰 두었습니다. (`JAVA_OPTS` 환경변수로 덮어쓸 수 있음)

### 디스코드 개발자 포털 설정
- **Message Content Intent** 를 켜야 합니다. (Bot → Privileged Gateway Intents → Message Content Intent)
- 봇 초대 권한: 메시지 보내기 · 링크 임베드 · 메시지 기록 보기 · 연결 · 말하기 · 음성 감지

### libopus (음성 연결에 필요)
JDA 는 PCM 오디오를 Opus 로 인코딩할 때 `libopus` 가 필요합니다.
이 프로젝트는 시작 시 **Termux 의 `$PREFIX/lib/libopus.so` 를 먼저 불러** JDA 에 연결합니다.
`setup_termux.sh` 가 `pkg install -y libopus` 를 함께 설치하므로 보통은 그대로 동작하며,
경로가 다르면 `.env` 에 `OPUS_LIB_PATH=/경로/libopus.so` 를 지정하면 됩니다.

### DAVE (음성 종단간 암호화 · close code `4017` 해결)
2026-03-01 이후 디스코드는 음성 채널 연결에 **DAVE(종단간 암호화)** 를 강제하며, DAVE 구현이 없는 클라이언트는
음성 연결이 **close code `4017`** 로 거부되어 연결/끊김 루프가 반복됩니다.
JDA 는 **6.3.0** 부터 `AudioModuleConfig().withDaveSessionFactory(...)` 로 DAVE 구현을 넘겨줘야 합니다(기본값은 passthrough).

- 이 프로젝트는 **`libdave-jvm` 0.2.1**(KyokoBot/libdave-jvm, JNI 기반 · Java 8+)을 씁니다.
  `impl-jni` + `adapter-jda` + 네이티브 3종(`natives-linux-bionic-aarch64` = Termux, `natives-linux-aarch64` = glibc arm64, `natives-linux-x86-64` = PC)을 shadowJar 에 함께 담습니다.
- **Termux(안드로이드 bionic)에서 추가 설치 없이 그대로 동작합니다.** (proot-distro 불필요)
  `Main` 이 Termux 를 감지하면 `-Dlava.native.dave-jvm.system=linux-bionic-aarch64` 를 자동으로 지정해 bionic `.so` 를 고르게 하며,
  시작 로그에 `[dave] libdave-jvm 준비 완료 (DAVE 프로토콜 최대 v1)` 가 보이면 정상입니다.
- 참고로 JDA 공식 문서가 안내하는 **JDAVE(`club.minnced:jdave`)는 Termux 에서 못 씁니다** — jdave-api 가 **Java 25** 바이트코드이고
  네이티브는 glibc 리눅스 aarch64/x86-64 · Windows · macOS 만 있어서, 안드로이드 bionic 에서는 `GLIBC_2.38`/`GLIBCXX_3.4.32` 심볼이 없어 로드가 실패합니다.
  (jdave 를 쓰려면 proot-distro Ubuntu 안에서 Java 25 로 돌려야 합니다.)

---

## 3. 메모리 사용량

| | JVM 메모리 설정 | 실제 사용(대략) |
| --- | --- | --- |
| **Java (이 봇)** | `-Xms256m -Xmx768m` | 300 ~ 700MB (곡 재생 시 400MB 안팎) |
| Python 백업(`discord-music-bot-termux`) | — | 80 ~ 200MB + 외부 `yt-dlp`/`ffmpeg` 프로세스 |

Java 판은 Python 판보다 RAM 을 더 씁니다. 8GB RAM 기기(S22+) 기준으로는 여유가 충분한 수준이며,
메모리를 아끼고 싶다면 `JAVA_OPTS="-Xms128m -Xmx384m" ./run_termux.sh` 처럼 줄여 실행해 볼 수 있습니다.
문제가 생기면 언제든 Python 판 저장소(`seoungbeenyu13/discord-music-bot-termux`)를 그대로 쓸 수 있습니다.

---

## 4. 명령어 (접두사 기본 `?`, `.env` 의 `BOT_PREFIX` 로 변경 가능)

### 🎵 음악
| 명령어 | 별칭 | 설명 |
| --- | --- | --- |
| `?재생 <검색어 또는 URL>` | `p`, `play`, `플레이` | 노래를 대기열에 추가하고 재생 (검색 중 🔎 반응) |
| `?스킵` | `s`, `skip`, `next`, `다음곡` | 현재 곡 건너뛰기 |
| `?일시정지` / `?재개` | `pause` / `resume` | 일시정지 / 다시 재생 |
| `?정지` | `stop`, `멈춰` | 재생 멈추고 대기열 비우기 |
| `?대기열` | `q`, `queue`, `목록` | 대기열 보기 (임베드) |
| `?현재곡` | `np`, `nowplaying` | 지금 재생 중인 곡 + 버튼(⏯️ ⏭️ 🔁 ⏹️ 🔉 🔊) |
| `?반복 [꺼짐\|한곡\|전체]` | `loop`, `repeat` | 반복 모드 (빼면 순환) |
| `?볼륨 [0~100]` | `vol`, `v`, `volume` | 볼륨 조절 (Android Opus 패스스루에서는 100% 고정 · 안내만 표시) |
| `?셔플` | `shuffle`, `섞기` | 대기열 순서 섞기 |
| `?나가기` | `leave`, `disconnect` | 음성 채널에서 나가기 (대기열 정리) |

### 🎮 기능
| 명령어 | 별칭 | 설명 |
| --- | --- | --- |
| `?전적 <닉네임#태그>` | `lol`, `롤`, `opgg` | OP.GG 롤 전적 (태그 생략 시 KR1 · 챔피언 한국어 이름 · `**KDA Perfect**` · 모드 한국어) |
| `?끝말잇기` | `끝말`, `wordchain` | 5초 모집 → `?참가` 로 참여, 두음법칙 · 8초 턴 타이머 · 기회 3번 · 내장 사전 + 위키백과 확인 |
| `?끝말잇기 봇` | | 1:1 봇 대전 |
| `?끝말잇기 상태 / 종료 / 참여 / 나가기` | | 상태 보기 · 종료 · 참가 · 나가기 |
| `?검색 <검색어>` | `위키`, `사전`, `wiki` | 위키백과 요약 + DuckDuckGo 웹 검색 4문장 요약 + 썸네일 + 나무위키·구글 링크 |
| `?<검색어>` | | 명령어가 아닌 단축 입력도 위키(없으면 웹 검색)로 검색 (`?ㅋㅋ`, URL, 숫자는 무시) |
| `?단축어 ...` | `shortcut`, `단축` | `?단축어 설정 N 엔믹스 노래` → `?N` 으로 바로 재생, 목록·삭제·관리자 전체/대상 지정(DM) |
| `?급식` | `점심`, `메뉴` | 강원중학교 오늘의 급식 (알레르기 번호 제거 · 좋아할 메뉴 `★ **메뉴**` 강조) |
| `?시간표 [내일]` | `수업` | 오늘/내일 시간표 (kschoolinfo → NEIS 대체) |
| `?브리핑` | `아침브리핑`, `날씨` | 춘천 날씨·미세먼지·급식·시간표·주요 뉴스 |
| `?브리핑설정 [6시 \| 6시 30분 \| 07:20 \| 해제]` | `브리핑채널` | 이 채널에 매일 자동 브리핑 (.briefing_config.json 저장, 30초마다 체크) |
| `?최근업데이트` | `패치노트`, `업데이트내용`, `?최근 업데이트 내용` | 최근 커밋 3개 (`- 제목` + 들여쓴 `사유: ...`) |
| `?업데이트` | `업뎃`, `update` | **봇 주인 전용** — `git fetch --progress`(진행률 바) → `merge --ff-only` → 재시작 |
| `?상태` | `핑`, `ping`, `status` | 핑 · 업타임 · 이전 꺼짐 시간 · 음성 연결 · RAM · 저장공간 · 배터리 · 환경 |
| `?버전` | `version`, `ver` | `𝓑𝓸𝓽 𝓤𝓘 *𝟏𝟎.𝟎*` |
| `?도움말 [음악\|기능]` | `help`, `h`, `명령어` | **음악 / 기능 탭 버튼**이 달린 도움말 임베드 |

---

## 5. `.env` 설정

| 키 | 기본값 | 설명 |
| --- | --- | --- |
| `DISCORD_TOKEN` | (필수) | 봇 토큰 |
| `BOT_PREFIX` | `?` | 명령 접두사 (Termux 의 `PREFIX` 환경변수와 별개) |
| `BOT_OWNER_ID` | (비움) | `?업데이트`·단축어 전체 관리 권한을 줄 사용자 ID (비우면 앱 소유자) |
| `WELCOME_CHANNEL_ID` | (비움) | 시작 환영 메시지 채널 (비우면 마지막 업데이트 채널 → 브리핑 채널) |
| `BRIEFING_CHANNEL_ID` | (비움) | 아침 브리핑 기본 채널 |
| `BRIEFING_HOUR` / `BRIEFING_MINUTE` | `7` / `0` | 기본 브리핑 시각 (KST) |
| `WEATHER_CITY_NAME` | `춘천` | 날씨 제목 |
| `NEIS_OFFICE_CODE` / `NEIS_SCHOOL_CODE` | `K10` / `7812108` | 급식·시간표 학교 코드 |
| `SCHOOL_NAME` | `강원중학교` | 급식/브리핑 제목 |
| `SCHOOL_GRADE` / `SCHOOL_CLASS` | `1` / `2` | 시간표 학년/반 |
| `NEIS_API_KEY` | (비움) | NEIS 시간표 대체 API 키 (선택) |
| `LOG_LEVEL` | `INFO` | 로그 레벨 |
| `OPUS_LIB_PATH` | 자동 탐색 | libopus 경로 직접 지정 (선택) |
| `YOUTUBE_OAUTH` | `false` | `true` 면 YouTube OAuth2(`TVHTML5`) 클라이언트를 추가. 유튜브가 `sign in to confirm you're not a bot` 등으로 막을 때만 켬 |
| `YOUTUBE_OAUTH_REFRESH_TOKEN` | (비움) | OAuth2 리프레시 토큰. 비우면 첫 실행 때 기기 인증(로그에 뜨는 주소·코드)을 하고, 발급된 토큰을 여기에 저장하면 다음부터 자동 인증 |
| `YOUTUBE_REMOTE_CIPHER_URL` | `https://cipher.kikkia.dev/` | sig 해독을 맡길 원격 yt-cipher 서버 주소. 비우면 공개 인스턴스 사용, `off` 면 원격 서버 없이 로컬 sig 해독 |
| `YOUTUBE_REMOTE_CIPHER_PASSWORD` | (비움) | 원격 cipher 서버의 `API_TOKEN` (직접 호스팅 서버에 토큰을 걸었을 때만. 공개 서버는 불필요) |

### YouTube OAuth2 사용법 (선택 · 기본 꺼짐)
1. `.env` 에 `YOUTUBE_OAUTH=true` 추가 (반드시 **부계정/버너 계정**으로 인증 — 라이브러리도 경고합니다).
2. 봇을 켜면 Termux 로그에 `[youtube] ...` 안내와 함께 `OAUTH INTEGRATION: ... go to <주소> and enter code <코드>` 가 뜹니다.
3. 그 주소에서 코드를 입력해 인증합니다. 끝나면 로그에 `OAUTH INTEGRATION: Token retrieved successfully ... (<리프레시 토큰>)` 와 `[youtube] ✅ ...` 안내가 나옵니다.
4. 괄호 안 토큰을 `.env` 의 `YOUTUBE_OAUTH_REFRESH_TOKEN=` 에 붙여넣고 다시 시작하면 기기 인증 없이 `useOauth2(token, false)` 로 동작합니다.
   (토큰이 없거나 만료되면 `[youtube] ⚠️ OAuth2 설정에 실패...` 를 남기고 OAuth 없이 계속 진행합니다. 기본값 `false` 라 설정하지 않으면 아무 것도 바뀌지 않습니다.)

### YouTube sig 해독 (원격 cipher 서버 · 기본 켜짐)
- OAuth2(`TVHTML5`) 로그인까지 끝났는데도 `Client [TVHTML5] failed: Must find sig function from script: /s/player/e03ac44d/player_embed_tcl.vflset/ko_KR/base.js` 가 나면, youtube-source 1.18.2 의 로컬 sig 추출기가 최신 플레이어 스크립트를 파싱하지 못하는 문제입니다.
  이 봇은 `build.gradle` 의 `dev.lavalink.youtube:v2:1.18.2` 를 그대로 두고, `YoutubeSourceOptions.setRemoteCipher(...)` 로 원격 yt-cipher 서버에서 sig 를 해독합니다.
- 기본값은 공개 인스턴스 **`https://cipher.kikkia.dev/`** (비밀번호 없음). `YOUTUBE_REMOTE_CIPHER_URL` 로 다른 서버를 지정하거나 `off` 로 끌 수 있습니다.
- 봇을 켤 때 Termux 로그에 `[youtube] 원격 cipher 서버로 sig 를 해독합니다: https://cipher.kikkia.dev/` 가 보이면 적용된 것입니다.

런타임 파일: `.bot_status.json` (생존/종료 시각·업데이트 채널) · `.briefing_config.json` (브리핑 설정) · `.shortcuts.json` (단축어) — 모두 `.gitignore` 에 포함됩니다.

---

## 6. 프로젝트 구조

```
src/main/java/com/remindbot/
├── Main.java                 # .env 로드 · libopus 연결 · DAVE(libdave-jvm) 설정 · JDA 부팅
├── BotConfig.java            # 설정·Bot UI 10.0 브랜드/환영 문구
├── BotListener.java          # ?명령어 라우팅 · 임베드 · 버튼 상호작용
├── util/  Env · Http · Json · Format · Hangul
├── music/ MusicService · GuildMusicManager · TrackScheduler · AudioPlayerSendHandler · RepeatMode
├── game/  WordChainManager · WordChainGame · WordChainWords (674 단어)
├── opgg/  LolStatsService · SummonerProfile · ChampionNames (챔피언 176개 한국어 매핑)
├── search/ WikiService · WebSearchService (DuckDuckGo + 4문장 요약)
├── school/ MealService · TimetableService
├── briefing/ BriefingService · BriefingConfig
├── shortcut/ ShortcutService
├── status/ StatusService
├── update/ UpdateService
└── help/ HelpService
```

---

## 7. 빌드·실행 명령 (참고)

```bash
gradle build -x test --no-daemon          # 컴파일 + shadowJar
java -Xms256m -Xmx768m -jar build/libs/discord-music-bot-java-10.0-all.jar
./run_termux.sh                           # 자동 재시작 래퍼
```

> 💡 **검증 메모**: 프로젝트를 만든 샌드박스에는 `java`/`gradle` 이 원래 설치되어 있지 않았지만,
> Temurin JDK 17 과 Gradle 8.14.3 / 9.9.4 를 내려받아 `gradle build -x test` 가 실제로 성공하는 것과
> 위키·웹 검색·급식·시간표·브리핑·OP.GG·YouTube 검색(`ytsearch:`)이 동작하는 것을 확인했습니다.
> JDA 6.8.0 + libdave-jvm 0.2.1 로 올린 뒤에는 리눅스 x86-64 에서 libdave-jvm 네이티브 로드·DAVE 세션 생성·암호화 왕복(passthrough)까지
> 스모크 테스트로 확인했고, `natives-linux-bionic-aarch64/libdave-jvm.so` 는 안드로이드 NDK 로 빌드된 ELF(aarch64, bionic libc/libm/libdl 의존)임을 직접 검사했습니다.
> 안드로이드(Termux)에서의 실제 음성 연결·재생과 libopus 연결은 폰에서 `./setup_termux.sh` 후 직접 확인해 주세요.
