# 명함 저장 (Card → Contact)

명함을 찍으면 이름·회사·직함·전화·이메일·주소를 읽어 **갤럭시 연락처에 바로 저장**하는 안드로이드 앱.

## 기능
- 명함 촬영 / 앨범에서 여러 장 선택 / 갤러리에서 '공유 → 명함 저장'
- 인식 방식 2가지
  - **기기 내장 (기본)**: Google ML Kit 한국어 OCR. 무료·오프라인. 이름·직함 구분은 규칙 기반이라 가끔 확인 필요
  - **Claude AI (선택)**: 설정에 Claude API 키를 넣으면 사진을 Claude가 읽어 더 정확하게 분류. 한 사진에 명함 여러 장도 각각 인식. 실패하면 자동으로 기기 내장 인식으로 대체
- 저장 전 모든 항목 수정 가능
- 저장 위치 선택: Google 계정 / 휴대전화(삼성) 등
- 같은 휴대폰 번호가 이미 있으면 확인 창
- 명함 사진을 연락처 사진으로 함께 저장 (선택)

## APK 만들기 — 방법 A: GitHub (PC 없이 가능)
1. github.com 에서 새 저장소 생성 (예: `card-to-contact`, Private 가능)
2. 이 폴더 전체를 업로드 (웹에서 "Add file → Upload files"로 끌어다 놓기.
   `.github` 폴더가 꼭 같이 올라가야 함 — 숨김 폴더라 안 보이면 PC에서 git으로 push)
3. **Actions** 탭에서 "Build APK" 가 초록색 ✓ 될 때까지 대기 (약 5~8분)
4. **Releases → latest → card-to-contact.apk** 를 휴대폰에서 다운로드
   (Private 저장소면 휴대폰 브라우저에서 GitHub 로그인 필요)

## APK 만들기 — 방법 B: Android Studio
1. Android Studio에서 이 폴더 열기 (Open)
2. Gradle 동기화 후 메뉴 Build → Build App Bundle(s)/APK(s) → Build APK(s)
3. `app/build/outputs/apk/debug/app-debug.apk` 를 휴대폰으로 옮김

## 휴대폰에 설치
1. 받은 APK 파일 탭
2. "출처를 알 수 없는 앱" 경고 → 설정 → **이 출처 허용** (내 파일/Chrome 등)
3. Play 프로텍트 경고가 나오면 "무시하고 설치" (직접 만든 앱이라 서명이 등록돼 있지 않아서 나오는 정상 경고)
4. 처음 실행 시 **연락처 권한 허용**

## Claude API 키 (선택)
- console.anthropic.com → API Keys 에서 발급, 앱의 **설정**에 붙여넣기
- 기본 모델 `claude-haiku-5-5` (빠르고 저렴). 더 정확하게 하려면 `claude-sonnet-5-5`
- 키는 이 휴대폰 앱 내부 저장소에만 보관됨. 명함 사진은 인식을 위해 Anthropic API로 전송됨
- 키를 비워 두면 사진이 휴대폰 밖으로 나가지 않음

## 구조
```
app/src/main/java/com/lnk/cardscan/
  MainActivity.kt   화면·촬영·인식 흐름·저장 버튼
  CardParser.kt     기기 OCR 결과 → 연락처 항목 (규칙 기반)
  ClaudeReader.kt   Claude API 이미지 인식
  ContactSaver.kt   ContactsContract로 연락처 직접 저장
  ImageUtil.kt      사진 축소·회전 보정
```
