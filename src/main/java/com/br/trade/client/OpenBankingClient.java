package com.br.trade.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.config.OpenBankingConfig;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.AccountBalanceResponse;
import com.br.trade.dto.openbanking.AccountLinkRequest;
import com.br.trade.dto.openbanking.AccountLinkResponse;
import com.br.trade.dto.openbanking.AccountTransactionListResponse;
import com.br.trade.dto.openbanking.BankStatusListResponse;
import com.br.trade.dto.openbanking.TransferAnswer;
import com.br.trade.dto.openbanking.TransferDelivery;
import com.br.trade.dto.openbanking.TransferDepositRequest;
import com.br.trade.dto.openbanking.TransferDepositResponse;
import com.br.trade.dto.openbanking.TransferResultRequest;
import com.br.trade.dto.openbanking.TransferWithdrawRequest;
import com.br.trade.dto.openbanking.TransferWithdrawResponse;
import com.br.trade.dto.openbanking.UserInfoResponse;
import com.br.trade.dto.openbanking.UserLookupRequest;
import com.br.trade.dto.openbanking.UserLookupResponse;
import com.br.trade.dto.transfer.TransferFault;
import com.br.trade.entity.TransferStepType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.core5.http.ConnectionRequestTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 모의 오픈뱅킹을 부르는 단일 창구(외부 API라 RestClient). 오픈뱅킹을 부르는 서비스는 trade 하나다.
 * 매 요청에 X-API-Key를 싣는다. 키 값은 로그에 남기지 않는다.
 * 연결 제한 · 재시도 없음 · 리다이렉트 안 따름은 {@link OpenBankingConfig}에서 builder에 걸고, 전체 2초 기한은 여기서 건다.
 * 계좌 조회 · 연결은 실패를 예외로, 이체와 이체결과조회는 {@link TransferAnswer}로 돌려준다.
 */
@Slf4j
public class OpenBankingClient {

    static final String API_KEY_HEADER = "X-API-Key";
    private static final String MOCK_FAULT_HEADER = "X-Mock-Fault";
    private static final String RSP_OK = "A0000";
    private static final String RSP_BANK_ERROR = "A0002";
    private static final String BANK_RSP_OK = "000";
    private static final String BANK_RSP_NO_ACCOUNT = "404";
    private static final int USER_SEQ_NO_LENGTH = 10; // 금결원 AN(10), opbk_user_no VARCHAR(10)

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter TRAN_DTIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter TRAN_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final int WITHDRAW_PRINT_CONTENT_LENGTH = 14;
    private static final int DEPOSIT_PRINT_CONTENT_LENGTH = 20;

    private final RestClient restClient;
    private final String contractAccountNum;

    public OpenBankingClient(RestClient.Builder builder, OpenBankingProperties properties) {
        // 비어 있으면 켜질 때 경고만 남기고(OpenBankingProperties) 호출은 실패하게 둔다
        if (StringUtils.hasText(properties.baseUrl())) {
            builder.baseUrl(properties.baseUrl());
        }
        if (StringUtils.hasText(properties.apiKey())) {
            builder.defaultHeader(API_KEY_HEADER, properties.apiKey());
        }
        // 기본 처리기는 4xx · 5xx만 예외로 만들어 3xx 본문을 정상 응답으로 읽는다
        this.restClient = builder
                .defaultStatusHandler(HttpStatusCode::is3xxRedirection, (request, response) -> {
                    throw new RestClientResponseException("오픈뱅킹이 리다이렉트로 답했습니다.",
                            response.getStatusCode(), response.getStatusText(), null, null, null);
                })
                .build();
        this.contractAccountNum = properties.contractAccountNum();
    }

