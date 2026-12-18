package com.br.trade.client;

import org.springframework.stereotype.Component;

/**
 * 외부 오픈뱅킹 호출 스텁. 실제 RestClient 구현으로 교체한다.
 */
@Component
public class StubOpenBankingApiClient implements OpenBankingApiClient {
}
