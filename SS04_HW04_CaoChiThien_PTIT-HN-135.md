## 1. So sánh chuyên sâu về hiệu năng giữa WebFlux và Web MVC khi streaming tokens

### 1.1. Cơ chế hoạt động

Khi tích hợp LLM, API streaming có đặc điểm khác API REST thông thường. Thay vì chờ LLM tạo toàn bộ câu trả lời rồi mới trả response, server nhận từng phần dữ liệu từ LLM và chuyển ngay về client thông qua SSE.

Luồng xử lý:

```text
Client
   │
   │ HTTP Request
   ▼
Controller
   │
   ▼
LLM API
   │
   ├── token 1 ──► Client
   ├── token 2 ──► Client
   ├── token 3 ──► Client
   ├── token 4 ──► Client
   └── ...
```

Đặc điểm quan trọng của workload này là **I/O-bound và long-lived connection**. Request có thể tồn tại trong nhiều giây trong khi ứng dụng liên tục chờ dữ liệu từ LLM và chuyển dữ liệu về client.

---

### 1.2. Spring Web MVC

Spring Web MVC truyền thống sử dụng mô hình Servlet với thread pool. Về mặt khái niệm:

```text
Request 1 ──► Thread 1 ──► LLM ──► streaming
Request 2 ──► Thread 2 ──► LLM ──► streaming
Request 3 ──► Thread 3 ──► LLM ──► streaming
Request 4 ──► Thread 4 ──► LLM ──► streaming
```

Mỗi request cần được xử lý bởi worker thread trong quá trình request đang hoạt động. Khi số lượng client streaming tăng cao, số lượng thread cần thiết cũng có thể tăng.

Ví dụ giả sử có 500 client đồng thời:

```text
500 streaming requests
        │
        ▼
Servlet Thread Pool
        │
        ├── Thread 1  → Request A
        ├── Thread 2  → Request B
        ├── Thread 3  → Request C
        ├── ...
        └── Thread N
```

Nếu mỗi request phải duy trì kết nối trong thời gian dài để nhận token từ LLM, thread pool có thể trở thành tài nguyên đáng kể.

Điều này không có nghĩa Web MVC không thể streaming. Spring MVC hoàn toàn có thể triển khai SSE thông qua các cơ chế như `SseEmitter`. Tuy nhiên, mô hình blocking/thread-per-request truyền thống thường không tối ưu bằng reactive stack khi số lượng kết nối streaming đồng thời rất lớn.

---

### 1.3. Spring WebFlux

Spring WebFlux được thiết kế cho mô hình reactive và non-blocking I/O.

Với WebFlux, thay vì duy trì một worker thread riêng cho từng request trong toàn bộ thời gian chờ I/O, event-loop có thể quản lý nhiều kết nối đồng thời.

Mô hình khái niệm:

```text
                 ┌── Request A ──► LLM
                 │
Event Loop ──────┼── Request B ──► LLM
                 │
                 ├── Request C ──► LLM
                 │
                 ├── Request D ──► LLM
                 │
                 └── Request E ──► LLM
```

Khi một request đang chờ dữ liệu từ network, event-loop không cần bị block chỉ để chờ request đó.

Khi LLM trả về token:

```text
LLM
 │
 ├── token 1
 │
 ▼
Flux
 │
 ▼
SSE
 │
 ▼
Client
```

Sau đó pipeline tiếp tục xử lý token tiếp theo.

---

### 1.4. So sánh tài nguyên Thread Pool

Có thể khái quát sự khác biệt như sau:

| Tiêu chí                       | Spring Web MVC                      | Spring WebFlux                                 |
| ------------------------------ | ----------------------------------- | ---------------------------------------------- |
| Mô hình xử lý                  | Servlet / imperative                | Reactive / non-blocking                        |
| Thread model                   | Worker thread cho request           | Event-loop + non-blocking                      |
| Streaming SSE                  | Có hỗ trợ                           | Phù hợp tự nhiên                               |
| Request chờ LLM                | Có thể giữ worker thread            | Có thể giải phóng event-loop trong lúc chờ I/O |
| Số lượng kết nối đồng thời lớn | Thread pool dễ trở thành bottleneck | Có khả năng xử lý concurrency tốt hơn          |
| Memory cho thread              | Cao hơn khi số thread tăng          | Thấp hơn do ít thread hơn                      |
| CPU                            | Đơn giản, dễ dự đoán                | Hiệu quả với I/O-bound workload                |
| Độ phức tạp code               | Thấp                                | Cao hơn do reactive programming                |
| Blocking operation             | Phù hợp hơn                         | Có thể làm giảm lợi ích WebFlux                |
| LLM streaming                  | Hoạt động tốt                       | Rất phù hợp                                    |

