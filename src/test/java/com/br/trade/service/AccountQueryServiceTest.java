package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.trade.entity.OpenBankingTokenStatus;
import com.br.trade.entity.OpenBankingUserToken;
import com.br.trade.repository.OpenBankingUserTokenRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.exception.LockAcquisitionException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-01을 주소부터 DB까지 확인한다. user · 모의 오픈뱅킹은 실제 HTTP를 받는 가짜 서버다(Feign은 MockRestServiceServer로 못 막는다). */
@SpringBootTest(properties = {"SERVICE_TOKEN=test-service-token", "br.openbanking.api-key=fake-test-key-0000"})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AccountQueryServiceTest {

    private static final long USER_ID = 7L;
    private static final String NAME = "가짜이름";
    private static final String USER_SEQ_NO = "1100000001";
    private static final String FINTECH_USE_NUM = "FAKE-FINTECH-NUM-1";
    private static final String MASKED_NUMBER = "901-***-***001";

    private static final String LOOKUP_OK = "{\"rsp_code\":\"A0000\",\"user_seq_no\":\"" + USER_SEQ_NO + "\"}";
    private static final String LOOKUP_NOT_FOUND = "{\"rsp_code\":\"A0999\",\"rsp_message\":\"없음\"}";
    private static final String USER_ME_OK = """
            {"rsp_code":"A0000","user_seq_no":"%s","user_name":"%s","res_cnt":"1","res_list":[
              {"fintech_use_num":"%s","bank_code_std":"901","bank_name":"가짜은행",
               "account_num_masked":"%s","account_holder_name":"%s"}]}
            """.formatted(USER_SEQ_NO, NAME, FINTECH_USE_NUM, MASKED_NUMBER, NAME);

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    private static final StubServer user = new StubServer();
    private static final StubServer openBanking = new StubServer();

    @Autowired
    MockMvc mockMvc;
    @MockitoSpyBean
    OpenBankingUserTokenRepository repository;
    @Autowired
    TransactionTemplate transactionTemplate;

    @DynamicPropertySource
    static void baseUrls(DynamicPropertyRegistry registry) {
        registry.add("br.user.base-url", user::baseUrl);
        registry.add("br.openbanking.base-url", openBanking::baseUrl);
    }

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        user.reset("/internal/users/", 200, summary("PENDING"));
        openBanking.reset("/mock/users/lookup", 200, LOOKUP_OK);
        openBanking.add("/v2.0/user/me", 200, USER_ME_OK);
    }

    @AfterEach
    void 실명과_계좌_정보는_어떤_경우에도_로그에_남지_않는다(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(NAME)
                .doesNotContain(USER_SEQ_NO)
                .doesNotContain(FINTECH_USE_NUM)
                .doesNotContain(MASKED_NUMBER);
    }

    @AfterAll
    static void stopServers() {
        user.stop();
        openBanking.stop();
    }

    @Test
    void 짝이_있으면_등록_계좌를_명세_칸으로_바꿔_준다() throws Exception {
        link(USER_ID);

        call(USER_ID).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].length()").value(7))
                .andExpect(jsonPath("$.items[0].accountRef").value(AccountQueryService.accountRef(FINTECH_USE_NUM)))
                .andExpect(jsonPath("$.items[0].bankCode").value("901"))
                .andExpect(jsonPath("$.items[0].bankName").value("가짜은행"))
                .andExpect(jsonPath("$.items[0].productName").value("가짜은행 입출금"))
                .andExpect(jsonPath("$.items[0].maskedNumber").value(MASKED_NUMBER))
                .andExpect(jsonPath("$.items[0].holderName").value(NAME))
                .andExpect(jsonPath("$.items[0].fintechUseNum").value(FINTECH_USE_NUM));
        assertThat(user.calls("/internal/users/")).isEqualTo(1);
        assertThat(openBanking.calls("/mock/users/lookup")).isZero();
        assertThat(openBanking.lastQuery).isEqualTo("user_seq_no=" + USER_SEQ_NO);
    }

    @Test
    void accountRef는_핀테크이용번호_SHA_256_앞_20자리라_같은_계좌면_늘_같다() {
        // echo -n 'FAKE-FINTECH-NUM-1' | shasum -a 256 으로 따로 구한 값
        assertThat(AccountQueryService.accountRef(FINTECH_USE_NUM)).isEqualTo("acc_d7bdbe12b96f20556ed1");
        assertThat(AccountQueryService.accountRef("FAKE-FINTECH-NUM-2"))
                .matches("acc_[0-9a-f]{20}")
                .isNotEqualTo(AccountQueryService.accountRef(FINTECH_USE_NUM));
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "ACTIVE"})
    void 짝이_없으면_만들어_저장하고_두_번째부터는_회원_상태만_다시_본다(String userStatus, CapturedOutput output) throws Exception {
        user.add("/internal/users/", 200, summary(userStatus));

        call(USER_ID).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
        call(USER_ID).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));

        OpenBankingUserToken saved = repository.findById(USER_ID).orElseThrow();
        assertThat(saved.getUserSeqNo()).isEqualTo(USER_SEQ_NO);
        assertThat(saved.getStatus()).isEqualTo(OpenBankingTokenStatus.LINKED);
        assertThat(user.calls("/internal/users/")).isEqualTo(2);
        assertThat(openBanking.calls("/mock/users/lookup")).isEqualTo(1);
        assertThat(openBanking.calls("/v2.0/user/me")).isEqualTo(2);
        assertThat(output).contains("짝 새로 만듦 userId=7", "짝 있음 userId=7", "userId=7 계좌 1개");
    }

    @Test
    void 짝의_등록자와_수정자는_요청한_회원이다() throws Exception {
        call(USER_ID).andExpect(status().isOk());

        OpenBankingUserToken byMember = repository.findById(USER_ID).orElseThrow();
        assertThat(byMember.getCreatedBy()).isEqualTo("MBR:7");
        assertThat(byMember.getUpdatedBy()).isEqualTo("MBR:7");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "abc", "8800002"})
    void 요청한_회원이_없거나_대상과_다르면_403이고_아무것도_부르거나_저장하지_않는다(String requesterId, CapturedOutput output)
            throws Exception {
        call(7700001L, requesterId, "USER").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(user.calls("/internal/users/")).isZero();
        assertThat(openBanking.calls("/mock/users/lookup")).isZero();
        assertThat(openBanking.calls("/v2.0/user/me")).isZero();
        assertThat(repository.count()).isZero();
        assertThat(output)
                .contains("X-User-Id " + (requesterId == null || requesterId.isEmpty() ? "없음" : "다름"))
                .doesNotContain("7700001", "8800002");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "ADMIN")
    void 역할이_회원이_아니면_번호가_같아도_403이고_아무것도_부르거나_저장하지_않는다(String role, CapturedOutput output)
            throws Exception {
        call(7700001L, "7700001", role).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(user.calls("/internal/users/")).isZero();
        assertThat(openBanking.calls("/mock/users/lookup")).isZero();
        assertThat(openBanking.calls("/v2.0/user/me")).isZero();
        assertThat(repository.count()).isZero();
        assertThat(output).contains("INT-TR-01 거절: 역할 다름").doesNotContain("7700001");
    }

    @Test
    void 이름으로_못_찾으면_빈_목록이고_짝을_저장하지_않는다() throws Exception {
        openBanking.add("/mock/users/lookup", 200, LOOKUP_NOT_FOUND);

        call(USER_ID).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

        assertThat(repository.count()).isZero();
        assertThat(openBanking.calls("/v2.0/user/me")).isZero();
    }

    @Test
    void 찾은_사용자가_이미_다른_회원과_묶여_있으면_빈_목록이고_옛_짝은_그대로다() throws Exception {
        link(99L);

        call(USER_ID).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());

        assertThat(repository.findAll()).extracting(OpenBankingUserToken::getUserId).containsExactly(99L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXPIRED", "SUSPENDED", "WITHDRAWN"})
    void 가입_중도_회원도_아닌_상태면_409이고_오픈뱅킹을_부르지_않는다(String userStatus) throws Exception {
        user.add("/internal/users/", 200, summary(userStatus));

        call(USER_ID).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details.status").value(userStatus));

        assertThat(openBanking.calls("/mock/users/lookup")).isZero();
        assertThat(repository.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"EXPIRED", "SUSPENDED", "WITHDRAWN"})
    void 짝이_이미_있어도_회원_상태가_맞지_않으면_409이고_오픈뱅킹을_부르지_않는다(String userStatus) throws Exception {
        link(USER_ID);
        user.add("/internal/users/", 200, summary(userStatus));

        call(USER_ID).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details.status").value(userStatus));

        assertThat(openBanking.calls("/mock/users/lookup")).isZero();
        assertThat(openBanking.calls("/v2.0/user/me")).isZero();
    }

    @Test
    void user가_안_되면_503() throws Exception {
        user.add("/internal/users/", 500, "{}");

        call(USER_ID).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
        assertThat(repository.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/mock/users/lookup", "/v2.0/user/me"})
    void 오픈뱅킹이_안_되면_503(String path) throws Exception {
        openBanking.add(path, 500, "{}");

        call(USER_ID).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }

    @Test
    void 등록_계좌_조회가_거절되면_500이고_계좌를_주지_않는다(CapturedOutput output) throws Exception {
        link(USER_ID);
        openBanking.add("/v2.0/user/me", 200, USER_ME_OK.replace("A0000", "A0999"));

        call(USER_ID).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.items").doesNotExist());
        assertThat(output).contains("오픈뱅킹 거절 user/me rsp_code=A0999");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"rsp_code\":\"A0000\",\"user_seq_no\":\"" + USER_SEQ_NO + "1\"}", // 11자
            "{\"rsp_code\":\"A0000\"}"})
    void 찾은_사용자_번호가_없거나_10자가_아니면_500이고_짝을_저장하지_않는다(String lookup) throws Exception {
        openBanking.add("/mock/users/lookup", 200, lookup);

        call(USER_ID).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));

        assertThat(repository.count()).isZero();
        assertThat(openBanking.calls("/v2.0/user/me")).isZero();
    }

    @Test
    void 처음_두_요청이_동시에_와도_둘_다_성공하고_짝은_하나다() throws Exception {
        // 둘 다 「짝 없음」을 보고 찾기까지 온 뒤에야 답해서 저장이 반드시 겹치게 한다
        openBanking.lookupBarrier = new CyclicBarrier(2);
        Callable<Integer> request = () -> call(USER_ID).andExpect(jsonPath("$.items.length()").value(1))
                .andReturn().getResponse().getStatus();

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            for (Future<Integer> result : executor.invokeAll(List.of(request, request))) {
                assertThat(result.get()).isEqualTo(200);
            }
        }

        assertThat(openBanking.calls("/mock/users/lookup")).isEqualTo(2);
        assertThat(repository.count()).isEqualTo(1);
    }

    @Test
    void 짝_저장에서_교착이_한_번_나면_저장만_다시_하고_계좌를_준다(CapturedOutput output) throws Exception {
        // 리포지토리는 인터페이스라 doCallRealMethod를 못 쓴다. spy의 기본 동작이 진짜 저장이다
        Answer<?> realSave = mockingDetails(repository).getMockCreationSettings().getDefaultAnswer();
        doThrow(lockFailure(1213)).doAnswer(realSave).when(repository).insertIfAbsent(anyLong(), any(), any());

        call(USER_ID).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));

        verify(repository, times(2)).insertIfAbsent(anyLong(), any(), any());
        assertThat(repository.count()).isEqualTo(1);
        assertThat(user.calls("/internal/users/")).isEqualTo(1);
        assertThat(openBanking.calls("/mock/users/lookup")).isEqualTo(1);
        assertThat(output.getAll()).containsOnlyOnce("교착이 남. 한 번 다시 저장함 userId=7");
    }

    @Test
    void 짝_저장에서_교착이_두_번_나면_더_되풀이하지_않고_500이다() throws Exception {
        doThrow(lockFailure(1213)).when(repository).insertIfAbsent(anyLong(), any(), any());

        call(USER_ID).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));

        verify(repository, times(2)).insertIfAbsent(anyLong(), any(), any());
        assertThat(openBanking.calls("/mock/users/lookup")).isEqualTo(1);
        assertThat(openBanking.calls("/v2.0/user/me")).isZero();
    }

    static List<DataAccessException> 교착이_아닌_DB_오류() {
        return List.of(lockFailure(1205), new DataIntegrityViolationException("가짜 제약 위반"));
    }

    @ParameterizedTest
    @MethodSource("교착이_아닌_DB_오류")
    void 교착이_아닌_DB_오류면_다시_저장하지_않는다(DataAccessException failure) throws Exception {
        doThrow(failure).when(repository).insertIfAbsent(anyLong(), any(), any());

        call(USER_ID).andExpect(status().isInternalServerError());

        verify(repository, times(1)).insertIfAbsent(anyLong(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "wrong-token"})
    void 서비스_토큰이_없거나_틀리면_401이고_아무것도_부르지_않는다(String token) throws Exception {
        var request = get("/internal/bank/accounts").param("userId", "7");
        if (!token.isEmpty()) {
            request.header("X-Service-Token", token);
        }

        mockMvc.perform(request).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertThat(user.calls("/internal/users/")).isZero();
    }

    @Test
    void userId가_없으면_400() throws Exception {
        mockMvc.perform(get("/internal/bank/accounts").header("X-Service-Token", "test-service-token"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    private ResultActions call(long userId) throws Exception {
        return call(userId, String.valueOf(userId), "USER");
    }

    private ResultActions call(long userId, String requesterId, String role) throws Exception {
        var request = get("/internal/bank/accounts").param("userId", String.valueOf(userId))
                .header("X-Service-Token", "test-service-token");
        if (requesterId != null) {
            request.header("X-User-Id", requesterId);
        }
        if (role != null) {
            request.header("X-User-Role", role);
        }
        return mockMvc.perform(request);
    }

    private void link(long userId) {
        transactionTemplate.executeWithoutResult(status -> repository.insertIfAbsent(userId, USER_SEQ_NO, "SVC:trade-service"));
    }

    /** 교착(1213)이 진짜 DB에서 오는 모양. Hibernate는 잠금 대기 시간 초과(1205)도 이 예외의 하위 종류로 바꾼다. */
    private static CannotAcquireLockException lockFailure(int errorCode) {
        SQLException cause = new SQLException("가짜 잠금 오류", "40001", errorCode);
        return new CannotAcquireLockException("가짜 잠금 오류", new LockAcquisitionException("가짜 잠금 오류", cause));
    }

    private static String summary(String userStatus) {
        return "{\"name\":\"" + NAME + "\",\"status\":\"" + userStatus + "\"}";
    }

    /** 주소 앞부분마다 정해 둔 답을 주고 부른 횟수를 센다. */
    private static final class StubServer {

        private record Answer(int status, String body, AtomicInteger calls) {
        }

        private final Map<String, Answer> answers = new ConcurrentHashMap<>();
        private final HttpServer server;
        volatile CyclicBarrier lookupBarrier;
        volatile String lastQuery;

        StubServer() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/", this::answer);
            server.start();
        }

        void reset(String path, int status, String body) {
            answers.clear();
            lookupBarrier = null;
            add(path, status, body);
        }

        void add(String path, int status, String body) {
            answers.put(path, new Answer(status, body, new AtomicInteger()));
        }

        int calls(String path) {
            return answers.get(path).calls().get();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void stop() {
            server.stop(0);
        }

        private void answer(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            Answer answer = answers.entrySet().stream().filter(e -> path.startsWith(e.getKey()))
                    .findFirst().orElseThrow().getValue();
            answer.calls().incrementAndGet();
            lastQuery = exchange.getRequestURI().getQuery();
            CyclicBarrier barrier = lookupBarrier;
            if (barrier != null && path.equals("/mock/users/lookup")) {
                try {
                    barrier.await(1, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IOException(e);
                }
            }
            byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(answer.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        }
    }
}
