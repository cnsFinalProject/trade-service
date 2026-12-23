package com.br.trade.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.trade.config.OpenBankingProperties;
import com.br.trade.dto.openbanking.UserInfoResponse;
import com.br.trade.dto.openbanking.UserLookupRequest;
import com.br.trade.dto.openbanking.UserLookupResponse;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * 모의 오픈뱅킹을 부르는 단일 창구(외부 API라 RestClient). 오픈뱅킹을 부르는 서비스는 trade 하나다.
 * 매 요청에 X-API-Key를 싣는다. 키 값은 로그에 남기지 않는다.
 * 시간 제한 · 재시도 없음은 {@link com.br.trade.config.OpenBankingConfig}에서 builder에 건다.
 * 이체 호출 메서드(출금 · 입금 등)는 처음 쓰는 3.6.3에서 더한다.
 */
@Slf4j
public class OpenBankingClient {

    static final String API_KEY_HEADER = "X-API-Key";
    private static final String RSP_OK = "A0000";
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
        this.restClient = builder.build();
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
     * 응답이 없거나 5xx · 읽을 수 없는 본문이면 503. 4xx는 키나 주소를 잘못 쓴 것이라 500(common의 내부 호출과 같은 기준).
     * 예외 문장에는 응답 본문이나 주소(user_seq_no)가 들어갈 수 있어 예외 종류만 남긴다.
     */
    private static <T> T call(String api, RestClient.RequestHeadersSpec<?> request, Class<T> responseType) {
        T body;
        try {
            body = request.retrieve().body(responseType);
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

    RestClient restClient() {
        return restClient;
    }
}
