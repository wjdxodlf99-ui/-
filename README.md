# 사진자리

갤러리 사진을 **장소와 날짜**로 묶어 앨범으로 만들고,
스크린샷·중복 사진은 **삭제하지 않고 휴지통으로만** 모아두는 안드로이드 앱.

---

## 0. APK 바로 받기 (GitHub)

`main`에 올릴 때마다 GitHub가 자동으로 APK를 만듭니다 (2~3분).

- **폰에서 최신판 바로 받기:**
  https://github.com/wjdxodlf99-ui/-/releases/latest/download/sajinjari.apk
- 지난 빌드들: 저장소의 **Releases** 메뉴
- 빌드 진행·오류 확인: 저장소의 **Actions** 탭

설치할 때 "출처를 알 수 없는 앱" 허용이 필요합니다.
새 빌드는 **지우지 말고 그냥 설치**하면 덮어쓰기 됩니다.

---

## 1. 빌드하기 (Android Studio)

1. [Android Studio](https://developer.android.com/studio) 설치 (Ladybug 이상)
2. 이 폴더를 압축 해제한 뒤 Android Studio에서 **Open** → 폴더 선택
3. 처음 열면 Gradle이 필요한 것들을 받습니다 (5~15분, 인터넷 필요)
4. 폰을 USB로 연결하고 **개발자 옵션 → USB 디버깅** 켜기
5. 위쪽 ▶ 실행 버튼

APK 파일만 만들려면 `Build → Build Bundle(s) / APK(s) → Build APK(s)`.
결과는 `app/build/outputs/apk/debug/app-debug.apk`.

> `gradle-wrapper.jar`는 바이너리라 들어 있지 않습니다.
> Android Studio가 프로젝트를 열 때 자동으로 만들어 줍니다.
> 터미널에서 `gradlew`를 쓰고 싶으면 `gradle wrapper`를 한 번 실행하세요.

고친 뒤에는 **지우지 말고 그냥 다시 설치**하면 덮어쓰기 됩니다.

---

## 2. 앱이 하는 일

| 단계 | 내용 |
|---|---|
| 권한 | 사진 읽기 + 사진에 저장된 위치 읽기(ACCESS_MEDIA_LOCATION) |
| 스캔 | MediaStore로 전체 목록 → EXIF에서 GPS → 축소본으로 지문(dHash) |
| 기존 분류 | 앨범·즐겨찾기 사진을 건드릴지 먼저 물어봄 |
| 기준 | 장소+날짜 / 장소만 / 날짜만, 반경 100m~1km, 하루·이어진 날·한 달 |
| 미리보기 | 묶음을 눌러 사진 격자 확인, 한 장씩 빼기 |
| 적용 | `Pictures/사진자리/<묶음 이름>/` 으로 이동 |
| 휴지통 | 스크린샷·중복·아주 작은 파일을 시스템 휴지통으로 (30일 복구 가능) |

### 삭제하지 않는 이유
`MediaStore.createTrashRequest`를 씁니다. 안드로이드가 직접 띄우는 확인 창이 뜨고,
사진은 **시스템 휴지통**으로 들어갑니다. 원본은 30일간 남아 있고 갤러리에서
되돌릴 수 있습니다. 완전 삭제는 사용자가 갤러리에서 직접 합니다.

---

## 3. 파일 구조

```
app/src/main/java/kr/jti/sajinjari/
├─ MainActivity.kt   화면 전체 (Compose, 7단계 흐름)
├─ Media.kt          스캔 · GPS · dHash · 장소/날짜 묶기 · 중복 찾기
├─ Actions.kt        실제 이동과 휴지통 보내기 (시스템 확인 창)
└─ Geo.kt            좌표 → 지명 (Geocoder, 실패하면 "장소 1")
```

### 손보기 좋은 곳
- `Media.NOT_ALBUM` — 어떤 폴더를 "이미 정리된 앨범"으로 볼지
- `Media.duplicateSets(maxDistance = 6)` — 숫자를 낮추면 더 엄격하게 중복 판정
- `Actions.ALBUM_ROOT` — 앨범이 만들어질 위치
- `Media.trashCandidates` — 휴지통 후보 규칙

---

## 4. 아직 안 된 것 / 주의

- 컴파일은 GitHub Actions에서 통과했습니다. **실기기 동작은 아직 확인 전**입니다.
- 삼성 One UI에서 `RELATIVE_PATH` 변경이 일부 폴더에서 막힐 수 있습니다.
  **반드시 사진 몇 장으로 먼저 시험해 보세요.**
- 수천 장 스캔은 몇 분 걸리고 폰이 따뜻해집니다. 화면을 켠 채로 두세요.
- 지명 변환(Geocoder)은 인터넷이 있어야 하고, 실패하면 "장소 1, 2, 3"으로 나옵니다.
- 위쪽 **기록·되돌리기**에서 앨범 이동(원래 폴더로)과 휴지통(원래 자리로)을 되돌릴 수 있습니다.
  휴지통은 30일이 지나면 갤러리가 비우므로 되돌릴 수 없습니다.
- 사진이 많으면 허용 창이 300장마다 뜹니다. 안드로이드 12 이상은 설정에서
  **미디어 관리** 권한을 켜면 허용 창 없이 진행됩니다.
- 앱이 꺼지면 다음 실행 때 꺼진 기록이 화면 위에 뜹니다. **복사**해서 보내주세요.
- 사진 내용으로 분류하는 기능(음식·풍경 등)은 넣지 않았습니다.
