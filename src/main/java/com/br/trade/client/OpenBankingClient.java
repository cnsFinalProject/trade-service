package com.br.trade.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.config.OpenBankingConfig;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.AccountLinkRequest;
import com.br.trade.dto.openbanking.AccountLinkResponse;
import com.br.trade.dto.openbanking.UserInfoResponse;
import com.br.trade.dto.openbanking.UserLookupRequest;
import com.br.trade.dto.openbanking.UserLookupResponse;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatusCode;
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
 * 이체 호출 메서드(출금 · 입금 등)는 처음 쓰는 3.6.3에서 더한다.
 */
@Slf4j
public class OpenBankingClient {

    static final String API_KEY_HEADER = "X-API-Key";
    private static final String RSP_OK = "A0000";
    private static final String RSP_BANK_ERROR = "A0002";
    private static final String BANK_RSP_NO_ACCOUNT = "404";
    private static final int USER_SEQ_NO_LENGTH = 10; // 금결원 AN(10), opbk_user_no VARCHAR(10)

    private final RestClient restClient;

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
