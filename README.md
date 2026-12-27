# beanoryx-server

혼자 쓰는 커피 원두·레시피 기록장의 API 서버. 화면은 [beanoryx-web](https://github.com/acceptor-gyu/beanoryx-web)에 있다.
Kotlin 2.4, Spring Boot 4, PostgreSQL 18.

## 전체 실행

내 컴퓨터에서 실행하므로 서버 비용이 없다. [Docker Desktop](https://docs.docker.com/desktop/)을 설치하고 (개인 용도는 무료) 이 저장소만 받아서 실행한다.
화면은 beanoryx-web 저장소의 `main`에서 자동으로 받아 빌드한다.

```bash
docker compose up -d --build
```

http://localhost:8080 을 연다. 끄려면 `docker compose down`. 데이터는 Docker 볼륨에 남는다.
`docker compose down -v`는 데이터까지 지우므로 주의한다.

### 휴대폰에서 쓰기

로그인 기능이 없으므로 인터넷에 그대로 공개하면 안 된다.

- 어디서나: 컴퓨터와 휴대폰에 [Tailscale](https://tailscale.com/pricing)(개인 요금제 0달러)을 설치하고 컴퓨터에서 `tailscale serve 8080`을 실행하면 내 기기에서만 열리는 HTTPS 주소가 나온다.
- 집 와이파이에서만: `.env` 파일에 `BIND_ADDRESS=0.0.0.0`을 쓰고 다시 실행한 뒤 `http://컴퓨터IP:8080`으로 연다. 같은 와이파이의 다른 사람도 볼 수 있고, 추출 중 화면 꺼짐 방지는 동작하지 않는다.

### 백업과 복원

```bash
docker compose exec -T db pg_dump -U beanoryx --clean --if-exists beanoryx > backup.sql
docker compose exec -T db psql -U beanoryx beanoryx < backup.sql
```

## 개발

Java 21이 필요하다. 테스트는 Docker가 켜져 있어야 한다.

```bash
docker run -d --name beanoryx-dev-db -p 127.0.0.1:5432:5432 -e POSTGRES_USER=beanoryx -e POSTGRES_PASSWORD=beanoryx postgres:18-alpine
./gradlew bootRun   # API: 8080
./gradlew test
```

### Claude 작업 검사

이 저장소에서 Claude Code를 실행하면 턴이 끝날 때 [작업 궤적 평가](docs/trajectory-eval.md) 훅이 돌아, 테스트 누락 같은 절차 위반을 경고한다. 저장소를 받은 뒤와 규칙을 고친 뒤에 한 번 빌드해야 한다.

```bash
./gradlew -p tools/trajectory-eval hook
```