    /** INT-OB-06 모의 사용자 찾기(모의 전용). 거절(A0000이 아님, 이름이 같은 사용자가 1명이 아님)이면 비어 있고, 번호가 없거나 10자가 아니면 500. */
    public Optional<String> findUserSeqNo(String userName) {
        UserLookupResponse response = call("INT-OB-06", restClient.post()
                .uri("/mock/users/lookup")
                .body(new UserLookupRequest(userName)), UserLookupResponse.class);
        if (!RSP_OK.equals(response.rspCode())) {
            return Optional.empty();
        }
        String userSeqNo = response.userSeqNo();
        if (userSeqNo == null || userSeqNo.length() != USER_SEQ_NO_LENGTH) {
            log.error("오픈뱅킹 응답 오류 INT-OB-06 user_seq_no가 없거나 {}자가 아님", USER_SEQ_NO_LENGTH);
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        return Optional.of(userSeqNo);
    }

    /** 사용자정보조회. 등록 계좌 목록을 주고(없으면 빈 목록), 거절(A0000이 아님)이면 500. */
    public List<UserInfoResponse.Account> getAccounts(String userSeqNo) {
        UserInfoResponse response = call("user/me", restClient.get()
                .uri("/v2.0/user/me?user_seq_no={userSeqNo}", userSeqNo), UserInfoResponse.class);
        if (!RSP_OK.equals(response.rspCode())) {
            log.error("오픈뱅킹 거절 user/me rsp_code={}", response.rspCode());
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        return response.resList() == null ? List.of() : response.resList();
    }

    /** INT-OB-05 참가은행 상태조회. 은행마다 지금 상태를 주고, 거절(A0000이 아님)이면 500. */
    public List<BankStatusListResponse.Bank> getBankStatuses() {
        BankStatusListResponse response = call("INT-OB-05", restClient.get()
                .uri("/v2.0/bank/status"), BankStatusListResponse.class);
        if (!RSP_OK.equals(response.rspCode())) {
            log.error("오픈뱅킹 거절 INT-OB-05 rsp_code={}", response.rspCode());
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        return response.resList() == null ? List.of() : response.resList();
    }

    /**
     * INT-OB-04 모의 계좌 연결(모의 전용). 등록됐으면(이미 등록된 계좌 포함) true, 그 은행에 등록할 계좌가 없으면 false.
     * 그 밖의 은행 오류(점검)는 503, 나머지 거절은 500.
     * TODO(결정필요): 모의 오픈뱅킹의 A0002 · 404 · A0999가 아직 가안이라, 바뀌면 여기도 맞춘다
     */
    public boolean linkAccount(String userSeqNo, String bankCode) {
        AccountLinkResponse response = call("INT-OB-04", restClient.post()
                .uri("/mock/accounts")
                .body(new AccountLinkRequest(userSeqNo, bankCode)), AccountLinkResponse.class);
        if (RSP_OK.equals(response.rspCode())) {
            return true;
        }
        if (!RSP_BANK_ERROR.equals(response.rspCode())) {
            log.error("오픈뱅킹 거절 INT-OB-04 bank={} rsp_code={}", bankCode, response.rspCode());
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        if (!BANK_RSP_NO_ACCOUNT.equals(response.bankRspCode())) {
            log.warn("은행 점검 등으로 연결 못 함 INT-OB-04 bank={} bank_rsp_code={}", bankCode, response.bankRspCode());
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return false;
    }

    /**
     * INT-OB-07 잔액조회. 출금 가능 금액을 주고, 은행 점검이면 비어 있다. 금액을 읽을 수 없으면 503, 그 밖의 거절은 500.
     * TODO(결정필요): 모의 오픈뱅킹의 잔액조회 결과 코드(점검 A0002 + 빈 값 · A0002 + 404 · A0999)가 가안이라, 바뀌면 여기도 맞춘다
     */
    public OptionalLong getAvailableAmount(String bankTranId, String fintechUseNum) {
        AccountBalanceResponse response = call("INT-OB-07", restClient.get()
                .uri("/v2.0/account/balance/fin_num?bank_tran_id={bankTranId}&fintech_use_num={fintechUseNum}"
                                + "&tran_dtime={tranDtime}",
                        bankTranId, fintechUseNum, Instant.now().atZone(KST).format(TRAN_DTIME)),
                AccountBalanceResponse.class);
        if (RSP_BANK_ERROR.equals(response.rspCode()) && !StringUtils.hasText(response.bankRspCode())) {
            return OptionalLong.empty();
        }
        if (!RSP_OK.equals(response.rspCode()) || !BANK_RSP_OK.equals(response.bankRspCode())) {
            log.error("오픈뱅킹 거절 INT-OB-07 bank_tran_id={} rsp_code={} bank_rsp_code={}",
                    bankTranId, response.rspCode(), response.bankRspCode());
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        try {
            return OptionalLong.of(Long.parseLong(response.availableAmt()));
        } catch (NumberFormatException e) {
            // 예외 문장에 받은 값(잔액)이 들어 있어 남기지 않는다
            log.warn("오픈뱅킹 응답 오류 INT-OB-07 출금 가능 금액을 읽을 수 없음 bank_tran_id={}", bankTranId);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
    }

    /**
     * INT-OB-08 거래내역조회 한 쪽(25건, 최근 것부터). from · to는 한국 날짜이고 둘 다 포함한다.
     * cursor는 앞쪽 응답의 beforInquiryTraceInfo이고, 첫 쪽이면 null이다. 은행 점검이면 503이다.
     * 첫 쪽에서는 befor_inquiry_trace_info를 빈 값으로도 보내지 않는다(금결원 규칙).
     */
    public AccountTransactionListResponse getTransactions(
            String bankTranId, String fintechUseNum, LocalDate from, LocalDate to, String cursor) {
        AccountTransactionListResponse response = call("INT-OB-08", restClient.get()
                .uri("/v2.0/account/transaction_list/fin_num?bank_tran_id={bankTranId}&fintech_use_num={fintechUseNum}"
                                + "&inquiry_type=A&inquiry_base=D&from_date={from}&to_date={to}&sort_order=D"
                                + "&tran_dtime={tranDtime}"
                                + (cursor == null ? "" : "&befor_inquiry_trace_info={cursor}"),
                        bankTranId, fintechUseNum, from.format(TRAN_DATE), to.format(TRAN_DATE),
                        Instant.now().atZone(KST).format(TRAN_DTIME), cursor),
                AccountTransactionListResponse.class);
        if (RSP_BANK_ERROR.equals(response.rspCode()) && !StringUtils.hasText(response.bankRspCode())) {
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (!RSP_OK.equals(response.rspCode()) || !BANK_RSP_OK.equals(response.bankRspCode())) {
            log.error("오픈뱅킹 거절 INT-OB-08 bank_tran_id={} rsp_code={} bank_rsp_code={}",
                    bankTranId, response.rspCode(), response.bankRspCode());
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        return response;
    }

    /**
     * INT-OB-01 출금이체. 부르기 전에 이 거래번호의 단계를 저장하고 커밋해야 한다(P1).
     * requestedAt은 그 단계에 저장 · 커밋한 요청 시각(tb_rmt_stp_d.dmnd_dt)을 그대로 넘긴다.
     * 결과조회가 그 날짜로 원거래를 찾으므로, 다시 구하면 0시를 걸칠 때 날짜가 어긋난다.
     * 예외를 던지지 않고 요청이 어디까지 갔는지로 답한다. 결과를 몰라도 다시 보내지 않는다(P2).
     * fault는 장애 시연(F-TR-21)이고, 평소에는 null이다. 입금 · 반환도 같다.
     */
    public TransferAnswer withdraw(String bankTranId, Instant requestedAt, long transferId, String fintechUseNum,
                                   long amount, long senderId, String senderName, String receiverName,
                                   TransferFault fault) {
        // TODO(결정필요): cntr_account_type · cntr_account_num · req_client_num에 넣을 값이 명세에 없다(입금 · 반환도 같음). 모의는 비었는지만 본다(가안)
        TransferWithdrawRequest request = new TransferWithdrawRequest(
                bankTranId,
                "N",
                contractAccountNum,
                "T" + transferId,
                fintechUseNum,
                printContent(receiverName, WITHDRAW_PRINT_CONTENT_LENGTH),
                String.valueOf(amount),
                requestedAt.atZone(KST).format(TRAN_DTIME),
                senderName,
                String.valueOf(senderId),
                "TR");
        TransferAnswer answer = transfer("이체", bankTranId, restClient.post()
                .uri("/v2.0/transfer/withdraw/fin_num")
                .headers(mockFault(fault))
                .body(request), TransferWithdrawResponse.class, body -> withdrawAnswer(bankTranId, body));
        log.info("오픈뱅킹 이체 INT-OB-01 bank_tran_id={} {} rsp_code={} bank_rsp_code={}",
                bankTranId, answer.delivery(), answer.rspCode(), answer.bankRspCode());
        return answer;
    }

    /** INT-OB-02 입금이체로 받는 사람에게 보낸다. fintechUseNum은 받는 사람 것이다. 부르는 규칙은 {@link #withdraw}와 같다(P1 · P2). */
    public TransferAnswer deposit(String bankTranId, Instant requestedAt, long transferId, String fintechUseNum,
                                  long amount, long senderId, String senderName, TransferFault fault) {
        return deposit(bankTranId, requestedAt, transferId, fintechUseNum, amount, senderId, senderName,
                printContent(senderName, DEPOSIT_PRINT_CONTENT_LENGTH), fault);
    }

    /** INT-OB-02 입금이체로 보낸 사람에게 돌려준다(반환). fintechUseNum은 보낸 사람 것이다. 부르는 규칙은 {@link #withdraw}와 같다(P1 · P2). */
    public TransferAnswer returnToSender(String bankTranId, Instant requestedAt, long transferId, String fintechUseNum,
                                         long amount, long senderId, String senderName, TransferFault fault) {
        return deposit(bankTranId, requestedAt, transferId, fintechUseNum, amount, senderId, senderName, "바로바로 반환",
                fault);
    }

    private TransferAnswer deposit(String bankTranId, Instant requestedAt, long transferId, String fintechUseNum,
                                   long amount, long senderId, String senderName, String printContent,
                                   TransferFault fault) {
        TransferDepositRequest request = new TransferDepositRequest(
                "N",
                contractAccountNum,
                "T" + transferId,
                "off",
                requestedAt.atZone(KST).format(TRAN_DTIME),
                "1",
                List.of(new TransferDepositRequest.Item(
                        "1",
                        bankTranId,
                        fintechUseNum,
                        printContent,
                        String.valueOf(amount),
                        senderName,
                        String.valueOf(senderId),
                        "TR")));
        TransferAnswer answer = transfer("이체", bankTranId, restClient.post()
                .uri("/v2.0/transfer/deposit/fin_num")
                .headers(mockFault(fault))
                .body(request), TransferDepositResponse.class, body -> singleItemAnswer("이체", bankTranId, body));
        log.info("오픈뱅킹 이체 INT-OB-02 bank_tran_id={} {} rsp_code={} bank_rsp_code={}",
                bankTranId, answer.delivery(), answer.rspCode(), answer.bankRspCode());
        return answer;
    }

    /**
     * INT-OB-03 이체결과조회. 결과를 모르는 이체를 같은 거래번호로 확정한다(P2). 답은 ResultClassifier.classifyResult로 나눈다.
     * 단계 종류 · 거래번호 · 요청 시각 · 금액은 단계에 저장한 값을 그대로 넘긴다. 다시 구하거나 계산하지 않는다.
     * 종류나 금액이 원거래와 다르면 오픈뱅킹이 계속 「처리 중」(A0001 + 400)으로 답해 확정되지 않는다.
     */
    public TransferAnswer inquireResult(TransferStepType stepType, String bankTranId, Instant requestedAt, long amount) {
        TransferResultRequest request = new TransferResultRequest(
                stepType == TransferStepType.WITHDRAW ? "1" : "2",
                Instant.now().atZone(KST).format(TRAN_DTIME),
                "1",
                List.of(new TransferResultRequest.Item(
                        "1",
                        bankTranId,
                        requestedAt.atZone(KST).format(TRAN_DATE),
                        String.valueOf(amount))));
        TransferAnswer answer = transfer("결과조회", bankTranId, restClient.post()
                .uri("/v2.0/transfer/result")
                .body(request), TransferDepositResponse.class, body -> singleItemAnswer("결과조회", bankTranId, body));
        log.info("오픈뱅킹 결과조회 INT-OB-03 bank_tran_id={} {} rsp_code={} bank_rsp_code={}",
                bankTranId, answer.delivery(), answer.rspCode(), answer.bankRspCode());
        return answer;
    }

    /** 장애가 없으면 헤더를 아예 싣지 않는다. 빈 값으로 실으면 모의 오픈뱅킹이 400으로 거절한다. */
    private static Consumer<HttpHeaders> mockFault(TransferFault fault) {
        return headers -> {
            if (fault != null) {
                headers.set(MOCK_FAULT_HEADER, fault.name());
            }
        };
    }

    /** 보낸 거래번호의 답이 아니면 성공이든 거절이든 코드를 믿을 수 없어 모름으로 둔다(P2). */
    private static TransferAnswer withdrawAnswer(String bankTranId, TransferWithdrawResponse body) {
        if (!bankTranId.equals(body.bankTranId())) {
            log.warn("오픈뱅킹 이체 응답이 보낸 1건과 맞지 않음 bank_tran_id={}", bankTranId);
            return TransferAnswer.without(TransferDelivery.NO_RESPONSE);
        }
        return new TransferAnswer(TransferDelivery.RECEIVED, body.rspCode(), body.bankRspCode(), body.apiTranDtm());
    }

    /** 보낸 1건의 답이 아니면 코드를 믿을 수 없어 모름으로 둔다(P2). */
    private static TransferAnswer singleItemAnswer(String action, String bankTranId, TransferDepositResponse body) {
        List<TransferDepositResponse.Item> items = body.resList();
        if (items == null || items.size() != 1 || items.getFirst() == null
                || !bankTranId.equals(items.getFirst().bankTranId())) {
            log.warn("오픈뱅킹 {} 응답이 보낸 1건과 맞지 않음 bank_tran_id={}", action, bankTranId);
            return TransferAnswer.without(TransferDelivery.NO_RESPONSE);
        }
        return new TransferAnswer(TransferDelivery.RECEIVED, body.rspCode(), items.getFirst().bankRspCode(), body.apiTranDtm());
    }

    /** 상대 이름이 들어가는 통장 적요. 길이를 넘으면 이름 뒤쪽을 자른다. */
    private static String printContent(String name, int maxLength) {
        String content = "바로바로 " + name;
        return content.substring(0, Math.min(content.length(), maxLength));
    }

    /** 이체와 이체결과조회가 함께 쓴다. action은 로그 구분용이다. 예외 문장에는 요청 · 응답 내용이 들어갈 수 있어 예외 종류만 남긴다. */
    private static <T> TransferAnswer transfer(String action, String bankTranId, RestClient.RequestHeadersSpec<?> request,
                                               Class<T> responseType, Function<T, TransferAnswer> toAnswer) {
        try {
            ResponseEntity<T> response = withinTotalTimeout(() -> request.retrieve().toEntity(responseType));
            T body = response.getBody();
            if (response.getStatusCode() != HttpStatus.OK || body == null) {
                return TransferAnswer.without(TransferDelivery.NO_RESPONSE);
            }
            return toAnswer.apply(body);
        } catch (RuntimeException e) {
            // 이미 나간 요청을 「안 나감」으로 보면 돈이 두 번 움직일 수 있다. 빈 연결을 못 얻은 이 예외 하나만 안 나간 것이다
            if (e instanceof ResourceAccessException && e.getCause() instanceof ConnectionRequestTimeoutException) {
                log.warn("오픈뱅킹 {} 요청이 나가지 않음 bank_tran_id={} {}", action, bankTranId, e.getCause().getClass().getSimpleName());
                return TransferAnswer.without(TransferDelivery.NOT_SENT);
            }
            if (e instanceof RestClientResponseException response && response.getStatusCode().is4xxClientError()) {
                // 키 · 주소 설정 오류라 사람이 고쳐야 한다(운영자 알람)
                log.error("오픈뱅킹 {} 호출 오류 bank_tran_id={} {}", action, bankTranId, e.getClass().getSimpleName());
                return TransferAnswer.without(TransferDelivery.CLIENT_ERROR);
            }
            log.warn("오픈뱅킹 {} 응답 없음 bank_tran_id={} {}", action, bankTranId, e.getClass().getSimpleName());
            return TransferAnswer.without(TransferDelivery.NO_RESPONSE);
        }
    }

    /**
     * 응답이 없거나 5xx · 3xx · 읽을 수 없는 본문이면 503. 4xx는 키나 주소를 잘못 쓴 것이라 500(common의 내부 호출과 같은 기준).
     * 예외 문장에는 응답 본문이나 주소(user_seq_no)가 들어갈 수 있어 예외 종류만 남긴다.
     */
    private static <T> T call(String api, RestClient.RequestHeadersSpec<?> request, Class<T> responseType) {
        T body;
        try {
            body = withinTotalTimeout(() -> request.retrieve().body(responseType));
        } catch (HttpClientErrorException e) {
            log.error("오픈뱅킹 호출 오류 {} status={}", api, e.getStatusCode().value());
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        } catch (RestClientException e) {
            log.warn("오픈뱅킹 호출 실패 {} {}", api, e.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        if (body == null) {
            log.warn("오픈뱅킹 응답 본문 없음 {}", api);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return body;
    }

    /**
     * 빈 연결 기다리기부터 본문을 다 받을 때까지 합쳐 2초. 읽기 제한은 「다음 데이터가 올 때까지」라 본문이 조금씩 오면 끝나지 않는다.
     * 호출을 가상 스레드에 맡긴다. 소켓을 읽던 가상 스레드는 interrupt를 받으면 소켓이 닫혀 요청도 끊긴다.
     * 여기서 만드는 예외에는 원인을 붙이지 않는다. 이미 나간 요청이 「안 나감」으로 보이면 안 된다.
     */
    private static <T> T withinTotalTimeout(Supplier<T> call) {
        FutureTask<T> task = new FutureTask<>(call::get);
        Thread.ofVirtual().name("openbanking-call").start(task);
        try {
            return task.get(OpenBankingConfig.TOTAL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            task.cancel(true);
            throw new ResourceAccessException("오픈뱅킹 호출 전체 기한을 넘겼습니다.");
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new ResourceAccessException("오픈뱅킹 호출을 기다리다 중단됐습니다.");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new IllegalStateException("오픈뱅킹 호출이 예상하지 못한 오류로 끝났습니다.");
        }
    }

    RestClient restClient() {
        return restClient;
    }
}
