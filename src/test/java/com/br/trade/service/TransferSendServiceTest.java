package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.br.common.event.EventPublisher;
import com.br.common.event.ProcessedEvents;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.transfer.ScheduleItem;
import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.dto.transfer.TransferDisburseRequest.Party;
import com.br.trade.entity.TransferStep;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

// NOT_SUPPORTED: 테스트 트랜잭션 없이 서비스가 진짜로 커밋 · 롤백한 결과를 본다
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnableConfigurationProperties(OpenBankingProperties.class)
@Import({TransferService.class, TransferSendService.class, TransferResultService.class, ResultClassifier.class,
        BankTranIdGenerator.class, EventPublisher.class, ProcessedEvents.class})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@Testcontainers
class TransferSendServiceTest {

    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    private static final String SENDER_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    private static final TransferAnswer SUCCESS = received("A0000", "000");

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferService transferService;
    @Autowired
    TransferSendService sendService;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    InstallmentRepository installmentRepository;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    OpenBankingClient openBankingClient;

    @BeforeEach
    void setUp() {
        installmentRepository.deleteAllInBatch();
        stepRepository.deleteAllInBatch();
        transferRepository.deleteAllInBatch();
        jdbcClient.sql("DELETE FROM tb_otbx_evt_t").update();
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(SENDER_NAME, RECEIVER_NAME, SENDER_FINTECH, RECEIVER_FINTECH);
    }

    @Test
    void 단계에_저장된_값으로_출금은_보낸_사람_입금은_받는_사람_계좌에_한_번씩_보낸다() {
        withdrawAnswers(SUCCESS);
        depositAnswers(SUCCESS);
        TransferStep withdraw = accept();

        sendService.send(withdraw);

        TransferStep deposit = stepRepository.findAll().stream()
                .filter(step -> !step.getId().equals(withdraw.getId())).findFirst().orElseThrow();
        long transferId = withdraw.getTransferId();
        verify(openBankingClient).withdraw(withdraw.getBankTranId(), withdraw.getRequestedAt(), transferId,
                SENDER_FINTECH, 1000, 1, SENDER_NAME, RECEIVER_NAME);
        verify(openBankingClient).deposit(deposit.getBankTranId(), deposit.getRequestedAt(), transferId,
                RECEIVER_FINTECH, 1000, 1, SENDER_NAME);
        verifyNoMoreInteractions(openBankingClient);
        assertThat(state()).containsExactly("송금 SUCCEEDED null", "WITHDRAW SUCCEEDED", "DEPOSIT SUCCEEDED");
        assertThat(installmentRepository.count()).isEqualTo(1);
        assertThat(eventCount()).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0} {1} + {2} → {3}, {4}")
    @CsvSource(nullValues = "null", value = {
            "RECEIVED, A0002, 422, 송금 FAILED INSUFFICIENT_BALANCE, WITHDRAW REJECTED, 1",
            "RECEIVED, A0002, 429, 송금 FAILED DAILY_LIMIT_EXCEEDED, WITHDRAW REJECTED, 1",
            "RECEIVED, A0002, 423, 송금 FAILED ACCOUNT_SUSPENDED, WITHDRAW REJECTED, 1",
            "RECEIVED, A0002, 410, 송금 FAILED ACCOUNT_CLOSED, WITHDRAW REJECTED, 1",
            "RECEIVED, A0002, 404, 송금 FAILED null, WITHDRAW REJECTED, 1",
            "RECEIVED, A0002, 113, 송금 FAILED BANK_MAINTENANCE, WITHDRAW REJECTED, 1",
            "NOT_SENT, null, null, 송금 FAILED null, WITHDRAW REJECTED, 1",
            "RECEIVED, A0007, '', 송금 UNKNOWN null, WITHDRAW UNKNOWN, 0",
            "NO_RESPONSE, null, null, 송금 UNKNOWN null, WITHDRAW UNKNOWN, 0",
            "CLIENT_ERROR, null, null, 송금 UNKNOWN null, WITHDRAW UNKNOWN, 0"})
    void 출금이_성공하지_않으면_입금을_보내지_않는다(TransferDelivery delivery, String rspCode, String bankRspCode,
                                      String transfer, String step, long events) {
        withdrawAnswers(new TransferAnswer(delivery, rspCode, bankRspCode, null));

        sendService.send(accept());

        assertThat(state()).containsExactly(transfer, step);
        assertThat(eventCount()).isEqualTo(events);
        assertThat(installmentRepository.count()).isZero();
        verifySent(1, 0);
    }

