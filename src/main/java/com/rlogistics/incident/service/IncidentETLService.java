package com.rlogistics.incident.service;

import com.rlogistics.incident.dto.IncidentExtraction;
import com.rlogistics.incident.entity.IncidentReport;
import com.rlogistics.incident.entity.NotificationStatus;
import com.rlogistics.incident.repository.IncidentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

@Service
public class IncidentETLService {

    private static final Logger log = LoggerFactory.getLogger(IncidentETLService.class);
    private static final Set<String> VALID_URGENCY = Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL");
    private static final Set<String> ALERT_URGENCY = Set.of("HIGH", "CRITICAL");

    private final ChatModel chatModel;
    private final IncidentRepository repository;
    private final ConsoleAlertService alertService;

    public IncidentETLService(ChatModel chatModel, IncidentRepository repository, ConsoleAlertService alertService) {
        this.chatModel = chatModel;
        this.repository = repository;
        this.alertService = alertService;
    }

    /**
     * Workflow chính xử lý sự cố end-to-end:
     * 1. Extract (Gọi LLM bóc tách)
     * 2. Validate (Kiểm chứng phòng thủ)
     * 3. Save Phase 1 (Lưu DB với status = PENDING)
     * 4. Check Urgency → Phát cảnh báo (nếu HIGH/CRITICAL)
     * 5. Update Phase 2 (Cập nhật notificationStatus)
     */
    public IncidentReport processReport(String rawMessage) {
        log.info(">>> [WORKFLOW] === BẮT ĐẦU XỬ LÝ SỰ CỐ ===");
        log.info(">>> [WORKFLOW] Tin nhắn thô: \"{}\"", rawMessage);

        // ===== BƯỚC 1: EXTRACT =====
        IncidentExtraction dto = extractFromLLM(rawMessage);
        log.info(">>> [WORKFLOW] Bóc tách DTO thành công: {}", dto);

        // ===== BƯỚC 2: VALIDATE =====
        validateExtraction(dto);
        log.info(">>> [WORKFLOW] Validation PASSED.");

        // ===== BƯỚC 3: SAVE PHASE 1 (Transaction 1) =====
        IncidentReport savedEntity = savePhase1(dto);
        log.info(">>> [WORKFLOW] Phase 1 - Lưu DB thành công. ID = {}, status = PENDING", savedEntity.getId());

        // ===== BƯỚC 4: CHECK URGENCY + PHÁT CẢNH BÁO =====
        // ===== BƯỚC 5: UPDATE PHASE 2 (Transaction 2) =====
        processAlertPhase(savedEntity);

        log.info(">>> [WORKFLOW] === KẾT THÚC XỬ LÝ SỰ CỐ === (ID={}, notificationStatus={})",
                savedEntity.getId(), savedEntity.getNotificationStatus());
        return savedEntity;
    }

    // --- Extract: Gọi LLM ---
    private IncidentExtraction extractFromLLM(String rawMessage) {
        var converter = new BeanOutputConverter<>(IncidentExtraction.class);
        String promptText = """
                Bạn là hệ thống phân tích sự cố vận tải tự động.
                CHỈ TRẢ VỀ JSON THUẦN, TUYỆT ĐỐI KHÔNG bọc trong markdown block.
                Tin nhắn: "%s"
                %s
                """.formatted(rawMessage, converter.getFormatInstructions());

        String response = chatModel.call(new Prompt(promptText)).getResult().getOutput().getContent();
        String cleaned = response.replaceAll("(?s)```(?:json)?\\s*", "").replaceAll("(?s)```\\s*$", "").trim();
        return converter.convert(cleaned);
    }

    // --- Validate ---
    private void validateExtraction(IncidentExtraction dto) {
        if (dto.orderCode() == null || dto.orderCode().isBlank())
            throw new IllegalArgumentException("orderCode không được trống.");
        if (dto.licensePlate() == null || dto.licensePlate().isBlank())
            throw new IllegalArgumentException("licensePlate không được trống.");
        if (dto.urgency() == null || !VALID_URGENCY.contains(dto.urgency().toUpperCase()))
            throw new IllegalArgumentException("urgency không hợp lệ: " + dto.urgency());
    }

    // --- Save Phase 1: Lưu Entity lần đầu với status PENDING ---
    @Transactional
    public IncidentReport savePhase1(IncidentExtraction dto) {
        IncidentReport entity = new IncidentReport();
        entity.setOrderCode(dto.orderCode());
        entity.setLicensePlate(dto.licensePlate());
        entity.setIncidentType(dto.incidentType());
        entity.setUrgency(dto.urgency().toUpperCase());
        entity.setDescription(dto.description());
        entity.setReportedAt(dto.reportedAt());
        entity.setNotificationStatus(NotificationStatus.PENDING);
        return repository.save(entity);
    }

    // --- Alert Phase: Kiểm tra urgency, phát cảnh báo, cập nhật status ---
    private void processAlertPhase(IncidentReport entity) {
        String urgency = entity.getUrgency();

        if (!ALERT_URGENCY.contains(urgency)) {
            // Mức LOW hoặc MEDIUM → không cần cảnh báo
            log.info(">>> [ALERT] Urgency = {} → Không yêu cầu cảnh báo khẩn cấp.", urgency);
            updateNotificationStatus(entity.getId(), NotificationStatus.NOT_REQUIRED);
            entity.setNotificationStatus(NotificationStatus.NOT_REQUIRED);
            return;
        }

        // Urgency = HIGH hoặc CRITICAL → Phát cảnh báo
        try {
            log.info(">>> [ALERT] Urgency = {} → Kích hoạt cảnh báo đỏ khẩn cấp...", urgency);
            alertService.sendUrgentAlert(
                    entity.getOrderCode(),
                    entity.getLicensePlate(),
                    entity.getUrgency(),
                    entity.getDescription()
            );
            // Thành công → Cập nhật status = SUCCESS
            updateNotificationStatus(entity.getId(), NotificationStatus.SUCCESS);
            entity.setNotificationStatus(NotificationStatus.SUCCESS);
            log.info(">>> [ALERT] Cảnh báo phát thành công. Status → SUCCESS");

        } catch (Exception e) {
            // CÔ LẬP LỖI: Cảnh báo thất bại KHÔNG ảnh hưởng đến dữ liệu đã lưu ở Phase 1
            log.error("!!! [ALERT] Phát cảnh báo THẤT BẠI: {}", e.getMessage(), e);
            log.error("!!! [ALERT] Dữ liệu sự cố (ID={}) vẫn AN TOÀN trong DB. Đánh dấu status → FAILED.", entity.getId());
            updateNotificationStatus(entity.getId(), NotificationStatus.FAILED);
            entity.setNotificationStatus(NotificationStatus.FAILED);
        }
    }

    // --- Update Phase 2: Cập nhật trạng thái thông báo (Transaction riêng biệt) ---
    @Transactional
    public void updateNotificationStatus(Long entityId, NotificationStatus status) {
        IncidentReport entity = repository.findById(entityId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy IncidentReport ID=" + entityId));
        entity.setNotificationStatus(status);
        repository.save(entity);
    }
}
