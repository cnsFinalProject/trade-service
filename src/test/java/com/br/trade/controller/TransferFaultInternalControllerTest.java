package com.br.trade.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.event.OutboxRelay;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.dto.transfer.TransferDisburseRequest.Party;
import com.br.trade.entity.TransferStep;
import com.br.trade.service.TransferSendService;
import com.br.trade.service.TransferService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** INT-TR-09를 주소부터 은행을 부르는 곳까지 프로필마다 확인한다. 은행만 가짜다. local은 로컬 DB와 .env를 읽어 켜지 않는다. */
@SpringBootTest(properties = "SERVICE_TOKEN=test-service-token")
@AutoConfigureMockMvc
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class TransferFaultInternalControllerTest {

    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    private static final String SENDER_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    private static final String BODY = "{\"userId\":1,\"step\":\"DEPOSIT\",\"fault\":\"LATE\"}";
    private static final AtomicLong CONTRACT_IDS = new AtomicLong();

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    MockMvc mockMvc;
    @Autowired
    TransferService transferService;
    @Autowired
    TransferSendService sendService;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    OpenBankingClient openBankingClient;
    /** 가짜 EVT-03이 로컬 Compose의 Kafka로 나가지 않게 막는다. */
    @MockitoBean
    OutboxRelay outboxRelay;

    private final List<Object> faults = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any()))
                .thenAnswer(call -> succeed(call.getArgument(8)));
        when(openBankingClient.deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(call -> succeed(call.getArgument(7)));
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(SENDER_NAME, RECEIVER_NAME, SENDER_FINTECH, RECEIVER_FINTECH);
    }

    @Nested
    @ActiveProfiles("dev")
    class Dev_프로필 {

        @Test
        void 켜면_204에_본문이_없고_다음_송금_1건에만_붙는다() throws Exception {
            start(BODY).andExpect(status().isNoContent()).andExpect(content().string(""));

            assertThat(sendNew()).containsExactly("null", "LATE");
            assertThat(sendNew()).containsExactly("null", "null");
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "", "{}",
                "{\"step\":\"WITHDRAW\",\"fault\":\"REJECT\"}",
                "{\"userId\":1,\"fault\":\"REJECT\"}",
                "{\"userId\":1,\"step\":\"WITHDRAW\"}",
                "{\"userId\":0,\"step\":\"WITHDRAW\",\"fault\":\"REJECT\"}",
                "{\"userId\":1,\"step\":\"REFUND\",\"fault\":\"REJECT\"}",
                "{\"userId\":1,\"step\":\"WITHDRAW\",\"fault\":\"SLOW\"}",
                "{\"userId\":1,\"step\":\"WITHDRAW\",\"fault\":\"\"}"})
        void 잘못된_요청은_400이고_앞서_켠_것이_그대로다(String body) throws Exception {
            start(BODY).andExpect(status().isNoContent());

            start(body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

            assertThat(sendNew()).containsExactly("null", "LATE");
        }

        @Test
        void 서비스_토큰이_없거나_틀리면_401이고_켜지지_않는다() throws Exception {
            mockMvc.perform(request(BODY)).andExpect(status().isUnauthorized());
            mockMvc.perform(request(BODY).header("X-Service-Token", "wrong-token")).andExpect(status().isUnauthorized());

            assertThat(sendNew()).containsExactly("null", "null");
        }
    }

    @Nested
    @ActiveProfiles("prod")
    class Prod_프로필 {

        @Test
        void 토큰이_맞아도_404이고_송금은_된다() throws Exception {
            assertNoApi();
        }
    }

    @Nested
    class 프로필_없음 {

        @Test
        void 토큰이_맞아도_404이고_송금은_된다() throws Exception {
            assertNoApi();
        }
    }

    private void assertNoApi() throws Exception {
        start(BODY).andExpect(status().isNotFound());

        assertThat(sendNew()).containsExactly("null", "null");
    }

    private ResultActions start(String body) throws Exception {
        return mockMvc.perform(request(body).header("X-Service-Token", "test-service-token"));
    }

    private static MockHttpServletRequestBuilder request(String body) {
        return post("/internal/demo/transfer-faults").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** 1번 회원의 새 송금을 끝까지 보내고, 출금 · 입금에 붙은 장애를 준다. */
    private List<String> sendNew() {
        faults.clear();
        long contractId = CONTRACT_IDS.incrementAndGet();
        TransferStep withdraw = transferService.acceptDisbursement(new TransferDisburseRequest(
                "T-" + contractId, UUID.randomUUID().toString(), contractId, "L-1", 1000,
                new Party(1, SENDER_FINTECH, SENDER_NAME), new Party(2, RECEIVER_FINTECH, RECEIVER_NAME),
                List.of(new ScheduleItem("1", LocalDate.of(2027, 1, 31), 1000L)))).orElseThrow();
        sendService.sendNew(withdraw, 1);
        assertThat(jdbcClient.sql("SELECT stts_cd FROM tb_rmt_t WHERE sn = ?").param(withdraw.getTransferId())
                .query(String.class).single()).isEqualTo("SUCCEEDED");
        return faults.stream().map(String::valueOf).toList();
    }

    private TransferAnswer succeed(Object fault) {
        faults.add(fault);
        return new TransferAnswer(TransferDelivery.RECEIVED, "A0000", "000", "20261230103001456");
    }
}