    @Test
    void 출금_성공_응답의_거래번호가_다르면_모름이고_입금을_보내지_않는다() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://localhost:9999/v2.0/transfer/withdraw/fin_num"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"api_tran_dtm":"20261229003001456","rsp_code":"A0000","bank_rsp_code":"000",
                         "bank_tran_id":"M202612345U999999999"}""", MediaType.APPLICATION_JSON));
        OpenBankingClient realClient = new OpenBankingClient(builder,
                new OpenBankingProperties(null, "http://localhost:9999", "fake-test-key-0000", null, null));
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(call -> call.getMethod().invoke(realClient, call.getArguments()));

        sendService.send(accept());

        // 주소나 메서드가 틀려도 결과는 모름이라, 요청이 맞게 나갔는지 따로 확인한다
        server.verify();
        assertThat(state()).containsExactly("송금 UNKNOWN null", "WITHDRAW UNKNOWN");
        assertThat(eventCount()).isZero();
        verifySent(1, 0);
    }

    @ParameterizedTest(name = "{0} {1} + {2} → {3}, {4}")
    @CsvSource(nullValues = "null", value = {
            "RECEIVED, A0002, 423, 송금 REQUESTED null, DEPOSIT REJECTED",
            "RECEIVED, A0304, '', 송금 REQUESTED null, DEPOSIT REJECTED",
            "RECEIVED, A0002, 143, 송금 REQUESTED null, DEPOSIT REJECTED",
            "NOT_SENT, null, null, 송금 REQUESTED null, DEPOSIT REJECTED",
            "RECEIVED, A0007, '', 송금 UNKNOWN null, DEPOSIT UNKNOWN",
            "NO_RESPONSE, null, null, 송금 UNKNOWN null, DEPOSIT UNKNOWN"})
    void 입금이_성공하지_않으면_다시_보내지_않고_회차와_알림이_없다(TransferDelivery delivery, String rspCode,
                                                 String bankRspCode, String transfer, String step) {
        withdrawAnswers(SUCCESS);
        depositAnswers(new TransferAnswer(delivery, rspCode, bankRspCode, null));

        sendService.send(accept());

        assertThat(state()).containsExactly(transfer, "WITHDRAW SUCCEEDED", step);
        assertThat(eventCount()).isZero();
        assertThat(installmentRepository.count()).isZero();
        verifySent(1, 1);
    }

    @Test
    void 보내다가_예상하지_못한_예외가_나면_단계와_예외_종류만_남기고_끝낸다(CapturedOutput output) {
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenThrow(new IllegalStateException("예외 문장 " + SENDER_NAME));
        TransferStep withdraw = accept();

        sendService.send(withdraw);

        assertThat(state()).containsExactly("송금 REQUESTED null", "WITHDRAW REQUESTED");
        assertThat(eventCount()).isZero();
        verifySent(1, 0);
        assertThat(output.getAll())
                .containsPattern("ERROR .*TransferSendService .*transferId=" + withdraw.getTransferId()
                        + " stepId=" + withdraw.getId() + " IllegalStateException")
                .doesNotContain("예외 문장");
    }

    @Test
    void 입금_성공을_저장하다_실패하면_모두_되돌려지고_은행을_다시_부르지_않는다(CapturedOutput output) {
        withdrawAnswers(SUCCESS);
        depositAnswers(SUCCESS);
        jdbcClient.sql("""
                INSERT INTO tb_rpmt_inst_d (ctrt_sn, ctrt_ver_no, doc_no, inst_no, inst_indct_nm, dudt_ymd,
                                            prn_clm_amt, int_clm_amt, stts_cd)
                VALUES (10, 1, 'L-old', 1, '9', '2027-01-01', 1, 0, 'SCHEDULED')""").update();

        sendService.send(accept());

        assertThat(state()).containsExactly("송금 REQUESTED null", "WITHDRAW SUCCEEDED", "DEPOSIT REQUESTED");
        assertThat(installmentRepository.count()).isEqualTo(1);
        assertThat(eventCount()).isZero();
        verifySent(1, 1);
        assertThat(output.getAll()).containsPattern("ERROR .*TransferSendService .*DataIntegrityViolationException");
    }

    private void withdrawAnswers(TransferAnswer answer) {
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenReturn(answer);
    }

    private void depositAnswers(TransferAnswer answer) {
        when(openBankingClient.deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any())).thenReturn(answer);
    }

    private void verifySent(int withdraws, int deposits) {
        verify(openBankingClient, times(withdraws))
                .withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any());
        verify(openBankingClient, times(deposits))
                .deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any());
        verifyNoMoreInteractions(openBankingClient);
    }

    private TransferStep accept() {
        return transferService.acceptDisbursement(new TransferDisburseRequest(
                "T-1", "00000000-0000-0000-0000-000000000001", 10, "L-10", 1000,
                new Party(1, SENDER_FINTECH, SENDER_NAME), new Party(2, RECEIVER_FINTECH, RECEIVER_NAME),
                List.of(new ScheduleItem("1", LocalDate.of(2027, 1, 31), 1000L)))).orElseThrow();
    }

    private static TransferAnswer received(String rspCode, String bankRspCode) {
        return new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, "20261229003001456");
    }

    /** 송금 1줄과 단계 줄의 상태. */
    private List<String> state() {
        return jdbcClient.sql("""
                SELECT s FROM (
                    SELECT 0 AS ord, CONCAT('송금 ', stts_cd, ' ', IFNULL(fail_cd, 'null')) AS s FROM tb_rmt_t
                    UNION ALL SELECT sn, CONCAT(stp_type_cd, ' ', stts_cd) FROM tb_rmt_stp_d) t
                 ORDER BY ord""").query(String.class).list();
    }

    private long eventCount() {
        return jdbcClient.sql("SELECT COUNT(*) FROM tb_otbx_evt_t").query(Long.class).single();
    }
}
