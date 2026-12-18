package com.br.trade.config;

import com.br.trade.dto.openbanking.OpenBankingMode;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 오픈뱅킹 연동 실행 설정. 비밀값은 환경 변수로만 주입하고 저장소에는 이름만 둔다.
 * 아직 만들지 않은 모드는 실행 중 예외 대신 서버가 시작할 때 막는다.
 */
@ConfigurationProperties(prefix = "br.openbanking")
public record OpenBankingProperties(
        OpenBankingMode mode
) {
    public OpenBankingProperties {
        if (mode == null) {
            mode = OpenBankingMode.MOCK;
        }
        // TODO(P6~P7): TESTBED(authorizeUrl · state 발급, API-TR-12)를 만들면 이 검사를 뺀다
        if (mode == OpenBankingMode.TESTBED) {
            throw new IllegalStateException("br.openbanking.mode=TESTBED는 아직 지원하지 않습니다. MOCK으로 띄워 주세요.");
        }
    }
}
