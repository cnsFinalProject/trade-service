package com.br.trade.config;

import com.br.trade.dto.openbanking.OpenBankingMode;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 오픈뱅킹 연동 실행 설정. 비밀값은 환경 변수로만 주입하고 저장소에는 이름만 둔다.
 */
@ConfigurationProperties(prefix = "br.openbanking")
public record OpenBankingProperties(
        OpenBankingMode mode,
        String appDeepLinkBase
) {
    public OpenBankingProperties {
        if (mode == null) {
            mode = OpenBankingMode.MOCK;
        }
        if (appDeepLinkBase == null) {
            appDeepLinkBase = "";
        }
    }
}
