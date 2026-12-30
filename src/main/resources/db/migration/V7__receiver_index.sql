-- Flyway V7 (2026-12-30): 송금 표에 받는 회원 인덱스를 더한다
--   홈 금액 요약과 상환 일정 조회(API-TR-01 · 02)가 내가 보냈거나 받은 대여 송금을 찾는다.
--   보낸 회원은 uk_rmt_sndr_mbr_sn_idem_key로 찾지만 받은 회원은 인덱스가 없어 표 전체를 읽었다.
ALTER TABLE tb_rmt_t ADD KEY ix_rmt_addrse_mbr_sn (addrse_mbr_sn);
