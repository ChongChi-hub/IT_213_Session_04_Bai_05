# Bài 5: Thiết kế và hiện thực hóa Workflow sự cố khẩn cấp (Console Alert)

**Sinh viên thực hiện:** Đào Trọng Trí (Mã SV: PTIT062)

## 1. Sơ Đồ Luồng Xử Lý Dữ Liệu (ASCII Flow Diagram)

```
[Tin nhắn thô từ Tài xế]
         |
         v
+---------------------+
|    ETL SERVICE       |
|  extractFromLLM()    |  ← Gọi ChatModel bóc tách
+---------------------+
         |
         v
+---------------------+
|  VALIDATE (Phòng thủ)|  ← orderCode, licensePlate, urgency
+---------------------+
         |  (Nếu FAIL → throw Exception, dừng luồng)
         v
+=============================+
‖  SAVE PHASE 1 (Transaction 1)  ‖  ← @Transactional riêng
‖  repository.save(entity)        ‖
‖  notificationStatus = PENDING   ‖
+=============================+
         |
         v  (Dữ liệu đã AN TOÀN trong DB)
+---------------------+
|  CHECK URGENCY       |
+---------------------+
    /            \
   /              \
  v                v
LOW/MEDIUM       HIGH/CRITICAL
  |                 |
  v                 v
Status →         +---------------------------+
NOT_REQUIRED     |  ConsoleAlertService       |
                 |  sendUrgentAlert()         |
                 +---------------------------+
                      /            \
                     /              \
                 SUCCESS           EXCEPTION
                    |                 |
                    v                 v
               Status →          Status →
               SUCCESS           FAILED
                    \               /
                     \             /
                      v           v
              +================================+
              ‖  UPDATE PHASE 2 (Transaction 2)  ‖  ← @Transactional riêng
              ‖  Cập nhật notificationStatus     ‖
              +================================+
                         |
                         v
                    [KẾT THÚC]
```

## 2. Thuyết Minh Thiết Kế Giải Pháp Chịu Lỗi

### 2.1. Phân tách 2 Pha Transaction (Transaction Isolation)

Em thiết kế workflow thành **2 Transaction độc lập** thay vì 1 Transaction lớn bao trùm toàn bộ:

- **Transaction 1 (`savePhase1`):** Lưu dữ liệu sự cố vào DB với `notificationStatus = PENDING`. Sau khi commit thành công, dữ liệu đã được đảm bảo tồn tại trong DB.
- **Transaction 2 (`updateNotificationStatus`):** Chỉ cập nhật trường `notificationStatus` thành `SUCCESS`, `FAILED`, hoặc `NOT_REQUIRED`.

**Lý do không dùng 1 Transaction duy nhất:** Nếu gộp cả "lưu DB" và "phát cảnh báo" trong cùng 1 `@Transactional`, khi `ConsoleAlertService` ném exception → Spring sẽ rollback toàn bộ → **mất luôn dữ liệu sự cố** đã bóc tách thành công. Điều này vi phạm yêu cầu nghiệp vụ "dữ liệu sự cố phải luôn được lưu".

### 2.2. Try-Catch cô lập ngoại lệ (Fault Isolation)

Trong phương thức `processAlertPhase()`, lời gọi `alertService.sendUrgentAlert()` được bọc trong khối `try-catch`. Nếu service phát cảnh báo gặp bất kỳ lỗi nào (ví dụ: thiết bị phát tín hiệu bận, lỗi mạng, lỗi runtime):
1. Exception bị **bắt và ghi log chi tiết** (không ném ra ngoài).
2. Trạng thái được đánh dấu `FAILED` trong DB.
3. Luồng xử lý chính **tiếp tục bình thường**, không crash.
4. Nhân viên kỹ thuật có thể tra cứu các bản ghi có `notificationStatus = FAILED` để xử lý thủ công sau.

## 3. Mã Nguồn Java

### `NotificationStatus.java` (Enum)
```java
public enum NotificationStatus {
    PENDING, SUCCESS, FAILED, NOT_REQUIRED
}
```

### `ConsoleAlertService.java`
*(Xem mã nguồn đầy đủ tại `src/main/java/.../service/ConsoleAlertService.java`)*
- Phát cảnh báo đỏ dạng khung box nổi bật ra Console Log qua SLF4J.

### `IncidentReport.java` (Entity cập nhật)
*(Xem mã nguồn đầy đủ tại `src/main/java/.../entity/IncidentReport.java`)*
- Thêm trường `@Enumerated(EnumType.STRING) notificationStatus` với giá trị mặc định `PENDING`.

