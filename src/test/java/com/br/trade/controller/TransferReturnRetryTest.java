package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.event.OutboxRelay;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.repository.TransferStepRepository;
import com.br.trade.service.TransferResultService;
import com.sun.net.httpserver.HttpServer;
import feign.RequestInterceptor;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-08을 주소부터 DB까지 확인한다. user는 오류 변환까지 보려고 실제 HTTP로 답하는 가짜 서버를 쓴다. */
@SpringBootTest(properties = "SERVICE_TOKEN=test-service-token")
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class TransferReturnRetryTest {

    private static final long SENDER_ID = 7L;
    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    /** 송금에 저장된, 처음 출금한 계좌 */
    private static final String FIRST_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    /** 보낸 사람의 지금 주계좌 */
    private static final String PRIMARY_FINTECH = "120202699999999999999903";
    private static final String PRIMARY_ACCOUNT =
            "{\"fintechUseNum\":\"" + PRIMARY_FINTECH + "\",\"bankCode\":\"902\",\"holderName\":\"" + SENDER_NAME + "\"}";
    private static final String OLD_STEPS = "WITHDRAW 1 SUCCEEDED, DEPOSIT 1 REJECTED, RETURN 1 REJECTED";
    private static final TransferAnswer SUCCESS = received("A0000", "000");
    private static final TransferAnswer REJECTED = received("A0002", "423");

    private static final HttpServer userServer = startUserServer();
    private static final AtomicInteger userCalls = new AtomicInteger();
    private static final AtomicInteger userCallsInTransaction = new AtomicInteger();
    private static volatile String userPath;
    private static volatile int userStatus;
    private static volatile String userBody;
    /** user가 답하기 전에 할 일 */
    private static volatile Runnable beforeUserAnswer;

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TransferResultService resultService;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    OpenBankingClient openBankingClient;
    /** 가짜 EVT-03이 로컬 Compose의 Kafka로 나가지 않게 막는다. */
    @MockitoBean
    OutboxRelay outboxRelay;
    @MockitoSpyBean(name = "applicationTaskExecutor")
    ThreadPoolTaskExecutor taskExecutor;

    private long transferId;

    /** Feign을 부르는 스레드에서 돌아, user를 부르는 때의 트랜잭션을 볼 수 있다. */
    @TestConfiguration
    static class TransactionCheck {
        @Bean
        RequestInterceptor transactionCheckInterceptor() {
            return template -> {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    userCallsInTransaction.incrementAndGet();
                }
            };
        }
    }

    @DynamicPropertySource
    static void userBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("br.user.base-url", () -> "http://127.0.0.1:" + userServer.getAddress().getPort());
    }

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM tb_rmt_stp_d").update();
        jdbcClient.sql("DELETE FROM tb_rmt_t").update();
        jdbcClient.sql("DELETE FROM tb_otbx_evt_t").update();
        jdbcClient.sql("ALTER SEQUENCE sq_bank_dlng_id RESTART WITH 1").update();
        userCalls.set(0);
        userCallsInTransaction.set(0);
        userStatus = 200;
        userBody = PRIMARY_ACCOUNT;
        beforeUserAnswer = () -> { };
        transferId = heldTransfer();
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없고_user는_트랜잭션_밖에서_부른다(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(SENDER_NAME, RECEIVER_NAME, FIRST_FINTECH, RECEIVER_FINTECH, PRIMARY_FINTECH);
        assertThat(userCallsInTransaction).hasValue(0);
    }

    @AfterAll
    static void stopServer() {
        userServer.stop(0);
    }

    @Test
    void 은행이_답하기_전에_202로_답하고_지금_주계좌로_보낼_둘째_반환이_커밋돼_있다(CapturedOutput output) throws Exception {
        CountDownLatch bankCalled = new CountDownLatch(1);
        CountDownLatch bankMayAnswer = new CountDownLatch(1);
        List<String> seenByBank = new ArrayList<>();
        when(openBankingClient.returnToSender(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(call -> {
                    seenByBank.add("트랜잭션 " + TransactionSynchronizationManager.isActualTransactionActive());
                    seenByBank.add(state()); // 트랜잭션이 없어 커밋된 것만 보인다
                    bankCalled.countDown();
                    assertThat(bankMayAnswer.await(30, TimeUnit.SECONDS)).isTrue();
                    return SUCCESS;
                });
        List<Map<String, Object>> oldSteps = steps();

        try {
            retry().andExpect(status().isAccepted()).andExpect(content().string(""));
            assertThat(bankCalled.await(30, TimeUnit.SECONDS)).isTrue();

            String accepted = "UNKNOWN null | " + OLD_STEPS + ", RETURN 2 REQUESTED";
            assertThat(state()).isEqualTo(accepted);
            assertThat(seenByBank).containsExactly("트랜잭션 false", accepted);
            assertThat(eventCount()).isZero();
        } finally {
            bankMayAnswer.countDown();
        }

        TransferStep returned = awaitReturn(2);
        assertThat(state()).isEqualTo("FAILED DEPOSIT_REJECTED_RETURNED | " + OLD_STEPS + ", RETURN 2 SUCCEEDED");
        assertThat(returned.getFintechUseNum()).isEqualTo(PRIMARY_FINTECH);
        assertThat(returned.getAmount()).isEqualTo(1000);
        assertThat(returned.getBankTranId()).isEqualTo("M202612345U000000001");
        verify(openBankingClient).returnToSender(returned.getBankTranId(), returned.getRequestedAt(), transferId,
                PRIMARY_FINTECH, 1000, SENDER_ID, SENDER_NAME, null);
        verifyNoMoreInteractions(openBankingClient);
        assertThat(userPath).isEqualTo("/internal/users/7/transfer-account");
        // P5: 옛 단계와 송금에 저장된 계좌는 그대로다
        assertThat(steps().subList(0, 3)).isEqualTo(oldSteps);
        assertThat(jdbcClient.sql("SELECT tkmny_fntc_utztn_no FROM tb_rmt_t").query(String.class).single())
                .isEqualTo(FIRST_FINTECH);
        assertThat(output.getAll()).containsPattern("INFO .*transferId=" + transferId + " .*operatorId=3");
    }

    @ParameterizedTest(name = "{0} {1} + {2} → {3}, {4}")
    @CsvSource(nullValues = "null", value = {
            "RECEIVED, A0000, 000, FAILED DEPOSIT_REJECTED_RETURNED, SUCCEEDED, 1",
            "RECEIVED, A0002, 423, RETURN_HELD null, REJECTED, 0",
            "NO_RESPONSE, null, null, UNKNOWN null, UNKNOWN, 0",
            "RECEIVED, A0002, 143, REQUESTED null, REJECTED, 0",
            "NOT_SENT, null, null, REQUESTED null, REJECTED, 0"})
    void 은행_결과마다_단계와_송금_상태를_저장하고_끝났을_때만_한_번_알린다(TransferDelivery delivery, String rspCode,
            String bankRspCode, String transfer, String step, long events, CapturedOutput output) throws Exception {
        bankAnswers(new TransferAnswer(delivery, rspCode, bankRspCode, "20261230103001456"));

        retry().andExpect(status().isAccepted());

        awaitReturn(2);
        assertThat(state()).isEqualTo(transfer + " | " + OLD_STEPS + ", RETURN 2 " + step);
        assertThat(eventCount()).isEqualTo(events);
        if (events == 1) {
            assertThat(jdbcClient.sql("SELECT CONCAT(evt_type_cd, ' ', telgm_cn) FROM tb_otbx_evt_t")
                    .query(String.class).single())
                    .startsWith("transfer-result ").contains("\"FAILED\"", "\"DEPOSIT_REJECTED_RETURNED\"");
        }
        if (transfer.startsWith("RETURN_HELD")) {
            assertThat(output.getAll()).containsPattern("ERROR .*TransferResultService .*transferId=" + transferId);
        }
        verifySent(1);
    }

    @Test
    void 또_거절된_뒤_다시_부르면_셋째_반환을_보낸다() throws Exception {
        bankAnswers(REJECTED);
        retry().andExpect(status().isAccepted());
        awaitReturn(2);
        bankAnswers(SUCCESS);

        retry().andExpect(status().isAccepted());

        awaitReturn(3);
        assertThat(state()).isEqualTo(
                "FAILED DEPOSIT_REJECTED_RETURNED | " + OLD_STEPS + ", RETURN 2 REJECTED, RETURN 3 SUCCEEDED");
        assertThat(eventCount()).isEqualTo(1);
        verifySent(2);
    }

    @Test
    void 동시에_10번_불러도_한_번만_접수하고_한_번만_보낸다() throws Exception {
        bankAnswers(SUCCESS);
        // 10개가 모두 첫 확인을 지나 user까지 온 뒤에 답해, 저장에서 겹치게 한다
        CountDownLatch allAsked = new CountDownLatch(10);
        beforeUserAnswer = () -> {
            allAsked.countDown();
            awaitLatch(allAsked);
        };
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService callers = Executors.newFixedThreadPool(10)) {
            List<Future<Integer>> calls = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                calls.add(callers.submit(() -> retry().andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> call : calls) {
                statuses.add(call.get(30, TimeUnit.SECONDS));
            }
        }

        assertThat(userCalls).hasValue(10);
        assertThat(statuses).containsOnly(202, 409).filteredOn(status -> status == 202).hasSize(1);
        awaitReturn(2);
        assertThat(state()).isEqualTo("FAILED DEPOSIT_REJECTED_RETURNED | " + OLD_STEPS + ", RETURN 2 SUCCEEDED");
        verifySent(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"REQUESTED", "SUCCEEDED", "FAILED", "UNKNOWN"})
    void 반환_보류가_아니면_409이고_지금_상태를_주고_user를_부르지_않는다(String current) throws Exception {
        jdbcClient.sql("UPDATE tb_rmt_t SET stts_cd = ?").param(current).update();

        retry().andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details.status").value(current));

        assertNothingChanged(current);
        assertThat(userCalls).hasValue(0);
    }

    @Test
    void 없는_송금도_409이고_details가_비어_있고_user를_부르지_않는다() throws Exception {
        mockMvc.perform(request(transferId + 1, "{\"operatorId\": 3}")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details").isEmpty());

        assertNothingChanged("RETURN_HELD");
        assertThat(userCalls).hasValue(0);
    }

    @Test
    void user를_부르는_사이_다른_요청이_먼저_접수하면_409이고_반환이_늘지_않는다() throws Exception {
        beforeUserAnswer = () -> resultService.acceptReturnRetry(transferId, PRIMARY_FINTECH);

        retry().andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details.status").value("UNKNOWN"));

        assertThat(state()).isEqualTo("UNKNOWN null | " + OLD_STEPS + ", RETURN 2 REQUESTED"); // 먼저 접수한 것
        verifyNoInteractions(openBankingClient);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource(delimiter = '|', value = {
            "500 | {\"code\":\"INTERNAL_ERROR\",\"message\":\"가짜\"} | UPSTREAM_UNAVAILABLE",
            "400 | {\"code\":\"VALIDATION_FAILED\",\"message\":\"가짜\"} | VALIDATION_FAILED",
            "403 | {\"code\":\"FORBIDDEN\",\"message\":\"가짜\"} | FORBIDDEN",
            "404 | {\"code\":\"MEMBER_NOT_FOUND\",\"message\":\"가짜\"} | MEMBER_NOT_FOUND",
            "409 | {\"code\":\"INVALID_STATE\",\"message\":\"가짜\"} | INVALID_STATE",
            "404 | 오류 모양이 아닌 본문 | INTERNAL_ERROR",
            "200 | {\"fintechUseNum\":\"120202699999999999999903\", 깨진 본문 | Exception",
            "200 | '' | ''",
            "200 | {} | 핀테크이용번호",
            "200 | {\"fintechUseNum\":\"\"} | 핀테크이용번호",
            "200 | {\"fintechUseNum\":\"                        \"} | 핀테크이용번호",
            "200 | {\"fintechUseNum\":\"12020269999999999999990\"} | 핀테크이용번호",
            "200 | {\"fintechUseNum\":\"1202026999999999999999011\"} | 핀테크이용번호"})
    void 주계좌를_받지_못하면_이유와_상관없이_503이고_아무것도_바꾸지_않는다(int status, String body, String logged,
                                                    CapturedOutput output) throws Exception {
        userStatus = status;
        userBody = body;

        assertUnavailable();
        assertThat(output.getAll()).containsPattern("WARN .*TransferReturnRetryService .*transferId=" + transferId
                + " operatorId=3 .*" + logged);
    }

    @Test
    void user가_2초_안에_답하지_않아도_503이고_아무것도_바꾸지_않는다() throws Exception {
        CountDownLatch answered = new CountDownLatch(1);
        beforeUserAnswer = () -> awaitLatch(answered);
        try {
            assertUnavailable();
        } finally {
            answered.countDown();
        }
    }

    @Test
    void 은행에_보내는_일을_맡기지_못해도_202이고_단계는_REQUESTED로_남는다(CapturedOutput output) throws Exception {
        doThrow(new TaskRejectedException("가짜 거절")).when(taskExecutor).execute(any());

        mockMvc.perform(request(transferId, "{\"operatorId\": 3}").header("X-User-Id", "5").header("X-User-Role", "ADMIN"))
                .andExpect(status().isAccepted());

        assertThat(state()).isEqualTo("UNKNOWN null | " + OLD_STEPS + ", RETURN 2 REQUESTED");
        assertThat(jdbcClient.sql("SELECT last_mdfr_id FROM tb_rmt_t").query(String.class).single()).isEqualTo("OPTR:5");
        verifyNoInteractions(openBankingClient);
        assertThat(output.getAll()).containsPattern(
                "ERROR .*TransferReturnRetryService .*transferId=" + transferId + " .*TaskRejectedException");
    }

    @Test
    void 반환_단계를_저장하지_못하면_송금도_반환_보류로_되돌려진다() throws Exception {
        // 이미 있는 거래번호가 나오게 해 유일 제약에 걸리게 한다
        jdbcClient.sql("ALTER SEQUENCE sq_bank_dlng_id RESTART WITH 900000001").update();

        retry().andExpect(status().isInternalServerError());

        assertNothingChanged("RETURN_HELD");
    }

    @ParameterizedTest
    @CsvSource({"true, OPTR:5", "false, SVC:trade-service"})
    void 반환을_등록한_사람은_헤더가_있으면_운영자이고_은행_결과를_저장한_것은_서비스다(boolean byOperator, String createdBy)
            throws Exception {
        bankAnswers(SUCCESS);
        MockHttpServletRequestBuilder request = request(transferId, "{\"operatorId\": 3}");
        if (byOperator) {
            request.header("X-User-Id", "5").header("X-User-Role", "ADMIN");
        }

        mockMvc.perform(request).andExpect(status().isAccepted());

        TransferStep returned = awaitReturn(2);
        assertThat(returned.getCreatedBy()).isEqualTo(createdBy);
        assertThat(returned.getUpdatedBy()).isEqualTo("SVC:trade-service");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"operatorId\": null}", "{\"operatorId\": 0}", "{\"operatorId\": -1}", ""})
    void 운영자_번호가_없거나_1보다_작으면_400이다(String body) throws Exception {
        mockMvc.perform(request(transferId, body)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        assertNothingChanged("RETURN_HELD");
        assertThat(userCalls).hasValue(0);
    }

    @Test
    void 서비스_토큰이_없으면_401이다() throws Exception {
        mockMvc.perform(post("/internal/transfers/{id}/return-retry", transferId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"operatorId\": 3}"))
                .andExpect(status().isUnauthorized());

        assertNothingChanged("RETURN_HELD");
    }

    private ResultActions retry() throws Exception {
        return mockMvc.perform(request(transferId, "{\"operatorId\": 3}"));
    }

    private static MockHttpServletRequestBuilder request(long transferId, String body) {
        return post("/internal/transfers/{id}/return-retry", transferId)
                .contentType(MediaType.APPLICATION_JSON).content(body).header("X-Service-Token", "test-service-token");
    }

    private void assertUnavailable() throws Exception {
        retry().andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
        assertNothingChanged("RETURN_HELD");
        assertThat(userCalls).hasValue(1);
    }

    private void assertNothingChanged(String transferStatus) {
        assertThat(state()).isEqualTo(transferStatus + " null | " + OLD_STEPS);
        assertThat(eventCount()).isZero();
        verifyNoInteractions(openBankingClient);
    }

    private void bankAnswers(TransferAnswer answer) {
        when(openBankingClient.returnToSender(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenReturn(answer);
    }

    private void verifySent(int returns) {
        verify(openBankingClient, times(returns))
                .returnToSender(any(), any(), eq(transferId), eq(PRIMARY_FINTECH), eq(1000L), eq(SENDER_ID), any(), isNull());
        verifyNoMoreInteractions(openBankingClient);
    }

    /** 다른 스레드가 은행 결과를 저장할 때까지 기다린다. */
    private TransferStep awaitReturn(int seq) {
        return await().atMost(30, TimeUnit.SECONDS).until(
                () -> stepRepository.findAll().stream()
                        .filter(step -> step.getType().name().equals("RETURN") && step.getSeq() == seq)
                        .findFirst().orElse(null),
                step -> step != null && step.getStatus() != TransferStepStatus.REQUESTED);
    }

    /** 송금 1줄의 상태 · 실패 코드와 단계들의 종류 · 차례 · 상태. */
    private String state() {
        return jdbcClient.sql("""
                SELECT CONCAT(t.stts_cd, ' ', IFNULL(t.fail_cd, 'null'), ' | ',
                              GROUP_CONCAT(s.stp_type_cd, ' ', s.stp_seq, ' ', s.stts_cd ORDER BY s.sn SEPARATOR ', '))
                  FROM tb_rmt_t t JOIN tb_rmt_stp_d s ON s.rmt_sn = t.sn GROUP BY t.sn""").query(String.class).single();
    }

    private List<Map<String, Object>> steps() {
        return jdbcClient.sql("SELECT * FROM tb_rmt_stp_d ORDER BY sn").query().listOfRows();
    }

    private long eventCount() {
        return jdbcClient.sql("SELECT COUNT(*) FROM tb_otbx_evt_t").query(Long.class).single();
    }

    /** 출금 성공 · 입금 거절 · 반환 거절로 멈춘 대여 송금. */
    private long heldTransfer() {
        jdbcClient.sql("""
                INSERT INTO tb_rmt_t (dmnd_no, idem_key, ctrt_sn, doc_no, prps_cd, sndr_mbr_sn, addrse_mbr_sn, sndr_nm,
                                      addrse_nm, tkmny_fntc_utztn_no, dpst_fntc_utztn_no, amt, schdl_cn, stts_cd, dmnd_dt)
                VALUES ('T-1', 'key-1', 10, 'L-10', 'DISBURSE', ?, 8, ?, ?, ?, ?, 1000, '[{}]', 'RETURN_HELD', NOW(3))""")
                .params(SENDER_ID, SENDER_NAME, RECEIVER_NAME, FIRST_FINTECH, RECEIVER_FINTECH).update();
        long id = jdbcClient.sql("SELECT sn FROM tb_rmt_t").query(Long.class).single();
        jdbcClient.sql("""
                INSERT INTO tb_rmt_stp_d (rmt_sn, stp_type_cd, stp_seq, bank_dlng_id, fntc_utztn_no, amt, stts_cd, dmnd_dt, cmptn_dt)
                VALUES (:id, 'WITHDRAW', 1, 'M202612345U900000001', :sender, 1000, 'SUCCEEDED', NOW(3), NOW(3)),
                       (:id, 'DEPOSIT', 1, 'M202612345U900000002', :receiver, 1000, 'REJECTED', NOW(3), NULL),
                       (:id, 'RETURN', 1, 'M202612345U900000003', :sender, 1000, 'REJECTED', NOW(3), NULL)""")
                .param("id", id).param("sender", FIRST_FINTECH).param("receiver", RECEIVER_FINTECH).update();
        return id;
    }

    private static TransferAnswer received(String rspCode, String bankRspCode) {
        return new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, "20261230103001456");
    }

    private static HttpServer startUserServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(task -> {
                Thread thread = new Thread(task);
                thread.setDaemon(true);
                return thread;
            }));
            server.createContext("/", exchange -> {
                userCalls.incrementAndGet();
                userPath = exchange.getRequestURI().getPath();
                byte[] body = userBody.getBytes(StandardCharsets.UTF_8);
                beforeUserAnswer.run();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(userStatus, body.length == 0 ? -1 : body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
