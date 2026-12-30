# genshin-checkin

원신 호요랩 출석체크를 대신 해 주는 안드로이드 앱.

## 어떻게 동작하나

1. **로그인 (한 번만)** — 앱 안의 WebView로 호요랩 출첵 페이지를 연다. 아이디·비밀번호 입력과 캡차는 사람이 한다.
   로그인 쿠키(`ltoken_v2`, `ltuid_v2`)가 생기면 앱이 자동으로 꺼내 저장하고 창을 닫는다. 개발자도구로 쿠키를 복사할 필요가 없다.
2. **자동 출첵** — 호요랩 서버의 날짜가 바뀌는 순간(UTC+8 자정 = 한국 시간 새벽 1시) 직후에 출석한다.
   - 폰 시계는 틀릴 수 있어서 쓰지 않는다. 호요랩 응답의 `Date` 헤더로 서버 시각과의 차이를 기억하고,
     출석 날짜는 info 응답의 `today`를 우선한다. 알람은 폰 시계와 무관한 부팅 후 경과 시간 기준으로 건다.
   - 0시 정각 몰림을 피해 1~5분 사이로 흩뜨린다. '알람 및 리마인더'를 허용하면 정확한 시각에, 아니면 몇 분 늦게 울린다.
   - 출석 응답에 캡차 판정이 오면 응답의 challenge로 한 번 더 시도한다.
   - 성공 응답 뒤에는 다시 조회해 실제로 반영됐는지 확인한다. 반영되지 않았으면 알린다.
   - 안전장치로 WorkManager가 6시간마다 확인한다. 재부팅·앱 업데이트 뒤에는 알람을 다시 건다.
3. **막히면 알림**
   - 로그인이 풀림 → 알림을 누르면 로그인 화면이 열린다.
   - 호요랩이 출첵에 캡차를 걸음 → 알림을 누르면 출첵 페이지가 열린다. 직접 눌러서 출첵한다.
4. **보충 출석** — 오늘 출석을 확인한 직후 하루 한 번, 놓친 날을 채울 수 있는지 본다.
   가능하면 알림을 보내고, 알림을 누르면 앱이 바로 보충한다. 보충권이 모자라면 출석 페이지의 링크 방문 임무를
   완료 처리해 보충권을 받은 뒤 보충한다. 앱 설정의 "보충 출석 알림"으로 끌 수 있다.
