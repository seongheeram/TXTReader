# TXT 낭독기 v1.8 — 심플 독서 화면

## 변경 내용
- 상단: TXT 낭독기 / 오른쪽 위 ⋮ 메뉴 (열기, 찾기만 표시)
- 제목 아래: 현재 파일 이름
- 중앙: 화면 대부분을 차지하는 TXT 본문 (현재 읽는 문장 노란색 강조)
- 본문 하단: 이전 / 페이지 번호 / 다음
- 최하단: 재생·일시정지 및 취침 타이머 두 버튼
- 이전 화면의 큰 파일 열기 버튼, 처음부터 버튼, 시작 위치 슬라이더, 속도 슬라이더, 기타 설명을 제거
- 읽던 위치 저장, 검색어 이동, 시간 선택, 페이지 넘김은 유지
- 본문을 길게 눌러 일부 문장을 선택하고 재생하면 그 선택 지점부터 읽기

## 파일 선택기
⋮ → 열기 → Android ACTION_GET_CONTENT chooser. 선택 가능한 파일 앱은 운영체제와 설치된 앱의 지원 여부에 따라 달라집니다. TXT를 반환하지 못하는 탐색기 앱은 목록에 나타나지 않을 수 있습니다.

## 빌드
`.github/workflows/build-apk.yml` 은 SDK 설정 후 `gradle --no-daemon assembleDebug` 를 실행합니다.
ZIP 안의 `TXTReader` 디렉터리 내용 전체를 저장소 루트에 업로드해 기존 파일을 교체하세요. 특히 `app/src/main/java/com/hiram/txtreader/MainActivity.java` 와 `app/build.gradle` 을 교체해야 디자인이 반영됩니다.

GitHub Actions의 성공 결과 `TXTReader-v1.8-APK` 압축 파일 내 `app-debug.apk` 를 설치합니다. 기존 APK를 다시 열기만 하면 화면이 바뀌지 않습니다. 휴대폰에서 설치된 앱을 새 APK로 업데이트해야 합니다.

※ 이 아카이브는 소스 수정/정적 검사까지 수행했습니다. 이 실행 환경에 Android SDK가 없어 실제 APK 빌드 및 휴대폰 테스트는 하지 못했습니다.
