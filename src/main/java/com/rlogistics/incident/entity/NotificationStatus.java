package com.rlogistics.incident.entity;

/**
 * Enum trạng thái gửi thông báo cảnh báo khẩn cấp.
 */
public enum NotificationStatus {
    /** Chờ xử lý - mới tạo, chưa kiểm tra urgency */
    PENDING,
    /** Thông báo đã gửi thành công */
    SUCCESS,
    /** Thông báo gửi thất bại (lỗi hệ thống phát tín hiệu) */
    FAILED,
    /** Không yêu cầu thông báo (urgency = LOW hoặc MEDIUM) */
    NOT_REQUIRED
}
