-- 바로바로 trade_db V4 (2026-12-18) · 코드 값을 API 명세 이름에 맞춤 + 날짜 알림 표
-- 송금 용도 DISBURSEMENT → DISBURSE, REPAYMENT → REPAY (API TransferStatus.kind). 이 값을 쓰는 생성 칸 4개와 CHECK 3개를 같이 고친다.
-- CHECK는 고칠 수 없어 지우고, 값을 바꾼 뒤 생성 칸 식을 바꾸고 다시 건다. 생성 칸 값은 바꾸기 전과 같아 유일 제약 · FK는 그대로 맞는다.
-- 날짜 알림(API-TR-08 · 09 · 10 OverdueNote): 연체된 빌린 사람이 갚을 날짜를 알리고 빌려준 사람이 ACK · DECLINE으로 답한다. 추가만, 답만 한 번 채움.
ALTER TABLE tb_rmt_t DROP CONSTRAINT ck_rmt_inst, DROP CONSTRAINT ck_rmt_schdl, DROP CONSTRAINT ck_rmt_prps_cd;
UPDATE tb_rmt_t SET prps_cd = CASE prps_cd WHEN 'DISBURSEMENT' THEN 'DISBURSE' WHEN 'REPAYMENT' THEN 'REPAY' END WHERE prps_cd IN ('DISBURSEMENT', 'REPAYMENT');
ALTER TABLE tb_rmt_t
  MODIFY COLUMN actvtn_dtbn_key BIGINT GENERATED ALWAYS AS (CASE WHEN prps_cd = 'DISBURSE' AND stts_cd IN ('REQUESTED','UNKNOWN','RETURN_HELD','SUCCEEDED') THEN ctrt_sn END) STORED COMMENT '활성교부키',
  MODIFY COLUMN actvtn_rpmt_key BIGINT GENERATED ALWAYS AS (CASE WHEN prps_cd = 'REPAY' AND stts_cd IN ('REQUESTED','UNKNOWN','RETURN_HELD') THEN ctrt_sn END) STORED COMMENT '활성상환키',
  MODIFY COLUMN actvtn_inst_key BIGINT GENERATED ALWAYS AS (CASE WHEN prps_cd = 'REPAY' AND stts_cd <> 'FAILED' THEN inst_sn END) STORED COMMENT '활성회차키',
  MODIFY COLUMN inst_lck_flag TINYINT GENERATED ALWAYS AS (CASE WHEN prps_cd = 'REPAY' AND stts_cd <> 'FAILED' THEN 1 END) STORED COMMENT '회차잠금플래그',
  ADD CONSTRAINT ck_rmt_inst CHECK ((prps_cd = 'REPAY') = (inst_sn IS NOT NULL)),
  ADD CONSTRAINT ck_rmt_schdl CHECK (prps_cd <> 'DISBURSE' OR (schdl_cn IS NOT NULL AND JSON_TYPE(schdl_cn) = 'ARRAY' AND JSON_LENGTH(schdl_cn) >= 1)),
  ADD CONSTRAINT ck_rmt_prps_cd CHECK (prps_cd IN ('DISBURSE', 'REPAY'));

-- -----------------------------------------------------------------------------------------------------
-- tb_rpmt_prnmnt_noti_t · 상환예정알림거래
--   연체 때 빌린 사람이 보내는 날짜 알림과 빌려준 사람의 답 (API-TR-08 · 09 · 10, 12-18). 조건과 연체 상태는
--   바꾸지 않는다. 고쳐 보내면 새 줄이고 옛 줄은 남는다(추가만, 답만 한 번 채움)
--
-- 열 설명
--   sn               날짜 알림 ID (API OverdueNote.noteId)
--   ctrt_sn          계약 [→ contract_db.tb_ctrt_m.sn, 다른 서비스라 값만 저장]
--   rqstr_sn         보낸 회원 (연체된 빌린 사람) [→ user_db.tb_mbr_m.sn, 다른 서비스라 값만 저장]
--   rpmt_prnmnt_ymd  갚을 날짜 (API payDate)
--   rsn_cn           사정 (API reason, 50자까지, 선택)
--   msg_cn           보낼 말 (API message, 선택. 길이는 API에 없어 변경 요청의 보낼
--                    말(tb_chg_dmnd_t.rsn_cn)과 같은 200자로 둠)
--   arg_inst_cn      보낼 때 밀려 있던 회차 (API installments[]: installmentId · label
--                    · dueDate · amount). 뒤에 갚아도 바꾸지 않는 사본
--   rspns_cd         빌려준 사람의 답 (API answer): ACK (알겠어요) / DECLINE (거절하기). 답
--                    전이면 NULL
--   rspns_dt         답한 시각 (API answeredAt)
-- -----------------------------------------------------------------------------------------------------
CREATE TABLE tb_rpmt_prnmnt_noti_t (
  sn               BIGINT        NOT NULL  AUTO_INCREMENT                 COMMENT '일련번호',
  ctrt_sn          BIGINT        NOT NULL                                 COMMENT '계약일련번호',
  rqstr_sn         BIGINT        NOT NULL                                 COMMENT '요청자일련번호',
  rpmt_prnmnt_ymd  DATE          NOT NULL                                 COMMENT '상환예정일자',
  rsn_cn           VARCHAR(50)   NULL                                     COMMENT '사유내용',
  msg_cn           VARCHAR(200)  NULL                                     COMMENT '메시지내용',
  arg_inst_cn      JSON          NOT NULL                                 COMMENT '연체회차내용',
  rspns_cd         VARCHAR(10)   NULL                                     COMMENT '응답코드',
  rspns_dt         DATETIME(3)   NULL                                     COMMENT '응답일시',
  crt_dt           DATETIME(3)   NOT NULL  DEFAULT CURRENT_TIMESTAMP(3)   COMMENT '생성일시',
  mdfcn_dt         DATETIME(3)   NOT NULL  DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3)
      COMMENT '수정일시',

  -- 키
  PRIMARY KEY (sn),

  -- 규칙 (CHECK)
  CONSTRAINT ck_rpmt_prnmnt_noti_rspns_cd CHECK (rspns_cd IS NULL OR rspns_cd IN ('ACK', 'DECLINE')),
  CONSTRAINT ck_rpmt_prnmnt_noti_rspns CHECK ((rspns_cd IS NULL) = (rspns_dt IS NULL)),
  CONSTRAINT ck_rpmt_prnmnt_noti_inst CHECK (JSON_TYPE(arg_inst_cn) = 'ARRAY' AND JSON_LENGTH(arg_inst_cn) >= 1),

  -- 조회용 인덱스
  KEY ix_rpmt_prnmnt_noti_ctrt_sn_crt_dt (ctrt_sn, crt_dt)
) ENGINE=InnoDB COMMENT='상환예정알림거래';