---

### 1.5. Hiệu năng khi số lượng request tăng

Giả sử mỗi request streaming kéo dài khoảng 10 giây.

Với Web MVC, nếu kiến trúc sử dụng blocking I/O, nhiều request tồn tại đồng thời sẽ cần nhiều worker thread:

```text
100 requests
    ↓
nhiều worker threads
    ↓
chờ LLM
    ↓
nhận token
    ↓
gửi SSE
```

Khi concurrency tăng cao, ứng dụng có thể gặp:

* Thread pool exhaustion.
* Tăng context switching.
* Tăng memory consumption.
* Tăng thời gian chờ request khi thread pool đã đầy.

WebFlux sử dụng event-loop và non-blocking I/O nên có khả năng duy trì số lượng kết nối đồng thời lớn hơn với số lượng thread tương đối nhỏ:

```text
1000 connections
       ↓
Event Loop
       ↓
non-blocking I/O
       ↓
Flux
       ↓
SSE
```

Do đó WebFlux đặc biệt phù hợp với các ứng dụng có:

* Nhiều client đồng thời.
* Kết nối tồn tại lâu.
* Streaming response.
* Network I/O lớn.
* LLM API có latency cao.

---

### 1.6. WebFlux không phải lúc nào cũng nhanh hơn

Không nên kết luận rằng:

> WebFlux luôn nhanh hơn Web MVC.

Đây là nhận định không chính xác.

Ưu điểm chính của WebFlux nằm ở **resource efficiency và concurrency đối với I/O-bound workload**, chứ không phải làm cho bản thân LLM sinh token nhanh hơn.

Ví dụ:

```text
Application
     │
     ▼
Internet
     │
     ▼
Cloud LLM
     │
     │ 500 ms
     │
     ▼
Token
```

Nếu LLM mất 500 ms để sinh token thì WebFlux không thể biến 500 ms thành 100 ms.

WebFlux chủ yếu giúp server xử lý hiệu quả thời gian ứng dụng phải chờ network I/O.

---

### 1.7. Ảnh hưởng của Blocking I/O

Một điều rất quan trọng khi sử dụng WebFlux là không nên thực hiện blocking operation trực tiếp trên event-loop.

Ví dụ:

```java
someBlockingOperation();
```

Nếu event-loop bị block:

```text
Event Loop
    │
    ▼
Blocking operation
    │
    ├── 1 second
    ├── 2 seconds
    └── ...
```

thì nhiều request khác có thể bị ảnh hưởng.

Vì vậy, để tận dụng WebFlux, toàn bộ pipeline nên ưu tiên API reactive/non-blocking.

Trong bài tập này:

```java
chatModel.stream(prompt)
```

kết hợp:

```java
Flux<String>
```

là mô hình phù hợp với yêu cầu streaming.

---

### 1.8. Kết luận

Đối với hệ thống Logistics cần streaming token từ LLM theo thời gian thực, **Spring WebFlux là lựa chọn phù hợp hơn Spring Web MVC khi hệ thống phải duy trì số lượng lớn kết nối SSE đồng thời**.

WebFlux có lợi thế về khả năng sử dụng thread và tài nguyên hệ thống nhờ mô hình reactive/non-blocking. Trong khi đó, Web MVC có ưu điểm về sự đơn giản và phù hợp với các ứng dụng request-response truyền thống hoặc workload không có concurrency streaming quá cao.

Tuy nhiên, lợi ích của WebFlux chỉ đạt được khi toàn bộ pipeline được thiết kế theo hướng non-blocking. Nếu sử dụng blocking API trên event-loop, lợi thế của WebFlux sẽ bị suy giảm đáng kể.

---

# 2. Minh chứng chạy thực tế

Phần này **không nên tự bịa log** nếu bạn chưa chạy thật. Bạn nên lấy log trực tiếp từ terminal của project rồi dán vào README.

Bạn có thể trình bày theo format sau.

### 2.1. Khởi động ứng dụng

