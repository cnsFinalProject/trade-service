package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.trade.dto.openbanking.RegistrationPurpose;
import com.br.trade.repository.OpenBankingUserTokenRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** API-TR-11을 주소부터 DB까지 확인한다. 모의 오픈뱅킹은 실제 HTTP를 받는 가짜 서버이고, 응답 모양은 INT-OB-04와 같다. */
@SpringBootTest(properties = {"SERVICE_TOKEN=test-service-token", "br.openbanking.api-key=fake-test-key-0000"})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AccountServiceTest {

    private static final long USER_ID = 7L;
    private static final String NAME = "가짜이름";
    private static final String USER_SEQ_NO = "1100000001";
    private static final String FINTECH_USE_NUM = "FAKE-FINTECH-NUM-1";
    private static final String MASKED_NUMBER = "-***-***001";

    private static final String NO_ACCOUNT = "{\"rsp_code\":\"A0002\",\"rsp_message\":\"참가은행 오류입니다.\",\"bank_rsp_code\":\"404\"}";
    private static final String MAINTENANCE = "{\"rsp_code\":\"A0002\",\"rsp_message\":\"참가은행 오류입니다.\"}";
    private static final String NOT_FOUND = "{\"rsp_code\":\"A0999\",\"rsp_message\":\"사용자를 찾을 수 없습니다.\"}";

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    private record Answer(int status, String body, long delayMillis) {
    }

    private static HttpServer openBanking;
    /** 은행 코드마다 정해 둔 답. */
    private static final Map<String, Answer> answers = new ConcurrentHashMap<>();
    /** 받은 요청: "메서드 주소 키 본문". */
    private static final List<String> calls = new CopyOnWriteArrayList<>();

    @Autowired
    MockMvc mockMvc;
    @Autowired
    OpenBankingUserTokenRepository repository;
    @Autowired
    TransactionTemplate transactionTemplate;

    @BeforeAll
    static void startServer() throws IOException {
        openBanking = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        openBanking.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        openBanking.createContext("/", AccountServiceTest::answer);
        openBanking.start();
    }

    @AfterAll
    static void stopServer() {
        openBanking.stop(0);
    }

    @DynamicPropertySource
    static void baseUrl(DynamicPropertyRegistry registry) {
        registry.add("br.openbanking.base-url", () -> "http://127.0.0.1:" + openBanking.getAddress().getPort());
    }

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        calls.clear();
        answers.put("901", new Answer(200, linkedBody("901"), 0));
        answers.put("902", new Answer(200, linkedBody("902"), 0));
    }

    @AfterEach
    void 계좌_정보와_사용자_번호는_어떤_경우에도_로그에_남지_않는다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain(NAME, USER_SEQ_NO, FINTECH_USE_NUM, MASKED_NUMBER);
    }

    @Test
    void 변경이면_은행_A와_B를_차례로_연결하고_등록됨으로_답한다() throws Exception {
        link();

        expectRegistered(start(RegistrationPurpose.CHANGE));

        assertThat(calls).containsExactly(request("901"), request("902"));
    }

    @Test
    void 변경을_두_번_불러도_같은_응답이다() throws Exception {
        link();

        expectRegistered(start(RegistrationPurpose.CHANGE));
        expectRegistered(start(RegistrationPurpose.CHANGE));
    }

    @ParameterizedTest
    @CsvSource({"901", "902"})
    void 한_은행에_등록할_계좌가_없으면_건너뛰고_다른_은행은_연결한다(String bankCode, CapturedOutput output) throws Exception {
        link();
        answers.put(bankCode, new Answer(200, NO_ACCOUNT, 0));

        expectRegistered(start(RegistrationPurpose.CHANGE));

        assertThat(calls).containsExactly(request("901"), request("902"));
        assertThat(output).contains("건너뜀 userId=7 bank=" + bankCode);
    }

    @Test
    void 두_은행_모두_등록할_계좌가_없어도_등록됨으로_답한다() throws Exception {
        link();
        answers.put("901", new Answer(200, NO_ACCOUNT, 0));
        answers.put("902", new Answer(200, NO_ACCOUNT, 0));

        expectRegistered(start(RegistrationPurpose.CHANGE));

        assertThat(calls).hasSize(2);
    }

    @ParameterizedTest(name = "{0} {1} {2}ms")
    @CsvSource(delimiter = '|', value = {
            "200 | " + MAINTENANCE + " | 0",
            "200 | {\"rsp_code\":\"A0000\"} | 3000", // 성공이어도 2초 제한을 넘김
            "200 | {깨진 본문                  | 0",
            "500 | ''                          | 0",
            "503 | ''                          | 0"})
    void 은행_점검이거나_오픈뱅킹이_안_되면_503이다(int httpStatus, String body, long delayMillis) throws Exception {
        link();
        answers.put("901", new Answer(httpStatus, body, delayMillis));

        start(RegistrationPurpose.CHANGE).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));

        assertThat(calls).containsExactly(request("901")); // 다시 보내지 않는다
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(delimiter = '|', value = {
            "200 | " + NOT_FOUND,
            "200 | {}",
            "400 | {\"rsp_message\":\"요청 본문이 올바르지 않습니다.\"}",
            "401 | {}"})
    void 오픈뱅킹이_요청을_거절하면_500이다(int httpStatus, String body, CapturedOutput output) throws Exception {
        link();
        answers.put("901", new Answer(httpStatus, body, 0));

        start(RegistrationPurpose.CHANGE).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));

        assertThat(output).containsPattern("ERROR.*INT-OB-04");
    }

    @Test
    void 둘째_은행이_실패하면_503이고_다시_부르면_끝난다() throws Exception {
        link();
        answers.put("902", new Answer(503, "", 0));
        start(RegistrationPurpose.CHANGE).andExpect(status().isServiceUnavailable());

        answers.put("902", new Answer(200, linkedBody("902"), 0));
        expectRegistered(start(RegistrationPurpose.CHANGE));

        assertThat(calls).containsExactly(request("901"), request("902"), request("901"), request("902"));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(RegistrationPurpose.class)
    void 짝이_없으면_오픈뱅킹을_부르지_않고_등록됨으로_답한다(RegistrationPurpose purpose) throws Exception {
        expectRegistered(start(purpose));

        assertThat(calls).isEmpty();
        assertThat(repository.count()).isZero();
    }

    @Test
    void 가입은_짝이_있어도_오픈뱅킹을_부르지_않는다() throws Exception {
        link();

        expectRegistered(start(RegistrationPurpose.SIGNUP));

        assertThat(calls).isEmpty();
    }

    private ResultActions start(RegistrationPurpose purpose) throws Exception {
        return mockMvc.perform(post("/api/v1/openbanking/registrations")
                .header("X-User-Id", String.valueOf(USER_ID))
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"purpose\":\"" + purpose + "\"}"));
    }

    private static void expectRegistered(ResultActions result) throws Exception {
        result.andExpect(status().isCreated())
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$.mode").value("MOCK"))
                .andExpect(jsonPath("$.registered").value(true))
                .andExpect(jsonPath("$.authorizeUrl").isEmpty())
                .andExpect(jsonPath("$.state").isEmpty())
                .andExpect(jsonPath("$.expiresAt").isEmpty());
    }

    private void link() {
        transactionTemplate.executeWithoutResult(
                status -> repository.insertIfAbsent(USER_ID, USER_SEQ_NO, "SVC:trade-service"));
    }

    private static String request(String bankCode) {
        return "POST /mock/accounts fake-test-key-0000 {\"user_seq_no\":\"" + USER_SEQ_NO
                + "\",\"bank_code_std\":\"" + bankCode + "\"}";
    }

    private static String linkedBody(String bankCode) {
        return """
                {"rsp_code":"A0000","rsp_message":"","fintech_use_num":"%s","bank_code_std":"%s",
                 "account_num_masked":"%s","account_holder_name":"%s"}
                """.formatted(FINTECH_USE_NUM, bankCode, bankCode + MASKED_NUMBER, NAME);
    }

    private static void answer(HttpExchange exchange) throws IOException {
        String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        calls.add(exchange.getRequestMethod() + " " + exchange.getRequestURI() + " "
                + exchange.getRequestHeaders().getFirst("X-API-Key") + " " + request);
        Answer answer = answers.get(request.contains("\"901\"") ? "901" : "902");
        try {
            Thread.sleep(answer.delayMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
