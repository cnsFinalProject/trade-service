-- =====================================================================
-- 바로바로(Borrow) DB v1.4.2 · trade-service Flyway V5: 은행 거래번호 일련번호 시퀀스 (12-22, WBS 3.6.3)
--   은행 거래번호(bank_dlng_id, 20자) = 이용기관코드 10자 + 'U' + 일련번호 9자리. 이 시퀀스가 뒤 9자리를 준다.
--   trade Pod가 여럿이어도, 다시 켜도 같은 번호가 두 번 나오지 않게 DB가 번호를 나눠 준다.
--   1부터 1씩, 999999999에서 멈춘다(NOCYCLE: 다시 1로 돌지 않고 오류를 낸다).
--   번호를 미리 1000개씩 잡아 두므로(CACHE 기본값) DB가 다시 켜지면 건너뛰는 번호가 생길 수 있다. 겹치지만 않으면 되니 괜찮다.
--   앱 계정(trade_app)은 trade_db 전체에 INSERT 권한이 있어 따로 GRANT하지 않아도 NEXTVAL을 부를 수 있다.
--   사용: SELECT NEXTVAL(sq_bank_dlng_id);
-- =====================================================================
CREATE SEQUENCE sq_bank_dlng_id START WITH 1 INCREMENT BY 1 MINVALUE 1 MAXVALUE 999999999 NOCYCLE
  COMMENT='은행 거래번호 일련번호. bank_dlng_id 뒤 9자리';