```text
  .   ____          _            __ _ _
 /\\ / ___'_ __ _ _(_)_ __  __ _ \ \ \ \
( ( )\___ | '_ | '_| | '_ \/ _` | \ \ \ \
 \\/  ___)| |_)| | | | | || (_| |  ) ) ) )
  '  |____| .__|_| |_|_| |_\__, | / / / /
 =========|_|==============|___/=/_/_/_/

 :: Spring Boot ::                (v4.1.0)

2026-08-18T01:37:48.732+07:00  INFO 26108 --- [incident] [  restartedMain] c.example.incident.IncidentApplication   : Starting IncidentApplication using Java 21.0.7 with PID 26108 (D:\Doanh nghiep\AI\Ung dung AI trong hoc tap 2(ai trong cho web)\Session04\incident4\build\classes\java\main started by Chi Thien in D:\Doanh nghiep\AI\Ung dung AI trong hoc tap 2(ai trong cho web)\Session04\incident4)
2026-08-18T01:37:48.737+07:00 DEBUG 26108 --- [incident] [  restartedMain] c.example.incident.IncidentApplication   : Running with Spring Boot v4.1.0, Spring v7.0.8
2026-08-18T01:37:48.739+07:00  INFO 26108 --- [incident] [  restartedMain] c.example.incident.IncidentApplication   : No active profile set, falling back to 1 default profile: "default"
2026-08-18T01:37:48.811+07:00  INFO 26108 --- [incident] [  restartedMain] .e.DevToolsPropertyDefaultsPostProcessor : Devtools property defaults active! Set 'spring.devtools.add-properties' to 'false' to disable
2026-08-18T01:37:50.573+07:00  INFO 26108 --- [incident] [  restartedMain] .s.d.r.c.RepositoryConfigurationDelegate : Bootstrapping Spring Data JPA repositories in DEFAULT mode.
2026-08-18T01:37:51.029+07:00  INFO 26108 --- [incident] [  restartedMain] .s.d.r.c.RepositoryConfigurationDelegate : Finished Spring Data repository scanning in 415 ms. Found 1 JPA repository interface.
2026-08-18T01:37:53.034+07:00  INFO 26108 --- [incident] [  restartedMain] org.hibernate.orm.jpa                    : HHH008540: Processing PersistenceUnitInfo [name: default]
2026-08-18T01:37:53.230+07:00  INFO 26108 --- [incident] [  restartedMain] org.hibernate.orm.core                   : HHH000001: Hibernate ORM core version 7.4.1.Final
2026-08-18T01:37:54.976+07:00  INFO 26108 --- [incident] [  restartedMain] o.s.o.j.p.SpringPersistenceUnitInfo      : No LoadTimeWeaver setup: ignoring JPA class transformer
2026-08-18T01:37:55.088+07:00  INFO 26108 --- [incident] [  restartedMain] com.zaxxer.hikari.HikariDataSource       : HikariPool-1 - Starting...
2026-08-18T01:37:56.182+07:00  INFO 26108 --- [incident] [  restartedMain] com.zaxxer.hikari.pool.HikariPool        : HikariPool-1 - Added connection com.mysql.cj.jdbc.ConnectionImpl@cc8d688
2026-08-18T01:37:56.189+07:00  INFO 26108 --- [incident] [  restartedMain] com.zaxxer.hikari.HikariDataSource       : HikariPool-1 - Start completed.
2026-08-18T01:37:56.509+07:00  INFO 26108 --- [incident] [  restartedMain] org.hibernate.orm.connections.pooling    : HHH10001005: Database info:
	Database JDBC URL [jdbc:mysql://localhost:3306/incident_db?createDatabaseIfNotExist=true]
	Database driver: MySQL Connector/J
	Database dialect: MySQLDialect
	Database version: 8.0.45
	Default catalog/schema: incident_db/undefined
	Autocommit mode: undefined/unknown
	Isolation level: REPEATABLE_READ [default REPEATABLE_READ]
	JDBC fetch size: none
	Pool: DataSourceConnectionProvider
	Minimum pool size: undefined/unknown
	Maximum pool size: undefined/unknown
2026-08-18T01:38:00.198+07:00  INFO 26108 --- [incident] [  restartedMain] org.hibernate.orm.core                   : HHH000489: No JTA platform available (set 'hibernate.transaction.jta.platform' to enable JTA platform integration)
2026-08-18T01:38:00.381+07:00  INFO 26108 --- [incident] [  restartedMain] j.LocalContainerEntityManagerFactoryBean : Initialized JPA EntityManagerFactory for persistence unit 'default'
2026-08-18T01:38:01.491+07:00  INFO 26108 --- [incident] [  restartedMain] o.s.d.j.r.query.QueryEnhancerFactories   : Hibernate is in classpath; If applicable, HQL parser will be used.
2026-08-18T01:38:04.173+07:00  INFO 26108 --- [incident] [  restartedMain] o.s.boot.reactor.netty.NettyWebServer    : Netty started on port 8080 (http)
2026-08-18T01:38:04.188+07:00  INFO 26108 --- [incident] [  restartedMain] c.example.incident.IncidentApplication   : Started IncidentApplication in 16.058 seconds (process running for 17.78)

```

### 2.2. Gọi API streaming

Ví dụ request:

```bash
curl -N "http://localhost:8080/api/v1/incident/stream?rawMessage=Tai%20xe%20Nguyen%20Van%20A%20bao%20xe%2029A-12345%20bi%20tai%20nan%20tai%20Ha%20Noi&temp=0.3&maxTokens=500"
```

Trong đó:

```text
rawMessage = Nội dung sự cố
temp       = 0.3
maxTokens  = 500
```

### 2.3. Kết quả SSE

Khi API hoạt động đúng, terminal phải nhận response theo dạng stream thay vì phải chờ toàn bộ response:

```text
kiện
01:44:25.991
ự
01:44:25.990
S
01:44:25.989
-
01:44:25.987
)
01:44:25.986
ọn
01:44:25.984
g
01:44:25.981
út
01:44:25.979
r
01:44:25.978
(
01:44:25.977
cố
01:44:25.977
sự
01:44:25.975
ắt
01:44:25.974
t
01:44:25.973
óm
01:44:25.768
T
01:44:25.763
```

Tùy implementation/version Spring AI và LLM provider, terminal có thể hiển thị dữ liệu khác nhau. **Không cần cố ép log phải giống chính xác ví dụ trên**; hãy dán output thực tế của máy bạn.

### 2.4. Log phía Spring Boot

Nếu bạn đã thêm logging trong controller, nên có:

```text
2026-08-18T01:43:38.147+07:00  INFO 2576 --- [incident] [  restartedMain] org.hibernate.orm.core                   : HHH000489: No JTA platform available (set 'hibernate.transaction.jta.platform' to enable JTA platform integration)
2026-08-18T01:43:38.221+07:00  INFO 2576 --- [incident] [  restartedMain] j.LocalContainerEntityManagerFactoryBean : Initialized JPA EntityManagerFactory for persistence unit 'default'
2026-08-18T01:43:38.604+07:00  INFO 2576 --- [incident] [  restartedMain] o.s.d.j.r.query.QueryEnhancerFactories   : Hibernate is in classpath; If applicable, HQL parser will be used.
2026-08-18T01:43:39.600+07:00  INFO 2576 --- [incident] [  restartedMain] o.s.boot.reactor.netty.NettyWebServer    : Netty started on port 8080 (http)
2026-08-18T01:43:39.605+07:00  INFO 2576 --- [incident] [  restartedMain] c.example.incident.IncidentApplication   : Started IncidentApplication in 4.04 seconds (process running for 4.968)
2026-08-18T01:43:45.939+07:00  INFO 2576 --- [incident] [ctor-http-nio-3] c.e.i.c.IncidentStreamController         : Received incident stream request. rawMessageLength=58, temperature=0.3, maxTokens=500
2026-08-18T01:43:45.952+07:00  INFO 2576 --- [incident] [ctor-http-nio-3] c.e.i.c.IncidentStreamController         : Starting AI streaming response
2026-08-18T01:43:58.665+07:00  INFO 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : AI streaming response completed successfully
2026-08-18T01:44:20.069+07:00  INFO 2576 --- [incident] [ctor-http-nio-3] c.e.i.c.IncidentStreamController         : Received incident stream request. rawMessageLength=58, temperature=0.3, maxTokens=500
2026-08-18T01:44:20.069+07:00  INFO 2576 --- [incident] [ctor-http-nio-3] c.e.i.c.IncidentStreamController         : Starting AI streaming response
2026-08-18T01:44:25.739+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=T
2026-08-18T01:44:25.756+07:00 DEBUG 2576 --- [incident] [ctor-http-nio-3] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=óm
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= t
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=ắt
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= sự
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= cố
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= (
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=r
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=út
2026-08-18T01:44:25.967+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= g
2026-08-18T01:44:25.981+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=ọn
2026-08-18T01:44:25.983+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=)

2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=-
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= S
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=ự
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= kiện
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=:
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content= tai
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= n
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=ạn
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= giao
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=6, content= thông
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=.

2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=-
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=6, content= Người
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= liên
2026-08-18T01:44:25.984+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= quan
2026-08-18T01:44:25.999+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=:
2026-08-18T01:44:26.000+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content= tài
2026-08-18T01:44:26.000+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= x
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=ế
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=7, content= Nguyen
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content= Van
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= A
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=.

2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=-
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= Ph
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content=ương
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= tiện
2026-08-18T01:44:26.001+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=:
2026-08-18T01:44:26.007+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= xe
2026-08-18T01:44:26.037+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=29
2026-08-18T01:44:26.058+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=A
2026-08-18T01:44:26.098+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=-
2026-08-18T01:44:26.110+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content=123
2026-08-18T01:44:26.118+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=45
2026-08-18T01:44:26.121+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=.

2026-08-18T01:44:26.151+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=-
2026-08-18T01:44:26.163+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= Đ
2026-08-18T01:44:26.177+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=ịa
2026-08-18T01:44:26.194+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= điểm
2026-08-18T01:44:26.207+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=:
2026-08-18T01:44:26.231+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= Hà
2026-08-18T01:44:26.254+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content= Nội
2026-08-18T01:44:26.262+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content=.


2026-08-18T01:44:26.281+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=Đ
2026-08-18T01:44:26.285+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content=ánh
2026-08-18T01:44:26.303+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content= giá
2026-08-18T01:44:26.318+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= sơ
2026-08-18T01:44:26.327+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= bộ
2026-08-18T01:44:26.349+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=-
2026-08-18T01:44:26.363+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= M
2026-08-18T01:44:26.375+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=ức
2026-08-18T01:44:26.396+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= độ
2026-08-18T01:44:26.400+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=:
2026-08-18T01:44:26.404+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= nghi
2026-08-18T01:44:26.419+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=êm
2026-08-18T01:44:26.432+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=6, content= trọng
2026-08-18T01:44:26.444+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= ti
2026-08-18T01:44:26.451+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=ềm
2026-08-18T01:44:26.469+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=ẩn
2026-08-18T01:44:26.483+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= (
2026-08-18T01:44:26.516+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=kh
2026-08-18T01:44:26.517+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=ả
2026-08-18T01:44:26.531+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= năng
2026-08-18T01:44:26.534+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= có
2026-08-18T01:44:26.550+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=7, content= thương
2026-08-18T01:44:26.560+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= tích
2026-08-18T01:44:26.582+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= và
2026-08-18T01:44:26.596+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= h
2026-08-18T01:44:26.632+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=ư
2026-08-18T01:44:26.636+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content= h
2026-08-18T01:44:26.666+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content=ỏng
2026-08-18T01:44:26.667+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= hàng
2026-08-18T01:44:26.679+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=/
2026-08-18T01:44:26.699+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=xe
2026-08-18T01:44:26.702+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content=).

2026-08-18T01:44:26.731+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=-
2026-08-18T01:44:26.735+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= Th
2026-08-18T01:44:26.763+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content=ông
2026-08-18T01:44:26.772+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content= tin
2026-08-18T01:44:26.796+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= hiện
2026-08-18T01:44:26.798+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= có
2026-08-18T01:44:26.803+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=4, content= còn
2026-08-18T01:44:26.817+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=6, content= thiếu
2026-08-18T01:44:26.846+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=:
2026-08-18T01:44:26.847+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= thời
2026-08-18T01:44:26.857+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= gian
2026-08-18T01:44:26.898+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=,
2026-08-18T01:44:26.916+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=5, content= tình
2026-08-18T01:44:26.925+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=6, content= trạng
2026-08-18T01:44:26.932+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= lá
2026-08-18T01:44:26.935+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=1, content=i
2026-08-18T01:44:26.943+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content= xe
2026-08-18T01:44:26.959+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=2, content=/h
2026-08-18T01:44:26.963+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=3, content=ành
2026-08-18T01:44:26.988+07:00 DEBUG 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : Streaming chunk received. chunkLength=6, content= khách
2026-08-18T01:44:27.067+07:00  INFO 2576 --- [incident] [andler-thread-0] c.e.i.c.IncidentStreamController         : AI streaming response completed successfully
```