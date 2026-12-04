# Motopoly

WorldEdit으로 고른 구역에 주변과 이어지는 땅을 생성하는 Paper 26.3 애드온이에요.
`plugins/`에 WorldEdit 7.4.6 이상과 함께 넣어 주세요. Java 25가 필요해요.

| 명령 | 기능 |
|---|---|
| `//wand`, `//pos1`, `//pos2` | WorldEdit 선택 (직육면체만 지원) |
| `//g [y]` | 지형 생성. y를 주면 평지, 없으면 두 지점의 Y 범위 |
| `//undo`, `//redo` | WorldEdit 되돌리기 |
| `//sol [1\|2\|beta\|legacy]` | 생성 방식 (기본 1) |
| `//con [distance\|round\|rough\|step] [값]` | 생성 설정, 값을 빼면 기본값 |
| `//info` | 지형 분석 |
| `/motopoly help`, `/motopoly reload` | 도움말, 설정 다시 읽기 |

WorldEdit의 `//g`(수식 생성 별칭)는 Motopoly가 가져가요. 수식 생성은 `//gen`, `//generate`를 쓰세요.
권한은 `motopoly.use`(기본 OP)예요.

## 생성 방식

- `1`: 구역 가장자리 높이를 거리 가중 평균해 주변과 섞고, 연결 지대에 잔 굴곡을 얹어요.
- `2`: `1`에 물 침식을 더해요.
- `legacy`: 3.1.0 방식이에요.
- `beta`: 시드의 바닐라 지형을 바닐라 블렌더로 주변에 맞춰 생성해요. Y, `round`, `rough`, `step`은 무시해요.
  바닐라는 약 100블록에 걸쳐 섞기 때문에 작은 구역은 기존 지면에 가깝게 나와요. 비공개 내부 코드를 써서 마인크래프트 업데이트에 깨질 수 있어요.

## 빌드

`./gradlew build` → `build/libs/motopoly-4.0.0.jar`

라이선스: GPL-3.0
