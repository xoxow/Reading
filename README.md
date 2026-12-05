# Reading — 원서 PDF 리더

논리학·수학·물리학 원서 PDF를 폰에서 e북처럼(리플로우) 읽는 개인용 안드로이드 앱.
설계는 "원서 PDF 리더 앱 설계 문서"를 따른다.

## 진행 상황

- M0 (개발 환경): 빌드·설치·MuPDF 동작 확인, 서명 키 등록 완료 → 덮어 설치 확인만 남음
- M1 (리플로우 시제품): 진행 중 — 시험용 수학책으로 쪽당 오류 수 측정
  - 책을 열 때 깨진 글자층(ToUnicode)을 고친다
  - 자동 지표(확률 교재 21~220쪽): 쪼개진 문단 3.47 → 0.79/쪽, 작은 수식 조각 그림 2.02 → 0.90/쪽,
    꼬리말 남음 1.00 → 0/쪽, 사라진 글자 0.03% (변화 없음). Book of Proof에서도 같은 방향
  - 문장 속 키 큰 수식(이항계수·분수·큰 괄호)은 원본에서 잘라 문장 안의 작은 그림으로 넣는다:
    작은 수식 조각 그림 0.90 → 0.45/쪽, 사라진 글자 0.03% → 0.001%
  - 다음: 굵은 글씨 제목, 위첨자(`(365)^n`이 `(365)n`으로 읽힘)

## M0 완료 기준
- [ ] GitHub Actions로 빌드한 앱이 폰에 설치돼 열린다
- [ ] MuPDF 라이브러리가 빌드에 들어간다 (앱에서 PDF를 열면 쪽수와 첫 쪽 글자가 나온다)
- [ ] 고정 키로 서명한 두 번째 빌드가 기존 앱 위에 데이터 손실 없이 설치된다

## 설치 방법 (폰에서)

1. 코드를 올리면(push) GitHub Actions가 자동으로 빌드한다 (몇 분).
2. 저장소의 **Releases → latest** 에서 `reading.apk`를 받는다.
3. 받은 파일을 열어 설치한다. 처음에는 "출처를 알 수 없는 앱 설치"를 허용해야 한다.

## 서명 키 등록 (한 번만)

빌드마다 같은 키로 서명해야 새 버전이 기존 앱 위에 설치되고 데이터가 남는다.
저장소 **Settings → Secrets and variables → Actions → New repository secret** 에 네 개를 등록한다.

| 이름 | 값 |
| --- | --- |
| `SIGNING_KEYSTORE_BASE64` | 키 파일을 base64로 바꾼 긴 문자열 |
| `SIGNING_STORE_PASSWORD` | 키 비밀번호 |
| `SIGNING_KEY_PASSWORD` | 키 비밀번호 (위와 같음) |
| `SIGNING_KEY_ALIAS` | `reading` |

키 파일과 비밀번호는 저장소에 올리지 않는다(공개 저장소). 따로 안전한 곳에 백업해 둔다.
키를 잃어버리면 앱을 지우고 새로 설치해야 하므로 그동안 모은 데이터가 사라진다.

## 구조

- `app/` — 안드로이드 앱 (Kotlin, Jetpack Compose)
- `.github/workflows/build.yml` — APK 빌드와 `latest` 릴리스 게시
- `app/.../fix/`, `pdf/PdfFixer.kt` — 책을 처음 열 때 깨진 글자층(ToUnicode)을 고친 사본을 만든다
- `app/src/main/assets/glyph-tables/` — 글리프 보정표 (앱과 PC 도구가 함께 씀)
- `tools/pdffix/` — 같은 보정의 PC 도구: 진단, 표에 없는 글리프 그림 뽑기
- PDF 분석: [MuPDF](https://mupdf.com/) (`com.artifex.mupdf:fitz`, AGPL)
