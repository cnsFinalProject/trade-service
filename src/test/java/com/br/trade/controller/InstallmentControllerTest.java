package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.event.OutboxRelay;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferKind;
import com.br.trade.entity.TransferStatus;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** API-TR-03을 주소부터 DB · contract 호출까지 확인한다. 값의 규칙은 InstallmentQueryServiceTest가 본다. */
@SpringBootTest(properties = {"SERVICE_TOKEN=test-service-token", "spring.jpa.hibernate.ddl-auto=validate"})
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class InstallmentControllerTest {

    private static final long LENDER = 1L;
    private static final long BORROWER = 2L;
    private static final long STRANGER = 3L;
    private static final String LENDER_FINTECH = "120202699999999999999901";
    private static final String BORROWER_FINTECH = "120202699999999999999902";
    private static final String EMPTY = """
            {"principal": 0, "paid": 0, "remaining": 0, "installments": [], "pendingRepayment": null, "disbursedAt": null}
            """;

    private static final HttpServer contract = startContract();
    private static final AtomicInteger contractCalls = new AtomicInteger();
    /** 0이면 응답 제한(2초)이 지나도록 답하지 않는다 */
    private static volatile int contractStatus;
    private static volatile String contractBody;

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    MockMvc mockMvc;
    @Autowired
    InstallmentRepository installmentRepository;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    /** 가짜 이벤트가 로컬 Compose의 Kafka로 나가지 않게 막는다. */
    @MockitoBean
    OutboxRelay outboxRelay;

    @DynamicPropertySource
    static void contractBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("br.contract.base-url", () -> "http://127.0.0.1:" + contract.getAddress().getPort());
    }

    @BeforeEach
    void setUp() {
        transferRepository.deleteAllInBatch();
        installmentRepository.deleteAllInBatch();
        contractCalls.set(0);
        contractStatus = 200;
        contractBody = "{\"isParty\":true,\"role\":\"LENDER\",\"status\":\"CONCLUDED\",\"disbursed\":false}";
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll()).doesNotContain("가짜보냄", "가짜받음", LENDER_FINTECH, BORROWER_FINTECH);
    }

    @AfterAll
    static void stopContract() {
        contract.stop(0);
    }

    @Test
    void 응답_칸이_명세와_똑같다() throws Exception {
        disburse();
        // 실행하는 날과 상관없이 값이 같게 아주 먼 날짜를 쓴다
        long paid = insertInstallment(1, 1, "1", "2020-01-31", 1000, "PAID");
        long superseded = insertInstallment(1, 2, "2", "2020-02-29", 2000, "SUPERSEDED");
        long next = insertInstallment(2, 1, "2-1", "2020-03-31", 500, "SCHEDULED");
        long last = insertInstallment(2, 2, "2-2", "2999-12-31", 1500, "SCHEDULED");
        save(TransferKind.REPAY, paid, 1000, true);
        long repaymentId = save(TransferKind.REPAY, next, 500, false);

        String expected = """
                {"principal": 3000, "paid": 1000, "remaining": 2000,
                 "installments": [
                   {"installmentId": %d, "label": "1", "dueDate": "2020-01-31", "amount": 1000, "status": "PAID",
                    "overdueDays": 0, "paidAt": "2026-12-29T03:00:01.234Z", "payable": false},%s
                   {"installmentId": %d, "label": "2-1", "dueDate": "2020-03-31", "amount": 500, "status": "SCHEDULED",
                    "overdueDays": 0, "paidAt": null, "payable": false},
                   {"installmentId": %d, "label": "2-2", "dueDate": "2999-12-31", "amount": 1500, "status": "SCHEDULED",
                    "overdueDays": 0, "paidAt": null, "payable": false}],
                 "pendingRepayment": {"transferId": %d, "transferNo": "T-TEST-3", "kind": "REPAY", "contractId": 10,
                    "installmentId": %d, "amount": 500, "status": "REQUESTED", "failureCode": null,
                    "failureMessage": null, "nextAction": "WAIT", "requestedAt": "2026-12-29T03:00:00Z",
                    "withdrawnAt": null, "depositedAt": null},
                 "disbursedAt": "2026-12-29T03:00:01.234Z"}
                """;
        call("10", BORROWER).andExpect(status().isOk())
                .andExpect(content().json(expected.formatted(paid, "", next, last, repaymentId, next),
                        JsonCompareMode.STRICT))
                .andExpect(jsonPath("$.receiptDocumentId").doesNotExist())
                .andExpect(jsonPath("$.installments[0].receiptDocumentId").doesNotExist());

        String supersededItem = """

                {"installmentId": %d, "label": "2", "dueDate": "2020-02-29", "amount": 2000, "status": "SUPERSEDED",
                 "overdueDays": 0, "paidAt": null, "payable": false},""".formatted(superseded);
        call("10", LENDER, "includeSuperseded=true").andExpect(status().isOk())
                .andExpect(content().json(expected.formatted(paid, supersededItem, next, last, repaymentId, next),
                        JsonCompareMode.STRICT));
        assertThat(contractCalls).hasValue(0);
    }

    @Test
    void 빌린_사람은_상환일이_지난_회차를_갚을_수_있고_빌려준_사람은_없다() throws Exception {
        disburse();
        insertInstallment(1, 1, "1", "2020-01-31", 3000, "SCHEDULED");

        call("10", BORROWER).andExpect(jsonPath("$.installments[0].payable").value(true));
        call("10", LENDER).andExpect(jsonPath("$.installments[0].payable").value(false));
    }

    @Test
    void 당사자가_아니면_403이고_contract를_부르지_않는다() throws Exception {
        disburse();

        call("10", STRANGER).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_PARTY"));
        assertThat(contractCalls).hasValue(0);
    }

    @Test
    void 대여_송금이_없으면_contract에_물어_당사자에게만_빈_응답을_준다() throws Exception {
        call("10", LENDER).andExpect(status().isOk()).andExpect(content().json(EMPTY, JsonCompareMode.STRICT));
        assertThat(contractCalls).hasValue(1);

        contractBody = "{\"isParty\":false,\"role\":null,\"status\":null,\"disbursed\":false}";
        call("10", STRANGER).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("NOT_PARTY"));
        assertThat(contractCalls).hasValue(2);
    }

    @Test
    void contract만_송금이_끝났다고_하면_500이다() throws Exception {
        contractBody = "{\"isParty\":true,\"role\":\"LENDER\",\"status\":\"REPAYING\",\"disbursed\":true}";

        call("10", LENDER).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.details").isEmpty());
    }

    @Test
    void 없는_계약이면_404_CONTRACT_NOT_FOUND다() throws Exception {
        contractStatus = 404;
        contractBody = """
                {"code":"CONTRACT_NOT_FOUND","message":"약속을 찾을 수 없어요.","fieldErrors":[],"details":{},"traceId":"t"}
                """;

        call("99", LENDER).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CONTRACT_NOT_FOUND"));
        assertThat(contractCalls).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 500, 503})
    void contract가_답하지_않거나_5xx면_503이다(int status) throws Exception {
        contractStatus = status;

        call("10", LENDER).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
        assertThat(contractCalls).hasValue(1);
    }

    @Test
    void 회원_번호가_없으면_401이다() throws Exception {
        mockMvc.perform(get("/api/v1/contracts/10/installments"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @ParameterizedTest
    @CsvSource({"abc, includeSuperseded=false", "10, includeSuperseded=maybe"})
    void 형식이_안_맞으면_400이다(String contractId, String query) throws Exception {
        call(contractId, LENDER, query).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(contractCalls).hasValue(0);
    }

    private ResultActions call(String contractId, long userId) throws Exception {
        return call(contractId, userId, "");
    }

    private ResultActions call(String contractId, long userId, String query) throws Exception {
        ResultActions result = mockMvc.perform(get("/api/v1/contracts/" + contractId + "/installments?" + query)
                .header("X-User-Id", userId).header("X-User-Role", "USER"));
        assertThat(result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("가짜보냄", "가짜받음", LENDER_FINTECH, BORROWER_FINTECH);
        return result;
    }

    private void disburse() {
        save(TransferKind.DISBURSE, null, 3000, true);
    }

    private long save(TransferKind kind, Long installmentId, long amount, boolean succeeded) {
        boolean disburse = kind == TransferKind.DISBURSE;
        long serial = transferRepository.count() + 1;
        long id = transferRepository.save(Transfer.builder()
                .requestNo("T-TEST-" + serial).idemKey("00000000-0000-0000-0000-%012d".formatted(serial))
                .contractId(10L).contractNo("L-TEST").kind(kind).installmentId(installmentId)
                .senderId(disburse ? LENDER : BORROWER).receiverId(disburse ? BORROWER : LENDER)
                .senderName(disburse ? "가짜보냄" : "가짜받음").receiverName(disburse ? "가짜받음" : "가짜보냄")
                .senderFintechUseNum(disburse ? LENDER_FINTECH : BORROWER_FINTECH)
                .receiverFintechUseNum(disburse ? BORROWER_FINTECH : LENDER_FINTECH)
                .amount(amount).schedule(disburse ? "[{}]" : null)
                .requestedAt(Instant.parse("2026-12-29T03:00:00Z")).build()).getId();
        if (succeeded) {
            transactionTemplate.executeWithoutResult(tx -> assertThat(transferRepository.settle(id,
                    TransferStatus.SUCCEEDED, null, Instant.parse("2026-12-29T03:00:01.234Z"), "SVC:trade-service"))
                    .isEqualTo(1));
        }
        return id;
    }

    private long insertInstallment(int version, int no, String label, String dueDate, long principal, String status) {
        jdbcClient.sql("""
                insert into tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, pay_prn_amt, stts_cd)
                values (10, ?, 'L-TEST', ?, ?, ?, ?, 0, ?, ?)
                """)
                .params(version, no, label, dueDate, principal, "PAID".equals(status) ? principal : 0, status)
                .update();
        return jdbcClient.sql("select sn from tb_rpmt_inst_d where ctrt_ver_no = ? and inst_no = ?")
                .params(version, no).query(Long.class).single();
    }

    private static HttpServer startContract() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                contractCalls.incrementAndGet();
                if (contractStatus == 0) {
                    sleep(3_000);
                } else {
                    byte[] bytes = contractBody.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(contractStatus, bytes.length);
                    exchange.getResponseBody().write(bytes);
                }
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