5. **리딤 코드 자동 입력** — 출석 뒤 하루 한 번, 새 코드를 찾아 고른 캐릭터로 입력한다.
   - 출석 보상은 계정의 모든 서버 캐릭터에게 가지만, 리딤 보상은 한 서버의 UID 하나로만 간다. 그래서 받을 캐릭터를 고른다(캐릭터가 하나면 자동).
   - 코드 출처
     1. 원신 Fandom 위키 [Promotional_Code](https://genshin-impact.fandom.com/wiki/Promotional_Code) 문서(주 출처). 지금 유효한 코드만 서버·만료일·묶음과 함께 정리돼 있어, 내 서버에서 못 쓰거나 만료된 코드는 시도하지 않는다. 하나만 쓸 수 있는 묶음 코드는 하나를 받으면 나머지를 건너뛴다.
     2. 호요랩 원신 홈의 공식 코드 목록(방송 코드 등, 있을 때만).
     3. 최근 90일 커뮤니티 글(최대 20개)의 `gift?code=` 링크. 위키에 아직 안 올라온 새 코드용이며, 이미 읽은 글은 다시 열지 않는다.
   - 위키 요청에는 호요랩 로그인 정보를 보내지 않는다.
   - 한 번 입력해 본 코드는 다시 입력하지 않는다. 코드 사이에는 6초씩 쉰다. 받으면 알린다.

비밀번호는 앱이 저장하지 않는다. 쿠키만 앱 전용 저장소에 Android Keystore 키(AES-256-GCM)로 암호화해 두고(`CookieVault.kt`, 예전 평문 쿠키는 처음 읽을 때 암호화), 백업·기기 이전 대상에서도 뺐다.

## 보상 내역

설정의 "보상 내역"에서 고른 계정이 받은 보상을 본다.
- 출석·보충 보상: 호요랩 출석 페이지의 보상 기록과 같은 API(`/event/sol/award`). 달별로 묶고 20개씩 더 본다.
- 리딤 코드: 호요랩에 조회 기능이 없어 이 앱이 받은 코드와 시각을 기록해 보여 준다.
- 알림함처럼 확인 상태가 있다. '모두 확인'을 누른 뒤 받은 보상은 배경을 칠하고 '새로'를 붙인다. 메인 화면의 '보상 내역' 줄에도 새 보상 수가 보인다(첫 페이지만, 계정마다 10분에 한 번 센다).
- 처음 열 때는 그때까지의 내역을 확인한 것으로 치고 시작한다.

## 여러 계정

- 화면 위 계정 칩의 "+ 계정 추가"로 계정을 더할 수 있다. 칩을 누르면 그 계정의 출석 카드와 설정이 보인다(★ = 오늘 출석 완료).
- 로그인 정보·출석 기록·보충·리딤 캐릭터와 입력 기록·알림은 계정마다 따로, 보충 알림·리딤 자동 입력 스위치와 출석 예약은 공통이다.
- 새벽 1시 직후 알람 한 번에 모든 계정을 차례로(3초 간격) 출석한다. 계정이 4개 이상이면 알람 처리 시간 제한 때문에 작업 예약으로 넘겨 돌린다.
- 알림 제목에는 계정이 여럿일 때 닉네임이 붙고, 알림을 누르면 그 계정 화면이 열린다.
- WebView의 쿠키 저장소는 하나라서 계정 추가·출석 페이지 열기 때마다 비우고, 출석 페이지는 고른 계정의 쿠키를 넣어 연다.
- 계정 하나만 쓰던 이전 버전의 기록은 업데이트 후 첫 번째 계정으로 자동으로 옮겨진다.

## 빌드

```sh
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew test assembleDebug     # 디버그
./gradlew recordPaparazziDebug   # 화면 스냅숏 갱신 (app/src/test/snapshots)
./gradlew assembleRelease        # 서명된 릴리스 APK (아래 서명 키 필요). 약 90KB
./gradlew bundleRelease          # 플레이 스토어용 AAB
# app/build/outputs/apk/release/app-release.apk
```

## 플레이 스토어

개발자 이름 Sumi Lab, 패키지 `kr.sumi.checkin`. 등록 자료(설명, 이미지, 개인정보처리방침과 웹 페이지, 데이터 보안 답변, 올리는 순서)는 [store/](store/README.md)에 있다.
GitHub 릴리스에는 APK와 함께 플레이 스토어용 `genshin-checkin.aab`도 올라간다.

## 서명 키

업데이트 설치가 되려면 항상 같은 키로 서명해야 한다. 키 파일(`*.jks`)과 비밀번호는 **저장소에 올리지 않는다.**

- 로컬: 프로젝트 루트에 `keystore.properties`를 둔다(gitignore됨).
  ```properties
  storeFile=/절대/경로/genshin-checkin-release.jks
  storePassword=...
  keyAlias=genshin-checkin
  keyPassword=...
  ```
- GitHub Actions: 저장소 Settings → Secrets and variables → Actions에 아래 4개를 등록한다.

  | 시크릿 | 값 |
  |---|---|
  | `KEYSTORE_BASE64` | `base64 -w0 genshin-checkin-release.jks` 출력 |
  | `KEYSTORE_PASSWORD` | 키스토어 비밀번호 |
  | `KEY_ALIAS` | `genshin-checkin` |
  | `KEY_PASSWORD` | 키 비밀번호 |
  | `UPLOAD_KEYSTORE_BASE64`, `UPLOAD_KEYSTORE_PASSWORD`, `UPLOAD_KEY_ALIAS`, `UPLOAD_KEY_PASSWORD` | Play 업로드 키(gapglint 공용 업로드 키) |

  APK는 위 앱 서명 키로, 플레이 스토어용 AAB는 업로드 키로 서명한다. 앱 서명 키는 이 저장소에만 둔다(다른 저장소로 복사하지 않는다).

  main에 푸시하면 Actions 아티팩트로 APK가 올라간다. 릴리스는 `v0.1.0` 같은 태그를 푸시하거나, Actions → Build APK → Run workflow에서 release 칸에 태그 이름을 넣으면 Releases에 APK가 올라간다.

인증서 SHA-256: `f4b459c21d197b5d4d94d312dc7e8b5cff2e62c268175d38e8c6b88e41a63447`

## 가볍게 만든 방법

외부 라이브러리 없이 안드로이드 기본 API만 쓴다(Kotlin 표준 라이브러리만 포함). 릴리스 APK는 약 90KB.
- 예약 작업: WorkManager 대신 JobScheduler(`Jobs.kt`). 네트워크 조건·재시도·재부팅 후 유지는 그대로.
- 화면: Material/AppCompat 대신 기본 위젯. Material 3와 같은 모양의 스위치·칩·버튼·대화상자를 직접 그린다(`Widgets.kt`, `AppDialog.kt`). 바꾸기 전후 화면을 화소 단위로 비교해 같게 맞췄다.
- 숫자 글꼴은 숫자 0~9만 남겼다(43KB → 3KB).
- 릴리스는 R8로 코드·리소스를 줄이고, 한국어 외 리소스를 뺀다.

## 구조

| 파일 | 역할 |
|---|---|
| `CheckInClient.kt` | 출첵 API 호출(info → sign → 보상 이름)과 응답 해석 |
| `CheckIn.kt` | 실행·결과 저장·알림을 묶고, 예약(알람 + 6시간 주기) |
| `ServerClock.kt` | 호요랩 서버 시각, 출석 날짜, 다음 자정 계산 |
| `DailyAlarm.kt` | 서버 기준 자정 직후 알람, 재부팅 뒤 다시 걸기 |
| `Redeem.kt` | 리딤 코드: 캐릭터 목록, 코드 찾기(공식·커뮤니티), 입력 |
| `RewardHistory.kt` | 보상 내역 읽기와 확인 상태(새 보상 계산, 모두 확인) |
| `RewardHistoryActivity.kt` | 보상 내역 화면(출석·보충 보상 기록, 리딤 코드 기록) |
| `Jobs.kt` | 예약 작업(6시간 확인, 재시도, 리딤) — JobScheduler |
| `Widgets.kt`, `AppDialog.kt` | Material 3 모양의 스위치·칩·버튼·대화상자(라이브러리 없이) |
| `MakeUp.kt` | 보충 출석: 가능 여부 확인, 임무로 보충권 받기, 보충 |
| `LoginActivity.kt` | WebView 로그인·쿠키 추출, 직접 출첵 페이지 |
| `MainActivity.kt` | 화면 동작(출첵, 보충, 설정, 로그아웃) |
| `MainScreen.kt` | 메인 화면을 상태(`MainUiState`)대로 그림. 스냅숏 테스트도 이걸 쓴다 |
| `Notifier.kt` | 결과 알림(같은 날 같은 알림은 한 번만) |
| `Store.kt` | 계정별 저장소(`Store`)와 공통 설정·계정 목록(`AppSettings`) |

## 알려진 한계

- 로그인 토큰(`ltoken_v2`)은 로그인 시각부터 1년 유효하고, 페이지를 열어도 늘어나지 않는다(2026-10 실측). 리딤(`webExchangeCdkeyHyl`)도 같은 토큰을 써서 `cookie_token_v2`가 필요 없다. 앱은 로그인 시각을 저장해 만료 2주 전에 알리고, 만료되면 알림이 오며 다시 로그인하면 된다.
- 다른 곳(PC 브라우저, 다른 출첵 앱)에서 로그인·로그아웃해도 이 앱 로그인은 풀리지 않았다(2026-10 실측).
- 배터리 최적화 제외와 '알람 및 리마인더'를 허용하지 않으면 절전 중 출석이 몇 분 늦어질 수 있다. 앱 화면에서 바로 허용할 수 있다.
- 키 파일을 잃어버리면 업데이트 설치가 안 된다. 지우고 새 키로 설치해야 하고 로그인도 다시 해야 한다.

## 라이선스

[Apache License 2.0](LICENSE). 코드를 고쳐 쓰거나 다시 배포할 때는 [NOTICE](NOTICE)를 함께 남겨야 한다.
라이선스는 "Sumi Lab"이라는 이름을 쓸 권리를 주지 않는다(Apache 2.0 6조). 고쳐서 배포할 때는 이 앱과 헷갈리지 않게 다른 앱 이름과 아이콘을 써 주면 좋겠다. "원신"은 HoYoverse의 상표다.

출석 카드의 숫자 글꼴(`res/font/hoyo_numerals.ttf`)은 Marcellus에서 숫자 0~9만 남긴 것으로, SIL Open Font License 1.1을 따른다([licenses/Marcellus-OFL.txt](licenses/Marcellus-OFL.txt)). OFL에 따라 수정본에는 예약된 글꼴 이름을 쓰지 않고 "Hoyo Numerals"로 바꿨다.
