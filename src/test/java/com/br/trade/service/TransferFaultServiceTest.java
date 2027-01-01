package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.br.common.event.EventPublisher;
import com.br.common.event.ProcessedEvents;
import com.br.trade.client.OpenBankingClient;
import com.br.trade.client.UserClient;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.BankStatusListResponse.Bank;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.UserInfoResponse.Account;
import com.br.trade.dto.transfer.TransferFault;
import com.br.trade.dto.user.TransferAccountResponse;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepType;
import com.br.trade.event.DisburseRequestedListener;
import com.br.trade.repository.InstallmentRepository;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.stubbing.Answer;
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
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/**
 * 켜 둔 장애가 다음 송금 1건의 고른 단계에만 붙는지, 이벤트를 받는 곳부터 은행을 부르는 곳까지 본다. 은행만 가짜다.
 * 이벤트는 리스너를 직접 불러 넣고, Outbox 발행기는 이 슬라이스에 없어 로컬 Kafka로 나가지 않는다.
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnableConfigurationProperties(OpenBankingProperties.class)
@Import({TransferService.class, TransferResultService.class, ResultClassifier.class,
        BankStatusService.class, BankTranIdGenerator.class, EventPublisher.class, ProcessedEvents.class})
@ImportAutoConfiguration(JacksonAutoConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
@Testcontainers
class TransferFaultServiceTest {

    private static final long SENDER = 1;
    private static final long OTHER_SENDER = 3;
    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    private static final String SENDER_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    private static final Instant NOW = Instant.parse("2026-12-29T03:00:00Z");
    private static final TransferAnswer SUCCESS = received("A0000", "000");
    private static final TransferAnswer REJECTED = received("A0002", "423");

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferService transferService;
    @Autowired
    TransferResultService resultService;
    @Autowired
    ResultClassifier resultClassifier;
    @Autowired
    BankStatusService bankStatusService;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    InstallmentRepository installmentRepository;
    @Autowired
    JsonMapper jsonMapper;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoBean
    OpenBankingClient openBankingClient;

    private final Clock clock = mock(Clock.class);
    private final Map<TransferStepType, TransferAnswer> answers = new EnumMap<>(TransferStepType.class);
    /** 은행에 보낸 단계와 붙은 장애. */
    private final List<String> sent = new CopyOnWriteArrayList<>();
    private TransferFaultService faultService;
    private TransferSendService sendService;
    private DisburseRequestedListener listener;
    private int serial;

    @BeforeEach
    void setUp() {
        installmentRepository.deleteAllInBatch();
        stepRepository.deleteAllInBatch();
        transferRepository.deleteAllInBatch();
        jdbcClient.sql("DELETE FROM tb_otbx_evt_t").update();
        when(clock.instant()).thenReturn(NOW);
        for (TransferStepType type : TransferStepType.values()) {
            answers.put(type, SUCCESS);
        }
        when(openBankingClient.withdraw(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any(), any()))
                .thenAnswer(bank(TransferStepType.WITHDRAW));
        when(openBankingClient.deposit(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(bank(TransferStepType.DEPOSIT));
        when(openBankingClient.returnToSender(any(), any(), anyLong(), any(), anyLong(), anyLong(), any(), any()))
                .thenAnswer(bank(TransferStepType.RETURN));
        when(openBankingClient.getBankStatuses()).thenReturn(List.of(new Bank("901", "Y"), new Bank("902", "Y")));
        faultService = new TransferFaultService(clock);
        wire(faultService);
    }

    private void wire(TransferFaultService service) {
        sendService = new TransferSendService(transferRepository, openBankingClient, resultClassifier, resultService,
                bankStatusService, Optional.of(service));
        listener = new DisburseRequestedListener(transferService, sendService, jsonMapper,
                new OpenBankingProperties(null, "http://localhost:9999", "fake-test-key-0000", null, null));
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(SENDER_NAME, RECEIVER_NAME, SENDER_FINTECH, RECEIVER_FINTECH);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "WITHDRAW | WITHDRAW LATE, DEPOSIT null, RETURN null",
            "DEPOSIT | WITHDRAW null, DEPOSIT LATE, RETURN null",
            "RETURN | WITHDRAW null, DEPOSIT null, RETURN LATE"})
    void 켠_사람의_첫_송금에서_고른_단계에만_붙는다(TransferStepType step, String expected, CapturedOutput output) {
        answers.put(TransferStepType.DEPOSIT, REJECTED); // 반환까지 간다
        faultService.start(SENDER, step, TransferFault.LATE);

        disburse(OTHER_SENDER);
        assertSent("WITHDRAW null, DEPOSIT null, RETURN null");
        disburse(SENDER);
        assertSent(expected);
        long used = lastTransferId();
        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT null, RETURN null");

        assertThat(output.getAll())
                .containsPattern("WARN .*TransferFaultService .*켬 userId=1 step=" + step + " fault=LATE")
                .containsOnlyOnce("씀 userId=1 step=" + step + " fault=LATE transferId=" + used);
    }

    @Test
    void 반환을_골랐는데_입금이_성공하면_다음_송금에_남지_않는다() {
        faultService.start(SENDER, TransferStepType.RETURN, TransferFault.REJECT);

        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT null");

        answers.put(TransferStepType.DEPOSIT, REJECTED);
        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT null, RETURN null");
    }

    @Test
    void 입금을_골랐는데_출금이_거절되면_다음_송금에_남지_않는다() {
        faultService.start(SENDER, TransferStepType.DEPOSIT, TransferFault.REJECT);
        answers.put(TransferStepType.WITHDRAW, REJECTED);

        disburse(SENDER);
        assertSent("WITHDRAW null");

        answers.put(TransferStepType.WITHDRAW, SUCCESS);
        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT null");
    }

    @ParameterizedTest(name = "켠 뒤 {0}ms → {1}")
    @CsvSource({"599999, REJECT", "600000, null"})
    void 딱_10분이_되면_꺼진다(long millis, String fault) {
        faultService.start(SENDER, TransferStepType.WITHDRAW, TransferFault.REJECT);

        when(clock.instant()).thenReturn(NOW.plusMillis(millis));
        disburse(SENDER);

        assertSent("WITHDRAW " + fault + ", DEPOSIT null");
    }

    @Test
    void 두_번_켜면_나중_것이_쓰이고_10분도_새로_센다() {
        faultService.start(SENDER, TransferStepType.WITHDRAW, TransferFault.REJECT);
        when(clock.instant()).thenReturn(NOW.plus(Duration.ofMinutes(9)));
        faultService.start(SENDER, TransferStepType.DEPOSIT, TransferFault.LATE);

        when(clock.instant()).thenReturn(NOW.plus(Duration.ofMinutes(18)));
        disburse(SENDER);

        assertSent("WITHDRAW null, DEPOSIT LATE");
    }

    @RepeatedTest(10)
    void 같은_사람의_송금_두_건이_동시에_나가도_한_건에만_붙는다() throws Exception {
        faultService.start(SENDER, TransferStepType.WITHDRAW, TransferFault.NO_RESPONSE_AFTER);
        CyclicBarrier together = new CyclicBarrier(2);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            List<Future<?>> calls = Stream.of(record(SENDER), record(SENDER)).<Future<?>>map(record -> executor.submit(() -> {
                together.await(10, TimeUnit.SECONDS);
                listener.on(record);
                return null;
            })).toList();
            for (Future<?> call : calls) {
                call.get(30, TimeUnit.SECONDS);
            }
        }

        assertThat(sent).containsExactlyInAnyOrder(
                "WITHDRAW NO_RESPONSE_AFTER", "WITHDRAW null", "DEPOSIT null", "DEPOSIT null");
    }

    @Test
    void 한_분_작업이_이어_보내는_이체에는_안_붙고_켜_둔_장애가_남는다() {
        answers.put(TransferStepType.DEPOSIT, TransferAnswer.without(TransferDelivery.NOT_SENT));
        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT null");
        answers.put(TransferStepType.WITHDRAW, TransferAnswer.without(TransferDelivery.NO_RESPONSE));
        disburse(SENDER);
        assertSent("WITHDRAW null");
        TransferStep unknown = lastStep();
        faultService.start(SENDER, TransferStepType.DEPOSIT, TransferFault.LATE);
        answers.put(TransferStepType.WITHDRAW, SUCCESS);
        answers.put(TransferStepType.DEPOSIT, SUCCESS);
        TransferRecoveryService recoveryService = new TransferRecoveryService(
                transferRepository, openBankingClient, resultClassifier, resultService, sendService);
        when(openBankingClient.inquireResult(any(), any(), any(), anyLong())).thenReturn(SUCCESS);

        stepRepository.findResendable().forEach(recoveryService::resend);
        assertSent("DEPOSIT null");
        recoveryService.confirm(unknown);
        assertSent("DEPOSIT null");

        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT LATE");
    }

    @Test
    void 재반환에는_안_붙고_켜_둔_장애가_남는다() {
        answers.put(TransferStepType.DEPOSIT, REJECTED);
        answers.put(TransferStepType.RETURN, REJECTED);
        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT null, RETURN null");
        faultService.start(SENDER, TransferStepType.RETURN, TransferFault.LATE);
        UserClient userClient = mock(UserClient.class);
        when(userClient.getTransferAccount(SENDER))
                .thenReturn(new TransferAccountResponse(SENDER_FINTECH, "901", SENDER_NAME));

        new TransferReturnRetryService(transferRepository, new PrimaryAccountService(userClient), resultService,
                sendService, new SyncTaskExecutor())
                .retry(lastTransferId(), 9);
        assertSent("RETURN null");

        disburse(SENDER);
        assertSent("WITHDRAW null, DEPOSIT null, RETURN LATE");
    }

    @Test
    void 이미_처리한_이벤트와_접수하지_못한_요청은_은행을_안_부르고_켜_둔_장애가_남는다() {
        ConsumerRecord<String, String> handled = record(SENDER);
        listener.on(handled);
        assertSent("WITHDRAW null, DEPOSIT null");
        faultService.start(SENDER, TransferStepType.WITHDRAW, TransferFault.REJECT);

        listener.on(handled);
        listener.on(record(SENDER, "[]")); // 일정이 없어 접수하지 못한다
        assertThat(sent).isEmpty();

        disburse(SENDER);
        assertSent("WITHDRAW REJECT, DEPOSIT null");
    }

    @Test
    void 받는_은행_점검으로_막히면_켜_둔_장애가_남는다() {
        jdbcClient.sql("INSERT IGNORE INTO tb_opbk_user_tkn_m (mbr_sn, opbk_user_no) VALUES (2, '9900000002')").update();
        when(openBankingClient.getAccounts("9900000002"))
                .thenReturn(List.of(new Account(RECEIVER_FINTECH, "902", "가짜은행 B", "902-***-***002", RECEIVER_NAME)));
        when(openBankingClient.getBankStatuses()).thenReturn(List.of(new Bank("901", "Y"), new Bank("902", "E")));
        faultService.start(SENDER, TransferStepType.WITHDRAW, TransferFault.REJECT);

        disburse(SENDER);
        assertThat(sent).isEmpty();
        assertThat(transferRepository.findStatus(lastTransferId())).hasToString("Optional[FAILED]");

        when(openBankingClient.getBankStatuses()).thenReturn(List.of(new Bank("901", "Y"), new Bank("902", "Y")));
        disburse(SENDER);
        assertSent("WITHDRAW REJECT, DEPOSIT null");
    }

    @ParameterizedTest
    @EnumSource
    void 네_가지_장애가_모두_그대로_넘어간다(TransferFault fault) {
        faultService.start(SENDER, TransferStepType.DEPOSIT, fault);

        disburse(SENDER);

        assertSent("WITHDRAW null, DEPOSIT " + fault);
    }

    @Test
    void 장애를_꺼내다_예외가_나도_장애_없이_끝까지_보낸다(CapturedOutput output) {
        TransferFaultService broken = mock(TransferFaultService.class);
        when(broken.take(anyLong(), anyLong())).thenThrow(new IllegalStateException("예외 문장"));
        wire(broken);

        disburse(SENDER);

        assertSent("WITHDRAW null, DEPOSIT null");
        assertThat(transferRepository.findStatus(lastTransferId())).hasToString("Optional[SUCCEEDED]");
        assertThat(output.getAll())
                .containsPattern("ERROR .*TransferSendService .*transferId=" + lastTransferId() + " IllegalStateException")
                .doesNotContain("예외 문장");
    }

    private Answer<TransferAnswer> bank(TransferStepType type) {
        return call -> {
            sent.add(type + " " + call.getArgument(call.getArguments().length - 1));
            return answers.get(type);
        };
    }

    /** 지난번 확인 뒤에 은행에 보낸 것. */
    private void assertSent(String expected) {
        assertThat(sent).containsExactly(expected.split(", "));
        sent.clear();
    }

    private void disburse(long senderId) {
        listener.on(record(senderId));
    }

    private ConsumerRecord<String, String> record(long senderId) {
        return record(senderId, "[{\"label\":\"1\",\"dueDate\":\"2027-01-31\",\"amount\":1000}]");
    }

    /** 부를 때마다 새 계약 · 새 멱등 키 · 새 이벤트다. */
    private ConsumerRecord<String, String> record(long senderId, String schedule) {
        int contractId = ++serial;
        ConsumerRecord<String, String> record = new ConsumerRecord<>("disburse-requested", 0, contractId,
                String.valueOf(contractId), """
                {"requestNo":"T-%d","idemKey":"%s","contractId":%d,"contractNo":"L-1","amount":1000,\
                "lender":{"userId":%d,"fintechUseNum":"%s","name":"%s"},\
                "borrower":{"userId":2,"fintechUseNum":"%s","name":"%s"},"schedule":%s}"""
                .formatted(contractId, UUID.randomUUID(), contractId, senderId, SENDER_FINTECH, SENDER_NAME,
                        RECEIVER_FINTECH, RECEIVER_NAME, schedule));
        record.headers().add("eventId", UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        return record;
    }

    private TransferStep lastStep() {
        return stepRepository.findFirstByTransferIdOrderByIdDesc(lastTransferId()).orElseThrow();
    }

    private long lastTransferId() {
        return jdbcClient.sql("SELECT MAX(sn) FROM tb_rmt_t").query(Long.class).single();
    }

    private static TransferAnswer received(String rspCode, String bankRspCode) {
        return new TransferAnswer(TransferDelivery.RECEIVED, rspCode, bankRspCode, "20261230103001456");
    }
}
