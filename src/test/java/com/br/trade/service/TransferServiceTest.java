package com.br.trade.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;

import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.transfer.TransferDisburseRequest;
import com.br.trade.dto.transfer.TransferDisburseRequest.Party;
import com.br.trade.entity.Transfer;
import com.br.trade.entity.TransferStatus;
import com.br.trade.entity.TransferStep;
import com.br.trade.entity.TransferStepStatus;
import com.br.trade.entity.TransferStepType;
import com.br.trade.repository.TransferRepository;
import com.br.trade.repository.TransferStepRepository;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.utility.DockerImageName;

// NOT_SUPPORTED: 테스트 트랜잭션 없이 서비스가 진짜로 커밋 · 롤백한 결과를 본다
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnableConfigurationProperties(OpenBankingProperties.class)
@Import({TransferService.class, BankTranIdGenerator.class})
@ExtendWith(OutputCaptureExtension.class)
@Testcontainers
class TransferServiceTest {

    private static final String KEY_1 = "00000000-0000-0000-0000-000000000001";
    private static final String KEY_2 = "00000000-0000-0000-0000-000000000002";
    private static final String SENDER_NAME = "가짜보냄";
    private static final String RECEIVER_NAME = "가짜받음";
    private static final String SENDER_FINTECH = "120202699999999999999901";
    private static final String RECEIVER_FINTECH = "120202699999999999999902";
    private static final String OTHER_NAME = "가짜다름";
    private static final String OTHER_FINTECH = "120202699999999999999903";
    private static final String SCHEDULE = "[{\"label\":\"1회차\", \"amount\":1000}]";

    @Container
    @ServiceConnection
    static MariaDBContainer mariaDb = new MariaDBContainer(DockerImageName.parse("mariadb:11.4"));

    @Autowired
    TransferService transferService;
    @Autowired
    TransferRepository transferRepository;
    @Autowired
    TransferStepRepository stepRepository;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoSpyBean
    BankTranIdGenerator bankTranIdGenerator;

    @BeforeEach
    void setUp() {
        stepRepository.deleteAllInBatch();
        transferRepository.deleteAllInBatch();
    }

    @AfterEach
    void 로그에_이름과_핀테크이용번호가_없다(CapturedOutput output) {
        assertThat(output.getAll())
                .doesNotContain(SENDER_NAME, RECEIVER_NAME, SENDER_FINTECH, RECEIVER_FINTECH);
    }

    @Test
    void 처음_접수하면_송금과_출금_단계가_1줄씩_저장된다() {
        TransferStep step = transferService.acceptDisbursement(request("T-1", KEY_1, 10, 1000)).orElseThrow();

        assertThat(step.getBankTranId()).hasSize(20);
        Transfer transfer = onlyTransfer();
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.REQUESTED);
        assertThat(transfer.getSchedule()).isEqualTo(SCHEDULE);
        assertThat(transfer.getSenderName()).isEqualTo(SENDER_NAME);
        assertThat(transfer.getReceiverName()).isEqualTo(RECEIVER_NAME);
        assertThat(transfer.getSenderFintechUseNum()).isEqualTo(SENDER_FINTECH);
        assertThat(transfer.getReceiverFintechUseNum()).isEqualTo(RECEIVER_FINTECH);

