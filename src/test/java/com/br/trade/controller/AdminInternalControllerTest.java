package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.trade.HomeTestData;
import com.br.trade.client.ContractClient;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.entity.TransferFailureCode;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferStepRepository;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-05 · 06 · 10을 주소부터 DB까지 확인한다. */
@SpringBootTest(properties = "SERVICE_TOKEN=test-service-token")
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class AdminInternalControllerTest {

    private static final String NAME = "가짜이름";
    private static final String FINTECH_USE_NUM = "120202699999999999999901";

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    ContractClient contractClient;
    @MockitoBean
    UserClient userClient;
    @MockitoBean
    OpenBankingClient openBankingClient;

    private HomeTestData data;
    private int serial;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM tb_rmt_stp_d").update();
        jdbcClient.sql("DELETE FROM tb_rmt_t").update();
        jdbcClient.sql("DELETE FROM tb_rpmt_inst_d").update();
        data = new HomeTestData(jdbcClient);
    }

    @AfterEach
    void 다른_서비스와_은행을_부르지_않고_로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        verifyNoInteractions(contractClient, userClient, openBankingClient);
        assertThat(output.getAll()).doesNotContain(NAME, FINTECH_USE_NUM, HomeTestData.FINTECH);
    }

    // INT-TR-05

    @Test
    void 거래_조회의_응답_칸이_명세와_똑같고_없는_값은_null이다() throws Exception {
        long lent = data.disburse(10, 1, 2);
        long returned = data.repay(10, data.installment(10, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED"), 2, 1, 1000,
                TransferStatus.FAILED);
        data.failureCode(returned, TransferFailureCode.DEPOSIT_REJECTED_RETURNED);

        transfer(requestNo(lent)).andExpect(status().isOk()).andExpect(content().json("""
                {"transfer": {"transferId": %d, "requestNo": "%s", "kind": "DISBURSE", "amount": 100000,
                 "status": "COMPLETED", "failureCode": null, "requestedAt": "2026-12-01T03:00:00Z",
                 "completedAt": "2026-12-01T03:00:01Z"}}
                """.formatted(lent, requestNo(lent)), JsonCompareMode.STRICT));
        transfer(requestNo(returned)).andExpect(status().isOk()).andExpect(content().json("""
                {"transfer": {"transferId": %d, "requestNo": "%s", "kind": "REPAY", "amount": 1000,
                 "status": "FAILED", "failureCode": "DEPOSIT_REJECTED_RETURNED",
                 "requestedAt": "2026-12-01T03:00:00Z", "completedAt": null}}
                """.formatted(returned, requestNo(returned)), JsonCompareMode.STRICT));
    }

    @Test
    void 반환_보류는_확인_중으로만_보인다() throws Exception {
        long id = data.disburse(10, 1, 2, TransferStatus.RETURN_HELD);

        assertThat(body(transfer(requestNo(id)))).contains("\"status\":\"CONFIRMING\"").doesNotContain("RETURN_HELD");
    }

    @Test
    void 없는_번호는_404이고_경고_로그와_받은_번호를_남기지_않는다(CapturedOutput output) throws Exception {
        transfer("T-NONE-404").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TRANSFER_NOT_FOUND"));

        assertThat(output.getAll()).doesNotContain("T-NONE-404");
        assertThat(output.getAll().lines().filter(line -> line.contains("TRANSFER_NOT_FOUND")))
                .noneMatch(line -> line.contains(" WARN ") || line.contains(" ERROR "));
    }

    @Test
    void 요청번호가_없거나_비었거나_빈칸만_있으면_400이다() throws Exception {
        for (String requestNo : new String[] {null, "", "   "}) {
            transfer(requestNo).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        }
    }

    @Test
    void 거래를_여러_번_조회해도_송금과_단계와_회차가_그대로다() throws Exception {
        long id = data.repay(10, data.installment(10, 1, 1, "1", "2027-01-31", 1000, "SCHEDULED"), 2, 1, 1000,
                TransferStatus.UNKNOWN);
        data.step(id, TransferStepType.WITHDRAW, TransferStepStatus.UNKNOWN, null);
        List<Map<String, Object>> before = rows();

        for (int i = 0; i < 3; i++) {
            transfer(requestNo(id)).andExpect(status().isOk());
        }

        assertThat(rows()).hasSize(3).isEqualTo(before);
    }

    @Test
    void 거래_조회도_서비스_토큰이_없으면_401이다() throws Exception {
        mockMvc.perform(get("/internal/admin/transfers").param("requestNo", "T-NONE"))
                .andExpect(status().isUnauthorized());
    }

    // INT-TR-10

    @Test
    void 회차_조회의_응답_칸이_명세와_똑같고_없는_값은_null이다() throws Exception {
        long lent = data.disburse(10, 1, 2);
        long paid = data.installment(10, 1, 1, "1", "2027-01-31", 1000, "PAID");
        long repaid = data.repay(10, paid, 2, 1, 1000);
        data.installment(10, 1, 2, "2", "2027-02-28", 2000, "SUPERSEDED");
        data.installment(10, 2, 1, "2-1", "2027-03-31", 2000, "SCHEDULED");

        installments("10").andExpect(status().isOk()).andExpect(content().json("""
                {"principal": 100000, "paid": 1000, "remaining": 2000, "disbursedAt": "2026-12-01T03:00:01Z",
                 "disburseRequestNo": "%s", "installments": [
                  {"label": "1", "dueDate": "2027-01-31", "amount": 1000, "paidAt": "2026-12-01T03:00:01Z",
                   "status": "PAID", "requestNo": "%s"},
                  {"label": "2-1", "dueDate": "2027-03-31", "amount": 2000, "paidAt": null,
                   "status": "SCHEDULED", "requestNo": null}]}
                """.formatted(requestNo(lent), requestNo(repaid)), JsonCompareMode.STRICT));
    }

    @Test
    void 대여_송금_전이거나_없는_계약이면_200에_금액이_null이고_빈_목록이다() throws Exception {
        long held = data.disburse(10, 1, 2, TransferStatus.RETURN_HELD);
        String expected = """
                {"principal": null, "paid": null, "remaining": null, "disbursedAt": null,
                 "disburseRequestNo": %s, "installments": []}
                """;

        installments("10").andExpect(status().isOk()).andExpect(content().json(
                expected.formatted("\"" + requestNo(held) + "\""), JsonCompareMode.STRICT));
        installments("999999").andExpect(status().isOk())
                .andExpect(content().json(expected.formatted("null"), JsonCompareMode.STRICT));
    }

    @Test
    void 회차_조회는_계약_번호가_숫자가_아니면_400이고_서비스_토큰이_없으면_401이다() throws Exception {
        installments("abc").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/internal/admin/contracts/10/installments")).andExpect(status().isUnauthorized());
    }

    // INT-TR-06

    @Test
    void 반환_보류인_대여와_갚기만_명세의_칸으로_준다() throws Exception {
        long disburse = held("DISBURSE", "2026-12-28 01:00:00.123");
        long repay = held("REPAY", "2026-12-28 02:00:00.000");
        for (String other : List.of("REQUESTED", "SUCCEEDED", "FAILED", "UNKNOWN")) {
            step(transfer("DISBURSE", other), 1, "2026-12-28 00:30:00.000");
        }

        String body = issues(null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].transferId", contains((int) disburse, (int) repay)))
                .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<Map<String, Object>>read(body, "$")).containsOnlyKeys("items");
        Map<String, Object> first = JsonPath.read(body, "$.items[0]");
        assertThat(first).containsOnlyKeys("type", "transferId", "requestNo", "kind", "since", "elapsedSeconds", "reason")
                .containsEntry("type", "RETURN_HELD").containsEntry("requestNo", "T-1").containsEntry("kind", "DISBURSE")
                .containsEntry("since", "2026-12-28T01:00:00.123Z").containsEntry("reason", "반환이 거절됨");
        assertThat(JsonPath.<String>read(body, "$.items[1].kind")).isEqualTo("REPAY");
    }

    @Test
    void 반환이_두_번_거절된_송금은_한_줄이고_since는_마지막_거절_시각이다() throws Exception {
        long id = held("DISBURSE", "2026-12-28 01:00:00.000");
        step(id, 2, "2026-12-28 03:00:00.456");

        issues(null).andExpect(jsonPath("$.items[*].since", contains("2026-12-28T03:00:00.456Z")));
        // 첫 거절 시각으로 걸러지지 않는다
        issues("2026-12-28T02:00:00Z").andExpect(jsonPath("$.items.length()").value(1));
    }

    @Test
    void since는_단계가_거절로_저장된_시각이고_지난_시간은_그때부터_센다() throws Exception {
        long stepId = step(transfer("DISBURSE", "RETURN_HELD"), 1, "2026-12-28 01:00:00.000");
        jdbcClient.sql("UPDATE tb_rmt_stp_d SET stts_cd = 'REQUESTED', mdfcn_dt = '2026-12-28 01:00:00.000'").update();
        Instant before = dbNow();
        transactionTemplate.executeWithoutResult(tx -> assertThat(
                stepRepository.finish(stepId, TransferStepStatus.REJECTED, null, "SVC:trade-service")).isEqualTo(1));

        String body = issues(null).andReturn().getResponse().getContentAsString();

        assertThat(Instant.parse(JsonPath.read(body, "$.items[0].since"))).isBetween(before, dbNow());
        assertThat(JsonPath.<Integer>read(body, "$.items[0].elapsedSeconds")).isBetween(0, 60);
    }

    @Test
    void 요청_since와_같은_시각은_넣고_1밀리초_뒤로_물으면_뺀다() throws Exception {
        held("DISBURSE", "2026-12-28 01:00:00.123");

        issues("2026-12-28T01:00:00.123Z").andExpect(jsonPath("$.items.length()").value(1));
        issues("2026-12-28T01:00:00.124Z").andExpect(status().isOk()).andExpect(jsonPath("$.items", empty()));
        issues("").andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"어제", "2026-12-28", "2026-12-28T01:00:00", "2026-13-01T00:00:00Z"})
    void 읽을_수_없는_since는_400이다(String since) throws Exception {
        issues(since).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void 없으면_빈_목록이다() throws Exception {
        issues(null).andExpect(status().isOk()).andExpect(jsonPath("$.items", empty()));
    }

    @Test
    void 오래_멈춘_것부터_주고_같은_시각이면_송금_번호_순이다() throws Exception {
        long latest = held("DISBURSE", "2026-12-28 03:00:00.000");
        long same1 = held("DISBURSE", "2026-12-28 02:00:00.000");
        long same2 = held("DISBURSE", "2026-12-28 02:00:00.000");
        long oldest = held("DISBURSE", "2026-12-28 01:00:00.000");

        issues(null).andExpect(jsonPath("$.items[*].transferId",
                contains((int) oldest, (int) same1, (int) same2, (int) latest)));
    }

    @Test
    void 지난_시간은_초이고_앞선_시각이면_0이다() throws Exception {
        held("DISBURSE", dbTime("DATE_SUB(NOW(3), INTERVAL 1 HOUR)"));
        held("DISBURSE", dbTime("DATE_ADD(NOW(3), INTERVAL 1 HOUR)"));

        String body = issues(null).andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<Integer>read(body, "$.items[0].elapsedSeconds")).isBetween(3595, 3660);
        assertThat(JsonPath.<Integer>read(body, "$.items[1].elapsedSeconds")).isZero();
    }

    @Test
    void 늦어진_송금과_반환_보류를_함께_오래_멈춘_것부터_명세의_칸으로_준다() throws Exception {
        long held = held("DISBURSE", "2026-12-28 02:00:00.000");
        long unknown = withdrawing("DISBURSE", "UNKNOWN", "2026-12-28 01:00:00.123");
        long requested = withdrawing("REPAY", "REQUESTED", "2026-12-28 02:00:00.000");
        for (String finished : List.of("SUCCEEDED", "FAILED")) {
            withdrawing("DISBURSE", finished, "2026-12-28 00:30:00.000");
        }

        String body = issues(null).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].transferId", contains((int) unknown, (int) held, (int) requested)))
                .andExpect(jsonPath("$.items[*].type", contains("DELAYED", "RETURN_HELD", "DELAYED")))
                .andExpect(jsonPath("$.items[*].kind", contains("DISBURSE", "DISBURSE", "REPAY")))
                .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<Map<String, Object>>read(body, "$.items[0]"))
                .containsOnlyKeys("type", "transferId", "requestNo", "kind", "since", "elapsedSeconds", "reason")
                .containsEntry("requestNo", "T-3").containsEntry("since", "2026-12-28T01:00:00.123Z")
                .containsEntry("reason", "30분 넘게 확인 중");
        issues("2026-12-28T01:00:00.123Z").andExpect(jsonPath("$.items.length()").value(3));
        issues("2026-12-28T01:00:00.124Z").andExpect(jsonPath("$.items.length()").value(2));
    }

    @Test
    void 확인_중인_지_30분이_안_됐으면_안_나오고_넘으면_그때부터_센_초와_함께_나온다() throws Exception {
        withdrawing("DISBURSE", "UNKNOWN", dbTime("DATE_SUB(NOW(3), INTERVAL 29 MINUTE)"));
        long delayed = withdrawing("DISBURSE", "UNKNOWN", dbTime("DATE_SUB(NOW(3), INTERVAL 31 MINUTE)"));

        String body = issues(null).andExpect(jsonPath("$.items[*].transferId", contains((int) delayed)))
                .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<Integer>read(body, "$.items[0].elapsedSeconds")).isBetween(1855, 1920);
    }

    @Test
    void 서비스_토큰이_없으면_401이다() throws Exception {
        mockMvc.perform(get("/internal/admin/transfers/issues")).andExpect(status().isUnauthorized());
    }

    private ResultActions transfer(String requestNo) throws Exception {
        MockHttpServletRequestBuilder request = get("/internal/admin/transfers")
                .header("X-Service-Token", "test-service-token");
        if (requestNo != null) {
            request.param("requestNo", requestNo);
        }
        ResultActions result = mockMvc.perform(request);
        assertThat(body(result)).doesNotContain(HomeTestData.NAME, HomeTestData.FINTECH);
        return result;
    }

    private ResultActions installments(String contractId) throws Exception {
        ResultActions result = mockMvc.perform(get("/internal/admin/contracts/" + contractId + "/installments")
                .header("X-Service-Token", "test-service-token"));
        assertThat(body(result)).doesNotContain(HomeTestData.NAME, HomeTestData.FINTECH);
        return result;
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String requestNo(long transferId) {
        return jdbcClient.sql("SELECT dmnd_no FROM tb_rmt_t WHERE sn = ?").param(transferId)
                .query(String.class).single();
    }

    /** 송금 · 단계 · 회차의 모든 줄. */
    private List<Map<String, Object>> rows() {
        return Stream.of("tb_rmt_t", "tb_rmt_stp_d", "tb_rpmt_inst_d")
                .flatMap(table -> jdbcClient.sql("SELECT * FROM " + table + " ORDER BY sn").query().listOfRows().stream())
                .toList();
    }

    private ResultActions issues(String since) throws Exception {
        MockHttpServletRequestBuilder request = get("/internal/admin/transfers/issues")
                .header("X-Service-Token", "test-service-token");
        if (since != null) {
            request.param("since", since);
        }
        return mockMvc.perform(request);
    }

    private String dbTime(String expression) {
        return jdbcClient.sql("SELECT CAST(" + expression + " AS CHAR)").query(String.class).single();
    }

    private Instant dbNow() {
        return Instant.parse(dbTime("NOW(3)").replace(' ', 'T') + "Z");
    }

    private long held(String kind, String rejectedAt) {
        long id = transfer(kind, "RETURN_HELD");
        step(id, 1, rejectedAt);
        return id;
    }

    private long transfer(String kind, String status) {
        int no = ++serial;
        Long installmentId = null;
        if (kind.equals("REPAY")) {
            jdbcClient.sql("""
                    INSERT INTO tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                                prn_clm_amt, int_clm_amt, stts_cd)
                    VALUES (?, 1, 'L-TEST', 1, '1', '2027-01-01', 1000, 0, 'SCHEDULED')""").param(no).update();
            installmentId = jdbcClient.sql("SELECT sn FROM tb_rpmt_inst_d WHERE ctrt_sn = ?").param(no)
                    .query(Long.class).single();
        }
        jdbcClient.sql("""
                INSERT INTO tb_rmt_t (dmnd_no, idem_key, ctrt_sn, doc_no, prps_cd, inst_sn, sndr_mbr_sn, addrse_mbr_sn,
                                      sndr_nm, addrse_nm, tkmny_fntc_utztn_no, dpst_fntc_utztn_no, amt, schdl_cn,
                                      stts_cd, dmnd_dt)
                VALUES (:requestNo, :requestNo, :no, 'L-TEST', :kind, :installmentId, 1, 2, :name, :name,
                        :fintech, :fintech, 1000, '[{}]', :status, NOW(3))""")
                .param("requestNo", "T-" + no).param("no", no).param("kind", kind)
                .param("installmentId", installmentId).param("name", NAME).param("fintech", FINTECH_USE_NUM)
                .param("status", status).update();
        return jdbcClient.sql("SELECT sn FROM tb_rmt_t WHERE ctrt_sn = ?").param(no).query(Long.class).single();
    }

    /** 출금을 보낸 뒤 결과를 모르는 송금. */
    private long withdrawing(String kind, String status, String requestedAt) {
        long id = transfer(kind, status);
        jdbcClient.sql("""
                INSERT INTO tb_rmt_stp_d (rmt_sn, stp_type_cd, stp_seq, bank_dlng_id, fntc_utztn_no, amt, stts_cd, dmnd_dt)
                VALUES (?, 'WITHDRAW', 1, ?, ?, 1000, 'UNKNOWN', ?)""")
                .params(id, "M202612345U%09d".formatted(++serial), FINTECH_USE_NUM, requestedAt).update();
        return id;
    }

    /** 거절된 반환 단계. */
    private long step(long transferId, int seq, String rejectedAt) {
        String bankTranId = "M202612345U%09d".formatted(++serial);
        jdbcClient.sql("""
                INSERT INTO tb_rmt_stp_d (rmt_sn, stp_type_cd, stp_seq, bank_dlng_id, fntc_utztn_no, amt, stts_cd,
                                          dmnd_dt, mdfcn_dt)
                VALUES (?, 'RETURN', ?, ?, ?, 1000, 'REJECTED', NOW(3), ?)""")
                .params(transferId, seq, bankTranId, FINTECH_USE_NUM, rejectedAt).update();
        return jdbcClient.sql("SELECT sn FROM tb_rmt_stp_d WHERE bank_dlng_id = ?").param(bankTranId)
                .query(Long.class).single();
    }
}
