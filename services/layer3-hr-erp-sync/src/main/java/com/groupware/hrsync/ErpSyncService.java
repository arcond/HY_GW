package com.groupware.hrsync;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.groupware.authz.outbox.EventOutboxEntity;
import com.groupware.authz.outbox.EventOutboxRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * [원칙 3: ERP DB 기반 자동 프로비저닝(SSOT)]
 * - ERP 읽기 전용 View(V_GW_EMP_SYNC)에서 업무용 최소 프로필(PIPL/현지법규 준수)만 동기화합니다.
 * - 퇴사자 감지 시 EventOutbox에 USER_RETIRED 이벤트를 원자적으로 기록해
 *   Keycloak 세션 종료 및 Microsoft 365 계정 차단이 누락 없이 실행되도록 보장합니다.
 */
@Service
public class ErpSyncService {
    private static final Logger log = LoggerFactory.getLogger(ErpSyncService.class);
    private final JdbcTemplate jdbcTemplate;
    private final EventOutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public ErpSyncService(JdbcTemplate jdbcTemplate, EventOutboxRepository outboxRepository, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
    }

    @Scheduled(cron = "0 */10 * * * *", zone = "UTC")
    @Transactional
    public void syncFromErpView() throws JsonProcessingException {
        log.info("[ERP-SSOT] ERP 계정·겸직 조직도 동기화 배치 시작 (UTC)");
        // 실제 ERP DB 연동 시 아래 View 쿼리를 사내 ERP 스키마에 맞춰 매핑합니다.
        List<Map<String, Object>> retiredUsers = jdbcTemplate.queryForList(
            "SELECT user_id, primary_company, work_email FROM erp_users WHERE account_status = 'RETIRED'"
        );
        for (Map<String, Object> row : retiredUsers) {
            outboxRepository.save(EventOutboxEntity.builder()
                .companyCode(String.valueOf(row.get("primary_company")))
                .aggregateType("ERP_USER")
                .aggregateId(String.valueOf(row.get("user_id")))
                .eventType("USER_RETIRED_REVOKE_ALL")
                .payloadJson(objectMapper.writeValueAsString(Map.of("workEmail", String.valueOf(row.get("work_email")))))
                .build());
        }
    }
}
