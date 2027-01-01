package com.br.trade.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.dto.openbanking.BankStatusListResponse.Bank;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.UserInfoResponse.Account;
import com.br.trade.repository.TransferStepRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

/** 진짜 Kafka로 EVT-02를 보내 끝까지 본다. 은행(오픈뱅킹)만 가짜다. 테스트마다 다른 계약 번호를 쓴다. */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=true", "DISBURSE_LISTENER_ENABLED=true",
        "OPENBANKING_BASE_URL=http://localhost:9999", "OPENBANKING_API_KEY=fake-test-key-0000"})
@ExtendWith(OutputCaptureExtension.class)
@Testcontainers
class DisburseRequestedListenerTest {

    private static final String LENDER_NAME = "가짜보냄";
    private static final String BORROWER_NAME = "가짜받음";
    private static final String LENDER_FINTECH = "120202699999999999999901";
    private static final String BORROWER_FINTECH = "120202699999999999999902";
    private static final String BORROWER_SEQ_NO = "9900000002";
    private static final String ONE_ROW = "[{\"label\":\"1\",\"dueDate\":\"2027-01-31\",\"amount\":1000}]";
    private static final AtomicLong CONTRACT_IDS = new AtomicLong(1000);

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));
    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:3.9.1"));

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    ConsumerFactory<String, String> consumerFactory;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    OpenBankingClient openBankingClient;
    /** 리스너에 넘어간 횟수를 센다. */
    @MockitoSpyBean
    RecordInterceptor<Object, Object> recordInterceptor;

    private final List<String> bankCalls = new CopyOnWriteArrayList<>();
    /** 은행 상태조회와 사용자정보조회를 부른 때에 트랜잭션이 있었는지. */
    private final List<Boolean> inquiriesInTransaction = new CopyOnWriteArrayList<>();
    private long contractId;

    @BeforeEach
    void setUp() {
        contractId = CONTRACT_IDS.incrementAndGet();
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any()))
                .thenAnswer(call -> succeed("출금", call));
        when(openBankingClient.deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(call -> succeed("입금", call));
        jdbcClient.sql("INSERT IGNORE INTO tb_opbk_user_tkn_m (mbr_sn, opbk_user_no) VALUES (2, ?)")
                .param(BORROWER_SEQ_NO).update();
        banks("Y", "Y");
        accounts(new Account("120202699999999999999903", "901", "가짜은행 A", "901-***-***002", BORROWER_NAME),
                new Account(BORROWER_FINTECH, "902", "가짜은행 B", "902-***-***002", BORROWER_NAME));
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호와_사용자_번호가_없고_조회는_트랜잭션_밖에서_부른다(CapturedOutput output) {
        assertThat(inquiriesInTransaction).doesNotContain(true);
        assertThat(output.getAll()).doesNotContain(BORROWER_SEQ_NO);
        assertThat(output.getAll())
                .doesNotContain(LENDER_NAME, BORROWER_NAME, LENDER_FINTECH, BORROWER_FINTECH);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "[{\"label\":\"1\",\"dueDate\":\"2027-01-31\",\"amount\":1000}] | 1 1 2027-01-31 1000",
            "[{\"label\":\"1\",\"dueDate\":\"2027-01-31\",\"amount\":400},{\"label\":\"2\",\"dueDate\":\"2027-02-28\",\"amount\":600}]"
                    + " | 1 1 2027-01-31 400,2 2 2027-02-28 600"})
    void 이벤트를_받으면_출금과_입금을_거쳐_회차를_만들고_성공을_알린다(String schedule, String installments) {
        send(newId(), event("T-" + contractId, newId(), schedule));

        await().until(() -> !events(contractId).isEmpty());

        // 은행을 부를 때 트랜잭션이 없고, 그 단계는 다른 연결에서 보인다(이미 커밋됨)
        assertThat(bankCalls).containsExactly("출금 트랜잭션=false REQUESTED", "입금 트랜잭션=false REQUESTED");
        long transferId = jdbcClient.sql("SELECT sn FROM tb_rmt_t WHERE ctrt_sn = ? AND stts_cd = 'SUCCEEDED'")
                .param(contractId).query(Long.class).single();
        assertThat(steps()).containsExactly("WITHDRAW 1 SUCCEEDED 1000", "DEPOSIT 1 SUCCEEDED 1000");
        assertThat(jdbcClient.sql("""
                SELECT CONCAT(inst_no, ' ', inst_indct_nm, ' ', dudt_ymd, ' ', clm_amt)
                  FROM tb_rpmt_inst_d WHERE ctrt_sn = ? ORDER BY inst_no""")
                .param(contractId).query(String.class).list()).containsExactly(installments.split(","));
        assertThat(events(contractId)).containsExactly("{\"requestNo\":\"T-" + contractId + "\",\"transferId\":" + transferId
                + ",\"contractId\":" + contractId + ",\"result\":\"SUCCEEDED\",\"failureCode\":null,"
                + "\"depositedAt\":\"2026-12-28T15:30:01.456Z\"}");
        verify(openBankingClient).withdraw(any(), any(), anyLong(), eq(LENDER_FINTECH),
                eq(1000L), eq(1L),
                eq(LENDER_NAME), eq(BORROWER_NAME), isNull());
        verify(openBankingClient).deposit(any(), any(), anyLong(), eq(BORROWER_FINTECH),
                eq(1000L), eq(1L),
                eq(LENDER_NAME), isNull());
        verify(openBankingClient).getBankStatuses();
        verify(openBankingClient, never()).getAccounts(any());
    }

    @Test
    void 받는_은행이_점검이면_출금하지_않고_끝내며_또_와도_늘지_않고_새_키로_다시_보내면_성공한다() {
        banks("Y", "E");
        String eventId = newId();
        String body = event("T-" + contractId, newId(), ONE_ROW);

        send(eventId, body);
        send(eventId, body); // 같은 이벤트
        send(newId(), body); // 다른 이벤트, 같은 멱등 키
        waitUntilAllHandled();

        assertThat(bankCalls).isEmpty();
        assertThat(steps()).containsExactly("WITHDRAW 1 REJECTED 1000");
        long transferId = jdbcClient.sql("""
                SELECT sn FROM tb_rmt_t WHERE ctrt_sn = ? AND stts_cd = 'FAILED'
                   AND fail_cd = 'BANK_MAINTENANCE' AND cmptn_dt IS NULL""")
                .param(contractId).query(Long.class).single();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM tb_rpmt_inst_d WHERE ctrt_sn = ?").param(contractId)
                .query(Long.class).single()).isZero();
        assertThat(events(contractId)).containsExactly("{\"requestNo\":\"T-" + contractId + "\",\"transferId\":" + transferId
                + ",\"contractId\":" + contractId + ",\"result\":\"FAILED\","
                + "\"failureCode\":\"BANK_MAINTENANCE\",\"depositedAt\":null}");
        verify(openBankingClient).getBankStatuses();

        banks("Y", "Y");
        send(newId(), event("T-again-" + contractId, newId(), ONE_ROW));
        await().until(() -> events(contractId).size() == 2);

        assertThat(events(contractId).getLast()).contains("\"SUCCEEDED\"");
    }

    @Test
    void 보내는_은행만_점검이면_막지_않고_출금을_보낸다() {
        banks("E", "Y");

        send(newId(), event("T-" + contractId, newId(), ONE_ROW));
        await().until(() -> !events(contractId).isEmpty());

        assertThat(bankCalls).first().asString().startsWith("출금");
    }

    @ParameterizedTest
    @ValueSource(strings = {"상태조회 실패", "빈 상태 목록", "사용자정보조회 실패", "짝 없음", "계좌가 목록에 없음", "은행 코드가 상태 목록에 없음"})
    void 받는_은행을_확인하지_못하면_WARN을_남기고_그대로_보낸다(String reason, CapturedOutput output) {
        banks("Y", "E");
        switch (reason) {
            case "상태조회 실패" -> doThrow(new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE))
                    .when(openBankingClient).getBankStatuses();
            case "빈 상태 목록" -> doReturn(List.of()).when(openBankingClient).getBankStatuses();
            case "사용자정보조회 실패" -> doThrow(new IllegalStateException("예외 문장"))
                    .when(openBankingClient).getAccounts(any());
            case "짝 없음" -> jdbcClient.sql("DELETE FROM tb_opbk_user_tkn_m WHERE mbr_sn = 2").update();
            case "계좌가 목록에 없음" -> accounts();
            default -> accounts(new Account(BORROWER_FINTECH, "903", "가짜은행 C", "903-***-***002", BORROWER_NAME));
        }

        send(newId(), event("T-" + contractId, newId(), ONE_ROW));
        await().until(() -> !events(contractId).isEmpty());
        waitUntilAllHandled();

        assertThat(events(contractId)).singleElement().asString().contains("\"SUCCEEDED\"");
        assertThat(steps()).containsExactly("WITHDRAW 1 SUCCEEDED 1000", "DEPOSIT 1 SUCCEEDED 1000");
        long transferId = jdbcClient.sql("SELECT sn FROM tb_rmt_t WHERE ctrt_sn = ?").param(contractId)
                .query(Long.class).single();
        assertThat(output.getAll()).containsOnlyOnce("확인하지 못해 그대로 보냄 transferId=" + transferId + " ")
                .containsPattern("WARN .*BankStatusService .*transferId=" + transferId).doesNotContain("예외 문장");
        // 리스너가 예외를 던지면 불린다. 던지지 않으면 DLT로 가지 않는다
        verify(recordInterceptor, never()).failure(any(), any(), any());
    }

    @Test
    void 입금이_거절되면_보낸_사람에게_반환하고_실패를_한_번_알린다() {
        // when(...)으로 다시 걸면 setUp의 가짜 응답이 한 번 실행된다
        doAnswer(call -> answer("입금", call, "A0002", "423"))
                .when(openBankingClient).deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any());
        when(openBankingClient.returnToSender(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(call -> succeed("반환", call));
        String eventId = newId();
        String body = event("T-" + contractId, newId(), ONE_ROW);

        send(eventId, body);
        send(eventId, body); // 같은 이벤트
        send(newId(), body); // 다른 이벤트, 같은 멱등 키
        waitUntilAllHandled();

        // 은행을 부를 때 트랜잭션이 없고, 그 단계는 다른 연결에서 보인다(이미 커밋됨)
        assertThat(bankCalls).containsExactly("출금 트랜잭션=false REQUESTED", "입금 트랜잭션=false REQUESTED",
                "반환 트랜잭션=false REQUESTED");
        assertThat(steps()).containsExactly(
                "WITHDRAW 1 SUCCEEDED 1000", "DEPOSIT 1 REJECTED 1000", "RETURN 1 SUCCEEDED 1000");
        long transferId = jdbcClient.sql("""
                SELECT sn FROM tb_rmt_t WHERE ctrt_sn = ? AND stts_cd = 'FAILED'
                   AND fail_cd = 'DEPOSIT_REJECTED_RETURNED' AND cmptn_dt IS NULL""")
                .param(contractId).query(Long.class).single();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM tb_rpmt_inst_d WHERE ctrt_sn = ?").param(contractId)
                .query(Long.class).single()).isZero();
        assertThat(events(contractId)).containsExactly("{\"requestNo\":\"T-" + contractId + "\",\"transferId\":" + transferId
                + ",\"contractId\":" + contractId + ",\"result\":\"FAILED\","
                + "\"failureCode\":\"DEPOSIT_REJECTED_RETURNED\",\"depositedAt\":null}");
        verify(openBankingClient).returnToSender(any(), any(), eq(transferId), eq(LENDER_FINTECH),
                eq(1000L), eq(1L), eq(LENDER_NAME), isNull());
    }

    @Test
    void 같은_송금이_여러_모양으로_또_와도_은행은_한_번씩만_부르고_다시_알리지_않는다() {
        String eventId = newId();
        String idemKey = newId();
        String body = event("T-" + contractId, idemKey, ONE_ROW);
        send(eventId, body);
        send(eventId, body); // 같은 이벤트
        send(newId(), body); // 다른 이벤트, 같은 멱등 키
        send(newId(), event("T-other-" + contractId, newId(), ONE_ROW)); // 같은 계약의 다른 키
        send(newId(), event("T-bad-" + contractId, newId(), "[]")); // 진행 중 · 끝난 송금이 있는데 일정이 틀린 요청
        waitUntilAllHandled();

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM tb_rmt_t WHERE ctrt_sn = ?").param(contractId)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(steps()).hasSize(2);
        assertThat(events(contractId)).singleElement().asString().contains("\"SUCCEEDED\"");
        verify(openBankingClient, times(1)).withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any());
        verify(openBankingClient, times(1)).deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any());
        verify(openBankingClient, times(1)).getBankStatuses();
        verifyNoMoreInteractions(openBankingClient);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "[null]", "[{\"label\":\"1\",\"dueDate\":\"2027-01-31\"}]",
            "[{\"label\":\"1\",\"amount\":1000}]", "[{\"dueDate\":\"2027-01-31\",\"amount\":1000}]"})
    void 일정이_비었거나_값이_빠지면_본문_오류가_아니라_실패로_알린다(String schedule) {
        send(newId(), event("T-" + contractId, newId(), schedule));

        await().until(() -> !events(contractId).isEmpty());

        assertThat(events(contractId)).containsExactly("{\"requestNo\":\"T-" + contractId + "\",\"transferId\":null,"
                + "\"contractId\":" + contractId + ",\"result\":\"FAILED\",\"failureCode\":null,\"depositedAt\":null}");
        verifyNoInteractions(openBankingClient);
    }

    @ParameterizedTest(name = "{1}")
    @CsvSource(delimiter = '|', value = {
            "\"amount\":1000,\"lender\" | \"amount\":\"가짜비밀\",\"lender\"",
            "{\"requestNo\" | 가짜비밀{\"requestNo\"",
            "\"dueDate\":\"2027-01-31\" | \"dueDate\":\"가짜비밀\"",
            "\"amount\":1000,\"lender\" | \"lender\"",
            "\"contractNo\":\"L-1\" | \"contractNo\":\" \"",
            "\"idemKey\" | \"other\"",
            "\"lender\" | \"other\"",
            "\"userId\":2, | ''",
            "\"name\":\"가짜받음\" | \"name\":null"})
    void 읽을_수_없거나_필수_칸이_빈_본문은_다시_하지_않고_DLT로_간다(String from, String to, CapturedOutput output) {
        String original = event("T-" + contractId, newId(), ONE_ROW);
        String body = original.replace(from, to);
        assertThat(body).isNotEqualTo(original);
        String eventId = newId();

        send(eventId, body);

        ConsumerRecord<String, String> dead = awaitDeadLetter(eventId);
        assertThat(dead.value()).isEqualTo(body);
        verify(recordInterceptor, times(1)).intercept(
                argThat(record -> record != null && eventId.equals(header(record, "eventId"))), any());
        dead.headers().forEach(header -> {
            if (header.key().startsWith("kafka_dlt-exception")) {
                assertThat(new String(header.value(), StandardCharsets.UTF_8))
                        .doesNotContain("가짜비밀", LENDER_NAME, BORROWER_NAME, LENDER_FINTECH, BORROWER_FINTECH);
            }
        });
        assertThat(output.getAll()).doesNotContain("가짜비밀", "\"requestNo\"");
        assertThat(events(contractId)).isEmpty();
        verifyNoInteractions(openBankingClient);
    }

    /** 보내는 사람은 901, 받는 사람은 902다. */
    private void banks(String lenderBank, String borrowerBank) {
        doAnswer(call -> inquiry(List.of(new Bank("901", lenderBank), new Bank("902", borrowerBank))))
                .when(openBankingClient).getBankStatuses();
    }

    private void accounts(Account... accounts) {
        doAnswer(call -> inquiry(List.of(accounts))).when(openBankingClient).getAccounts(BORROWER_SEQ_NO);
    }

    private <T> T inquiry(T answer) {
        inquiriesInTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
        return answer;
    }

    private TransferAnswer succeed(String name, InvocationOnMock call) {
        return answer(name, call, "A0000", "000");
    }

    private TransferAnswer answer(String name, InvocationOnMock call, String rspCode, String bankRspCode) {
        // 단계를 다른 연결로 읽는다. 거래번호와 요청 시각이 저장된 값과 같아야 찾아진다
        String status = stepRepository.findAll().stream()
                .filter(step -> step.getBankTranId().equals(call.getArgument(0))
                        && step.getRequestedAt().equals(call.getArgument(1)))
                .map(step -> step.getStatus().name()).findFirst().orElse("없음");
        bankCalls.add(name + " 트랜잭션=" + TransactionSynchronizationManager.isActualTransactionActive() + " " + status);
        return new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, "20261229003001456");
    }

    /** 뒤에 표시용 이벤트를 하나 더 보내고, 그것이 처리될 때까지 기다린다. 파티션이 1개라 앞의 것은 모두 끝나 있다. */
    private void waitUntilAllHandled() {
        long marker = CONTRACT_IDS.incrementAndGet();
        send(newId(), event("T-marker", newId(), "[]").replace("\"contractId\":" + contractId, "\"contractId\":" + marker));
        await().until(() -> !events(marker).isEmpty());
    }

    private void send(String eventId, String body) {
        ProducerRecord<String, String> record =
                new ProducerRecord<>("disburse-requested", String.valueOf(contractId), body);
        record.headers().add("eventId", eventId.getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).join();
    }

    /** contract가 보내는 모양. 모르는 칸(added)도 하나 있다. */
    private String event(String requestNo, String idemKey, String schedule) {
        return """
                {"requestNo":"%s","idemKey":"%s","contractId":%d,"contractNo":"L-1","amount":1000,\
                "lender":{"userId":1,"fintechUseNum":"%s","name":"%s"},\
                "borrower":{"userId":2,"fintechUseNum":"%s","name":"%s"},"schedule":%s,"added":{"x":1}}"""
                .formatted(requestNo, idemKey, contractId, LENDER_FINTECH, LENDER_NAME, BORROWER_FINTECH, BORROWER_NAME, schedule);
    }

    private ConsumerRecord<String, String> awaitDeadLetter(String eventId) {
        try (Consumer<String, String> consumer = consumerFactory.createConsumer("dlt-" + eventId, null)) {
            consumer.subscribe(List.of("disburse-requested.DLT"));
            long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (System.nanoTime() < end) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
                    if (eventId.equals(header(record, "eventId"))) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("DLT에 오지 않음");
    }

    private static String header(ConsumerRecord<?, ?> record, String name) {
        return new String(record.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
    }

    private static String newId() {
        return UUID.randomUUID().toString();
    }

    private List<String> steps() {
        return jdbcClient.sql("""
                SELECT CONCAT(s.stp_type_cd, ' ', s.stp_seq, ' ', s.stts_cd, ' ', s.amt)
                  FROM tb_rmt_stp_d s JOIN tb_rmt_t t ON t.sn = s.rmt_sn WHERE t.ctrt_sn = ? ORDER BY s.sn""")
                .param(contractId).query(String.class).list();
    }

    private List<String> events(long contractId) {
        return jdbcClient.sql("SELECT telgm_cn FROM tb_otbx_evt_t WHERE evt_type_cd = 'transfer-result' AND aggr_sn = ? ORDER BY sn")
                .param(contractId).query(String.class).list();
    }
}
