# 궤적 평가 훅: Python과 Kotlin 속도 비교

[궤적 평가 훅](trajectory-eval.md)을 Kotlin으로 옮겨 속도를 비교했다. (2026-12-27)
**지금 실제로 실행되는 훅은 Python 버전 그대로다.** Kotlin 버전은 `tools/trajectory-eval`에 있고 아직 훅에 연결하지 않았다.

## 결과

Linux 컨테이너(CPU 4개), Java 21, Python 3.13에서 잰 중앙값이다. Mac에서는 절대 시간이 다르다. 배포 파일을 처음 내려받는 시간은 뺐다.

### 평소 실행 (규칙을 고치지 않음)

턴이 끝날 때마다 걸리는 시간이다. 프로세스 시작부터 종료까지 포함한다.

| 방식 | 기록 50KB | 기록 2MB | 기록 40MB |
|---|---|---|---|
| Python | 0.06초 | 0.09초 | 0.67초 |
| **Kotlin JAR, 빠른 시작 옵션** | **0.12초** | **0.20초** | **0.86초** |
| Kotlin JAR, 기본 옵션 | 0.24초 | 0.36초 | 0.87초 |
| Kotlin 스크립트(`.main.kts`) | 1.49초 | 1.65초 | 2.20초 |
| Kotlin 네이티브(GraalVM) | 0.01초 | 0.05초 | 0.75초 |

### 규칙을 고친 직후 (기록 50KB)

| 방식 | 다시 빌드 | 첫 실행 | 그다음 실행 |
|---|---|---|---|
| Python | 없음 | 0.06초 | 0.06초 |
| Kotlin JAR, 빌드 데몬이 켜져 있을 때 | 1.38초 | 0.33초 | 0.11초 |
| Kotlin JAR, 빌드 데몬이 없을 때 (컴퓨터를 켠 뒤 첫 빌드 등) | 12.68초 | 0.32초 | 0.12초 |
| Kotlin 스크립트 | 없음 (첫 실행 때 컴파일) | 9.78초 | 1.49초 |
| Kotlin 네이티브 | 41초 | 0.01초 | 0.01초 |

- JAR 첫 실행이 느린 것은 빠른 시작용 캐시(`build/trajectory-eval.jsa`)를 만들기 때문이다.
- 고친 것이 없어도 훅이 매번 Gradle을 거치면 데몬이 있을 때 0.77초, 없을 때 6.25초가 더 든다. 그래서 훅은 만들어 둔 JAR를 바로 실행해야 한다.
- 네이티브 빌드 시간은 한 번 잰 값이고 JAR 빌드 시간은 뺐다. 스크립트의 수정 직후는 3회, 40MB는 3회 쟀다.

## 판정은 같은가

- Python 테스트의 판정 사례 125건과 재검사에서 찾은 1건이 Kotlin에서 모두 통과한다. `./gradlew -p tools/trajectory-eval build`로 확인한다.
- 재검사 때 쓴 사례와 무작위로 섞은 명령·대화 20,000건을 더해 20,452건을 두 버전에 넣었고, 판정과 경고 문구가 모두 같았다.
- 다른 Claude가 드문 입력 133건으로 다시 비교해 차이를 찾았다. 이모지가 든 긴 명령을 자르는 위치, `~`로 시작하는 기록 경로, 빈 경로 처리는 고쳤다. 고친 뒤 재검사를 다시 받지는 않았다.
- 남은 차이:
  - Linux에서 언어 설정이 `C`이고 저장소 경로에 한글이 있으면 Kotlin은 위반을 놓치거나 시작하지 못한다. Mac은 확인하지 못했다.
  - 훅 자체가 실패했을 때의 안내 문구가 다르다.
  - 수백 단계로 중첩된 JSON처럼 Claude Code 기록에 나오기 어려운 입력은 판정이 다를 수 있다.
- 규칙은 Python 버전과 같게 두었다. [규칙 상세](trajectory-eval-rules.md)의 남은 오판도 그대로다.

## 추천: Kotlin JAR + 빠른 시작 옵션

평소에 Python보다 0.06~0.19초 느리지만 턴이 끝날 때 한 번이므로 체감하기 어렵다. 규칙을 직접 읽고 고칠 언어로 정하는 편이 낫다.
대신 저장소를 받은 뒤와 규칙을 고친 뒤 `./gradlew -p tools/trajectory-eval jar`를 실행해야 한다. 빌드를 잊으면 옛 규칙으로 검사하고, JAR가 없으면 검사하지 못한다.

연결하기로 하면 `.claude/settings.json`의 명령을 아래로 바꾸고 Python 버전과 CI의 Python 테스트 단계를 지운다. `benchmark.py`는 Python 버전이 없으면 동작하지 않으므로 함께 지운다.

```bash
java -Xlog:disable -XX:+UseSerialGC -XX:TieredStopAtLevel=1 \
  -XX:+AutoCreateSharedArchive -XX:SharedArchiveFile="$CLAUDE_PROJECT_DIR/tools/trajectory-eval/build/trajectory-eval.jsa" \
  -jar "$CLAUDE_PROJECT_DIR/tools/trajectory-eval/build/libs/trajectory-eval.jar"
```

`-Xlog:disable`은 필요하다. 없으면 JAR가 바뀐 뒤 JVM이 stdout에 경고를 섞어 훅의 JSON이 깨진다.

## 내 컴퓨터에서 재기

Java 21 이상과 Python 3.9 이상이 필요하다. 저장소 최상위에서 실행한다. 측정용 기록은 지어내고, 규칙 수정은 임시 폴더의 복사본에서 한다.

```bash
python3 tools/trajectory-eval/benchmark.py            # 평소 실행
python3 tools/trajectory-eval/benchmark.py --rebuild  # 규칙을 고친 직후
```

스크립트와 네이티브는 이 명령에 들어 있지 않다. 컴파일러를 따로 설치해 한 번 쟀다.

## 결정과 이유

| 결정 | 이유 | 검토한 대안 |
|---|---|---|
| 서버와 분리된 Gradle 빌드 | 서버의 Docker 빌드와 의존성에 영향이 없고, 규칙만 빠르게 빌드한다. | 서버 빌드의 하위 모듈: Dockerfile도 함께 고쳐야 한다. |
| JSON은 `jackson-core`만 사용 | 작고 빨리 시작한다. | `jackson-databind`: 이 용도에는 크다. |
| 이벤트는 `sealed interface`, 상태는 바꾸지 않는 `data class`를 `fold`로 이어감 | 처리하지 않은 이벤트를 컴파일러가 알려 주고, 허락 상태가 언제 바뀌는지 따라가기 쉽다. | Python처럼 변수를 바꿔 가며 처리 |
| 셸 해석기만 위치를 변수로 둠 | 글자를 하나씩 읽는 코드는 이쪽이 읽기 쉽다. | 전부 함수형 |
| 결정 전까지 Python 유지 | 비교 결과를 보고 고르기 위해서다. | 바로 교체 |
