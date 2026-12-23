# ECC 적용 내역

출처: https://github.com/affaan-m/ECC v2.2.3 (`e742e243f7cd73ce93a1132b435853f3d35e076c`), MIT ([ECC-LICENSE](ECC-LICENSE))

토큰을 아끼기 위해 전체 플러그인 대신 Kotlin/Android용 파일만 복사했습니다. 훅, MCP 서버, 설치 스크립트는 없습니다.

| 파일 | 로드 시점 |
|---|---|
| `rules/ecc/kotlin-coding-style.md`, `kotlin-security.md` | `.kt`, `.kts` 파일을 다룰 때 |
| `rules/ecc/kotlin-testing.md` | Kotlin 테스트 파일을 다룰 때 |
| `skills/android-clean-architecture`, `kotlin-coroutines-flows`, `compose-multiplatform-patterns` | 관련 작업일 때 (평소에는 설명만) |
| `agents/kotlin-reviewer.md`, `kotlin-build-resolver.md` | 호출할 때 (평소에는 설명만) |

## 원본에서 바꾼 점

- 설치하지 않은 공통 규칙, 에이전트, 스킬을 가리키는 문구 제거
- 테스트 규칙은 테스트 파일에만 적용되도록 `paths` 축소
- 지원 중단된 `EncryptedSharedPreferences` 권장을 Keystore 기반 암호화로 교체

`ecc@ecc` 플러그인을 함께 설치하면 내용이 중복됩니다.
