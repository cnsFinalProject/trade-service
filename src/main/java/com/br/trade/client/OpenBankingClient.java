package com.br.trade.client;

import com.br.trade.config.OpenBankingProperties;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * 모의 오픈뱅킹을 부르는 단일 창구(외부 API라 RestClient). 오픈뱅킹을 부르는 서비스는 trade 하나다.
 * 매 요청에 X-API-Key를 싣는다. 키 값은 로그에 남기지 않는다.
 * 시간 제한 · 재시도 없음은 {@link com.br.trade.config.OpenBankingConfig}에서 builder에 건다.
 * 오픈뱅킹 API 호출 메서드(user/me, 출금 · 입금 이체 등)는 처음 쓰는 3.6.1.2 · 3.6.3에서 더한다.
 */
public class OpenBankingClient {

    static final String API_KEY_HEADER = "X-API-Key";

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

    RestClient restClient() {
        return restClient;
    }
}
