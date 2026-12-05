# pdffix — PDF 글자층 보정 (PC용)

PDF의 "글리프 → 유니코드" 표(ToUnicode)만 고쳐, 어떤 책이든 MuPDF가 올바른 글자를 받게 한다.
쪽의 겉모양은 바꾸지 않는다.

**앱도 책을 열 때 같은 보정을 자동으로 한다** (`app/.../fix/GlyphFix.kt`, `pdf/PdfFixer.kt`).
이 도구는 PC에서 책을 진단하거나, 표에 없는 글리프를 그림으로 뽑아 보정표를 늘릴 때 쓴다.
보정표는 앱과 같은 파일(`app/src/main/assets/glyph-tables/`)을 쓴다.

## 왜 깨지나

PDF는 글자를 "글꼴 안 몇 번 글리프를 그려라"로 저장한다. 그 글리프가 어떤 문자인지는
따로 붙은 표(ToUnicode)가 알려 준다. 화면 표시는 글리프만 있으면 되므로 표가 틀려도 눈에는 멀쩡하다.

| 만든 프로그램 | 증상 | 원인 |
| --- | --- | --- |
| Word (Cambria Math, Arial) | `(` → `ሺ`, `−` → `െ`, `=` → `ൌ` | 위첨자용 작은 글자·큰 괄호 같은 OpenType MATH **변형 글리프**가 표에서 빠짐. MuPDF가 글리프 번호를 그대로 문자로 냄 (GID 4666 = U+123A `ሺ`) |
| TeX (fourier 패키지) | 큰 괄호·∑가 사용 영역(PUA) 문자 | `parenleftBig` 같은 비표준 글리프 이름에 표가 없음 |

## 쓰는 법

```sh
pip install pymupdf fonttools
python3 tools/pdffix/pdffix.py diagnose 책.pdf          # 깨진 글자 수와 원인 글꼴
python3 tools/pdffix/pdffix.py fix 책.pdf 책.fixed.pdf  # 보정 (끝에 전후 깨진 글자 수를 보여 줌)
```

`fix`는 보정 뒤에 MuPDF로 다시 글자를 뽑아 깨진 글자 수를 센다. 0이 아니면 표가 모르는 글리프가 남은 것이다.

## 새 책에서 모르는 글리프가 나오면

```sh
python3 tools/pdffix/pdffix.py sheet 책.pdf 작업폴더
```

표가 모르는 글리프를 번호와 함께 그린 그림(`.png`)과 빈칸 표(`.json`)가 나온다.
그림을 보고 `char`를 채워 `app/src/main/assets/glyph-tables/`의 해당 글꼴 표에 합친다.
앱을 다시 빌드하면 앱도 새 표를 쓰고, 이미 연 책도 다시 열 때 새로 보정한다.

표는 글리프 번호가 아니라 **글리프 윤곽선의 지문(hash)** 으로 찾는다. 그래서 같은 글꼴이면
다른 책(다른 부분집합)에서도 그대로 맞고, 버전이 달라 모양이 다른 글리프에는 잘못 적용되지 않는다.
지문은 점 좌표·윤곽 끝점·곡선 위 여부를 풀어 만든 문자열의 SHA-1이다. Python(`glyph_hash`)과
Kotlin(`TrueTypeGlyphs.hash`)이 같은 값을 내야 하며, `GlyphFixTest`가 합성 글꼴로 이를 확인한다.

## 표

- `cambria-math.json` — Word의 Cambria Math 변형 글리프 184개
- `arial.json` — Word의 Arial 작은 대문자 등
- `fourier-math-extension.json` — fourier 수식 확장 글꼴 (글리프 이름 규칙)

## 확인한 책

| 책 | 만든 곳 | 보정 전 깨진 글자 | 보정 후 |
| --- | --- | --- | --- |
| A First Course in Probability 10판 | Word → iOS 인쇄 | 70,918 (785쪽) | 0 |
| Book of Proof (Hammack) | pdfTeX | 101 (6쪽) | 0 |
