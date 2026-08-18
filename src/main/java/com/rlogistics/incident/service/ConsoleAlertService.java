package com.rlogistics.incident.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Service phát cảnh báo đỏ khẩn cấp ra Console Log.
 * Trong thực tế, service này có thể được mở rộng để gửi SMS, email,
 * hoặc push notification tới ứng dụng quản lý kho.
 */
@Service
public class ConsoleAlertService {

    private static final Logger log = LoggerFactory.getLogger(ConsoleAlertService.class);

    /**
     * Phát cảnh báo khẩn cấp ra Console Log.
     * @param orderCode Mã đơn hàng
     * @param licensePlate Biển số xe
     * @param urgency Mức độ khẩn cấp
     * @param description Mô tả sự cố
     * @throws RuntimeException Nếu hệ thống phát tín hiệu gặp sự cố (mô phỏng)
     */
    public void sendUrgentAlert(String orderCode, String licensePlate, String urgency, String description) {
        log.warn("╔══════════════════════════════════════════════════════════════╗");
        log.warn("║             🚨 CẢNH BÁO ĐỎ KHẨN CẤP 🚨                    ║");
        log.warn("╠══════════════════════════════════════════════════════════════╣");
        log.warn("║  Mức độ      : {}                                          ", urgency);
        log.warn("║  Mã đơn hàng : {}                                          ", orderCode);
        log.warn("║  Biển số xe  : {}                                          ", licensePlate);
        log.warn("║  Mô tả       : {}                                          ", description);
        log.warn("╠══════════════════════════════════════════════════════════════╣");
        log.warn("║  → Yêu cầu nhân viên điều hành tổng kho XỬ LÝ NGAY!       ║");
        log.warn("╚══════════════════════════════════════════════════════════════╝");
    }
}
