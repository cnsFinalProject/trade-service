-- 바로바로 trade_db V3 (2026-12-18) · 문서번호 칸 길이를 표준 도메인에 맞춤
-- 변경 뒤 일정의 문서번호는 차용증 버전 번호(contract tb_ctrt_ver_d.ver_doc_no, VARCHAR(40))를 받으므로 30자 칸을 40자로 늘린다.
-- 늘리기만 하므로 기존 값은 그대로 남는다. NULL 여부와 설명은 V2와 같다.
ALTER TABLE tb_rpmt_inst_d MODIFY COLUMN doc_no VARCHAR(40) NOT NULL COMMENT '문서번호';
ALTER TABLE tb_rmt_t MODIFY COLUMN doc_no VARCHAR(40) NOT NULL COMMENT '문서번호';
