package com.br.trade.config;

import com.br.trade.dto.openbanking.OpenBankingMode;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.StringUtils;

/**
 * 오픈뱅킹 연동 실행 설정. 비밀값은 환경 변수로만 주입하고 저장소에는 이름만 둔다.
 * 아직 만들지 않은 모드는 실행 중 예외 대신 서버가 시작할 때 막는다.
 * 주소 · 키가 비어 있으면 다른 기능을 쓰는 로컬이 막히지 않게 경고만 남기고 켠다.
 *
 * @param baseUrl 모의 오픈뱅킹 주소
 * @param apiKey  모의 오픈뱅킹에 보내는 X-API-Key 값. 로그에 남기지 않는다
 * @param orgCode 이용기관코드 영문 대문자 · 숫자 10자. bank_tran_id 앞 10자리
 * @param contractAccountNum 약정계좌 번호(cntr_account_num). 로그에 남기지 않는다
 */
@Slf4j
@ConfigurationProperties(prefix = "br.openbanking")
public record OpenBankingProperties(
        OpenBankingMode mode,
        String baseUrl,
        String apiKey,
        String orgCode,
        String contractAccountNum
) {
    static final String DEFAULT_ORG_CODE = "M202612345";
    /** 모의에서 쓰는 가짜 번호. */
    static final String DEFAULT_CONTRACT_ACCOUNT_NUM = "0000000000";
    /** bank_tran_id 앞 10자리에 그대로 들어가고, 은행이 영문 대문자 · 숫자만 받는다. */
    private static final Pattern ORG_CODE_PATTERN = Pattern.compile("^[A-Z0-9]{10}$");

    public OpenBankingProperties {
        if (mode == null) {
            mode = OpenBankingMode.MOCK;
        }
        // TODO(P6~P7): TESTBED(authorizeUrl · state 발급, API-TR-12)를 만들면 이 검사를 뺀다
        if (mode == OpenBankingMode.TESTBED) {
            throw new IllegalStateException("br.openbanking.mode=TESTBED는 아직 지원하지 않습니다. MOCK으로 띄워 주세요.");
        }
        if (!StringUtils.hasText(orgCode)) {
            orgCode = DEFAULT_ORG_CODE;
        }
        if (!ORG_CODE_PATTERN.matcher(orgCode).matches()) {
            throw new IllegalStateException("br.openbanking.org-code는 영문 대문자 · 숫자 10자여야 합니다.");
        }
        if (!StringUtils.hasText(contractAccountNum)) {
            contractAccountNum = DEFAULT_CONTRACT_ACCOUNT_NUM;
        }
        if (!StringUtils.hasText(baseUrl)) {
            log.warn("br.openbanking.base-url(OPENBANKING_BASE_URL)이 비어 있습니다. 오픈뱅킹 호출은 실패합니다.");
        }
        // 받는 쪽도 설정 키를 strip()해서 비교한다. 줄바꿈이 남으면 헤더에 넣을 수 없어 요청이 실패한다
        if (apiKey != null) {
            apiKey = apiKey.strip();
        }
        if (!StringUtils.hasText(apiKey)) {
            log.warn("br.openbanking.api-key(OPENBANKING_API_KEY)가 비어 있습니다. 오픈뱅킹 호출은 401로 거절됩니다.");
        }
    }

    /** record 기본 toString은 값을 그대로 찍으므로 키는 가리고 약정계좌는 뺀다. */
    @Override
    public String toString() {
        return "OpenBankingProperties[mode=" + mode + ", baseUrl=" + baseUrl
                + ", apiKey=" + (StringUtils.hasText(apiKey) ? "****" : "(비어 있음)")
                + ", orgCode=" + orgCode + "]";
    }
}