        assertThat(stepRepository.count()).isEqualTo(1);
        TransferStep saved = stepRepository.findById(step.getId()).orElseThrow();
        assertThat(saved.getTransferId()).isEqualTo(transfer.getId());
        assertThat(saved.getType()).isEqualTo(TransferStepType.WITHDRAW);
        assertThat(saved.getSeq()).isEqualTo(1);
        assertThat(saved.getStatus()).isEqualTo(TransferStepStatus.REQUESTED);
        assertThat(saved.getBankTranId()).isEqualTo(step.getBankTranId());
        assertThat(saved.getFintechUseNum()).isEqualTo(SENDER_FINTECH);
        assertThat(saved.getAmount()).isEqualTo(1000);
        // 결과조회에 그대로 넘기는 값이라 돌려준 값과 저장된 값이 같아야 한다
        assertThat(saved.getRequestedAt()).isEqualTo(step.getRequestedAt()).isEqualTo(transfer.getRequestedAt());
    }

    @Test
    void 같은_키_같은_내용이_또_오면_빈_값이고_줄이_늘지_않는다(CapturedOutput output) {
        accept(request("T-1", KEY_1, 10, 1000));

        assertThat(transferService.acceptDisbursement(request("T-1", KEY_1, 10, 1000))).isEmpty();

        assertOneEach();
        assertThat(output.getAll()).doesNotContainPattern("ERROR .*TransferService ");
    }

    @Test
    void 같은_키_다른_금액이면_빈_값이고_첫_송금이_그대로다(CapturedOutput output) {
        accept(request("T-1", KEY_1, 10, 1000));

        assertThat(transferService.acceptDisbursement(request("T-1", KEY_1, 10, 2000))).isEmpty();

        assertOneEach();
        assertThat(onlyTransfer().getAmount()).isEqualTo(1000);
        assertThat(output.getAll())
                .containsPattern("ERROR .*TransferService .*transferId=" + onlyTransfer().getId() + " contractId=10");
    }

    @Test
    void 같은_키로_요청번호나_계약이_달라도_빈_값이고_ERROR가_남는다(CapturedOutput output) {
        accept(request("T-1", KEY_1, 10, 1000));

        assertThat(transferService.acceptDisbursement(request("T-2", KEY_1, 10, 1000))).isEmpty();
        assertThat(transferService.acceptDisbursement(request("T-1", KEY_1, 11, 1000))).isEmpty();

        assertOneEach();
        assertThat(output.getAll().split("내용이 다른 대여 송금이 옴", -1)).hasSize(3);
    }

    static List<Arguments> 한_칸만_다른_접수_값() {
        Party sender = new Party(1, SENDER_FINTECH, SENDER_NAME);
        Party receiver = new Party(2, RECEIVER_FINTECH, RECEIVER_NAME);
        return List.of(
                Arguments.of("contractNo", sameKey("L-다름", sender, receiver, SCHEDULE)),
                Arguments.of("받는 사람 userId",
                        sameKey("L-10", sender, new Party(9, RECEIVER_FINTECH, RECEIVER_NAME), SCHEDULE)),
                Arguments.of("보내는 사람 fintechUseNum",
                        sameKey("L-10", new Party(1, OTHER_FINTECH, SENDER_NAME), receiver, SCHEDULE)),
                Arguments.of("받는 사람 fintechUseNum",
                        sameKey("L-10", sender, new Party(2, OTHER_FINTECH, RECEIVER_NAME), SCHEDULE)),
                Arguments.of("보내는 사람 name",
                        sameKey("L-10", new Party(1, SENDER_FINTECH, OTHER_NAME), receiver, SCHEDULE)),
                Arguments.of("받는 사람 name",
                        sameKey("L-10", sender, new Party(2, RECEIVER_FINTECH, OTHER_NAME), SCHEDULE)),
                Arguments.of("schedule", sameKey("L-10", sender, receiver, "[{\"label\":\"1회차\", \"amount\":999}]")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("한_칸만_다른_접수_값")
    void 같은_키인데_한_칸만_달라도_빈_값이고_ERROR가_남고_첫_송금이_그대로다(
            String field, TransferDisburseRequest changed, CapturedOutput output) {
        accept(request("T-1", KEY_1, 10, 1000));

        assertThat(transferService.acceptDisbursement(changed)).isEmpty();

        assertOneEach();
        Transfer first = onlyTransfer();
        assertThat(first.getContractNo()).isEqualTo("L-10");
        assertThat(first.getReceiverId()).isEqualTo(2);
        assertThat(first.getSenderName()).isEqualTo(SENDER_NAME);
        assertThat(first.getReceiverName()).isEqualTo(RECEIVER_NAME);
        assertThat(first.getSenderFintechUseNum()).isEqualTo(SENDER_FINTECH);
        assertThat(first.getReceiverFintechUseNum()).isEqualTo(RECEIVER_FINTECH);
        assertThat(first.getSchedule()).isEqualTo(SCHEDULE);
        assertThat(output.getAll())
                .containsPattern("ERROR .*TransferService .*transferId=" + first.getId() + " contractId=10")
                .doesNotContain(OTHER_NAME, OTHER_FINTECH);
    }

    @Test
    void 다른_사람의_같은_키는_새_송금이_된다() {
        accept(request("T-1", KEY_1, 10, 1000));

        accept(new TransferDisburseRequest("T-2", KEY_1, 11, "L-11", 1000,
                new Party(3, SENDER_FINTECH, SENDER_NAME), new Party(2, RECEIVER_FINTECH, RECEIVER_NAME), SCHEDULE));

        assertThat(transferRepository.count()).isEqualTo(2);
        assertThat(stepRepository.count()).isEqualTo(2);
    }

    @ParameterizedTest
    @EnumSource(value = TransferStatus.class, names = "FAILED", mode = EnumSource.Mode.EXCLUDE)
    void 실패하지_않은_송금이_있는_계약은_다른_키로_와도_빈_값이다(TransferStatus before, CapturedOutput output) {
        accept(request("T-1", KEY_1, 10, 1000));
        moveOnlyTransferTo(before);

        assertThat(transferService.acceptDisbursement(request("T-2", KEY_2, 10, 1000))).isEmpty();

        assertOneEach();
        assertThat(onlyTransfer().getStatus()).isEqualTo(before);
        assertThat(output.getAll())
                .containsPattern("ERROR .*TransferService .*transferId=" + onlyTransfer().getId() + " contractId=10");
    }

    @Test
    void 앞_송금이_실패로_끝났으면_다른_키로_새로_만든다() {
        accept(request("T-1", KEY_1, 10, 1000));
        moveOnlyTransferTo(TransferStatus.FAILED);

        accept(request("T-2", KEY_2, 10, 1000));

        assertThat(transferRepository.count()).isEqualTo(2);
        assertThat(stepRepository.count()).isEqualTo(2);
    }

    @Test
    void 실패로_끝난_송금과_같은_키면_빈_값이다() {
        accept(request("T-1", KEY_1, 10, 1000));
        moveOnlyTransferTo(TransferStatus.FAILED);

        assertThat(transferService.acceptDisbursement(request("T-1", KEY_1, 10, 1000))).isEmpty();

        assertOneEach();
    }

    @ParameterizedTest
    @ValueSource(strings = {KEY_1, KEY_2}) // 같은 키 / 같은 계약의 다른 키
    void 동시에_두_번_와도_1건씩만_남고_진_쪽이_다시_부르면_빈_값이다(String secondKey) throws Exception {
        // 거래번호는 두 검사를 지난 뒤에 받는다. 여기서 서로 기다리게 해 저장이 반드시 겹치게 한다
        CyclicBarrier bothChecked = new CyclicBarrier(2);
        doAnswer(call -> {
            bothChecked.await(10, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(bankTranIdGenerator).next();
        TransferDisburseRequest first = request("T-1", KEY_1, 10, 1000);
        TransferDisburseRequest second = request(secondKey.equals(KEY_1) ? "T-1" : "T-2", secondKey, 10, 1000);

        int accepted = 0;
        TransferDisburseRequest lost = null;
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Callable<Optional<TransferStep>> callFirst = () -> transferService.acceptDisbursement(first);
            Callable<Optional<TransferStep>> callSecond = () -> transferService.acceptDisbursement(second);
            List<Future<Optional<TransferStep>>> results = executor.invokeAll(List.of(callFirst, callSecond));
            for (int i = 0; i < 2; i++) {
                try {
                    assertThat(results.get(i).get()).isPresent();
                    accepted++;
                } catch (ExecutionException e) {
                    // 유일 제약 또는 교착. 어느 쪽이든 진 쪽은 모두 되돌려진다
                    assertThat(e.getCause()).isInstanceOf(DataAccessException.class);
                    lost = i == 0 ? first : second;
                }
            }
        }

        assertThat(accepted).isEqualTo(1);
        assertOneEach();
        assertThat(transferService.acceptDisbursement(lost)).isEmpty();
        assertOneEach();
    }

    @Test
    void 출금_단계_저장이_실패하면_송금도_남지_않는다() {
        String used = accept(request("T-1", KEY_1, 10, 1000)).getBankTranId();
        // 이미 쓴 거래번호가 다시 나오게 해 출금 단계만 유일 제약에 걸리게 한다
        jdbcClient.sql("ALTER SEQUENCE sq_bank_dlng_id RESTART WITH " + Long.parseLong(used.substring(11))).update();

        assertThatThrownBy(() -> transferService.acceptDisbursement(request("T-2", KEY_2, 11, 1000)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("uk_rmt_stp_bank_dlng_id");

        assertOneEach();
        assertThat(onlyTransfer().getContractId()).isEqualTo(10);
    }

    @Test
    void 접수_값의_toString에_이름과_핀테크이용번호가_없다() {
        assertThat(request("T-1", KEY_1, 10, 1000).toString())
                .contains("T-1", "userId=1", "userId=2")
                .doesNotContain(SENDER_NAME, RECEIVER_NAME, SENDER_FINTECH, RECEIVER_FINTECH);
    }

    private static TransferDisburseRequest sameKey(String contractNo, Party sender, Party receiver, String schedule) {
        return new TransferDisburseRequest("T-1", KEY_1, 10, contractNo, 1000, sender, receiver, schedule);
    }

    private static TransferDisburseRequest request(String requestNo, String idemKey, long contractId, long amount) {
        return new TransferDisburseRequest(requestNo, idemKey, contractId, "L-" + contractId, amount,
                new Party(1, SENDER_FINTECH, SENDER_NAME), new Party(2, RECEIVER_FINTECH, RECEIVER_NAME), SCHEDULE);
    }

    private TransferStep accept(TransferDisburseRequest request) {
        return transferService.acceptDisbursement(request).orElseThrow();
    }

    private Transfer onlyTransfer() {
        List<Transfer> transfers = transferRepository.findAll();
        assertThat(transfers).hasSize(1);
        return transfers.getFirst();
    }

    private void assertOneEach() {
        assertThat(transferRepository.count()).isEqualTo(1);
        assertThat(stepRepository.count()).isEqualTo(1);
    }

    private void moveOnlyTransferTo(TransferStatus status) {
        long id = onlyTransfer().getId();
        Integer changed = transactionTemplate.execute(tx -> transferRepository.changeStatus(
                id, List.of(TransferStatus.REQUESTED), status, "SVC:trade-service"));
        assertThat(changed).isEqualTo(1);
    }
}