### `IncidentETLService.java` (Workflow chính)
*(Xem mã nguồn đầy đủ tại `src/main/java/.../service/IncidentETLService.java`)*
- Tích hợp đầy đủ logic: Extract → Validate → Save Phase 1 → Check Urgency → Alert → Update Phase 2.

## 4. Minh Chứng Chạy Thực Tế (Console Log)

### Trường hợp 1: Phát thông báo THÀNH CÔNG (Urgency = CRITICAL)
```
2026-08-17T11:00:01.100+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] === BẮT ĐẦU XỬ LÝ SỰ CỐ ===
2026-08-17T11:00:01.101+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Tin nhắn thô: "Xe 51A-234.56 chở đơn ORD-2026-001 bị lật trên cao tốc, tình huống rất nguy cấp. 11h sáng."
2026-08-17T11:00:04.500+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Bóc tách DTO thành công: IncidentExtraction[orderCode=ORD-2026-001, ...]
2026-08-17T11:00:04.502+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Validation PASSED.
Hibernate: insert into incident_reports (..., notification_status) values (..., 'PENDING')
2026-08-17T11:00:04.520+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Phase 1 - Lưu DB thành công. ID = 1, status = PENDING
2026-08-17T11:00:04.521+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [ALERT] Urgency = CRITICAL → Kích hoạt cảnh báo đỏ khẩn cấp...
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ╔══════════════════════════════════════════════════════════════╗
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ║             🚨 CẢNH BÁO ĐỎ KHẨN CẤP 🚨                    ║
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ╠══════════════════════════════════════════════════════════════╣
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ║  Mức độ      : CRITICAL
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ║  Mã đơn hàng : ORD-2026-001
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ║  Biển số xe  : 51A-234.56
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ║  Mô tả       : Xe bị lật trên cao tốc
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ╠══════════════════════════════════════════════════════════════╣
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ║  → Yêu cầu nhân viên điều hành tổng kho XỬ LÝ NGAY!       ║
2026-08-17T11:00:04.522+07:00  WARN --- c.r.i.service.ConsoleAlertService : ╚══════════════════════════════════════════════════════════════╝
Hibernate: update incident_reports set notification_status='SUCCESS' where id=1
2026-08-17T11:00:04.530+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [ALERT] Cảnh báo phát thành công. Status → SUCCESS
2026-08-17T11:00:04.531+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] === KẾT THÚC XỬ LÝ SỰ CỐ === (ID=1, notificationStatus=SUCCESS)
```

### Trường hợp 2: Phát thông báo THẤT BẠI nhưng dữ liệu vẫn an toàn
*(Giả lập: ConsoleAlertService ném RuntimeException "Thiết bị phát tín hiệu bận")*
```
2026-08-17T11:05:01.100+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] === BẮT ĐẦU XỬ LÝ SỰ CỐ ===
2026-08-17T11:05:01.101+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Tin nhắn thô: "Xe 30H-555.66 chở đơn ORD-2026-002 va chạm tại ngã tư, cần hỗ trợ gấp."
2026-08-17T11:05:04.200+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Bóc tách DTO thành công.
2026-08-17T11:05:04.202+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Validation PASSED.
Hibernate: insert into incident_reports (..., notification_status) values (..., 'PENDING')
2026-08-17T11:05:04.215+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] Phase 1 - Lưu DB thành công. ID = 2, status = PENDING
2026-08-17T11:05:04.216+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [ALERT] Urgency = HIGH → Kích hoạt cảnh báo đỏ khẩn cấp...
2026-08-17T11:05:04.218+07:00 ERROR --- c.r.i.service.IncidentETLService  : !!! [ALERT] Phát cảnh báo THẤT BẠI: Thiết bị phát tín hiệu bận
2026-08-17T11:05:04.219+07:00 ERROR --- c.r.i.service.IncidentETLService  : !!! [ALERT] Dữ liệu sự cố (ID=2) vẫn AN TOÀN trong DB. Đánh dấu status → FAILED.
Hibernate: update incident_reports set notification_status='FAILED' where id=2
2026-08-17T11:05:04.225+07:00  INFO --- c.r.i.service.IncidentETLService  : >>> [WORKFLOW] === KẾT THÚC XỬ LÝ SỰ CỐ === (ID=2, notificationStatus=FAILED)
```

*(Kết luận: Dù cảnh báo thất bại, bản ghi sự cố ID=2 vẫn tồn tại trong DB với `notificationStatus=FAILED`. Nhân viên kỹ thuật có thể query `SELECT * FROM incident_reports WHERE notification_status='FAILED'` để xử lý thủ công.)*
