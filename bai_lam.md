# Bài làm CinemaBox – Database + Backend

Họ tên: Lê Phương Linh
Mã sinh viên:
Lớp: K24-CNTT1

## Pha 1 (không dùng AI)

Tự đánh dấu phần đã xong trước mốc 1 (chỉ để GV tham khảo, không thay cho kết quả chấm):

- [x] I1  - [x] I2  - [x] I3  - [x] Endpoint GET /api/movies/{id}/showtimes
- [x] F1  - [x] F2  - [x] F3  - [x] API khách hàng (tạo, xem, danh sách, validate, lỗi)

Ghi chú (nếu có):

## Pha 2 (được dùng AI)

### Cách bạn chống bán vượt số ghế khi nhiều người đặt cùng lúc

- Sử dụng kết hợp **khoá theo từng `showtimeId`** (`ConcurrentHashMap<Long, ReentrantLock>`) trước khi mở transaction và **Pessimistic Lock ở mức CSDL** (`@Lock(LockModeType.PESSIMISTIC_WRITE)` – `SELECT ... FOR UPDATE` trong `ShowtimeRepository.findByIdForUpdate`), đồng thời thêm lớp bảo vệ cuối tại CSDL bằng ràng buộc `CHECK (available_seats >= 0)` trong `schema.sql`.
- **Vì sao chọn cách này:** Pessimistic lock đảm bảo kiểm tra số ghế, trừ ghế và gọi cổng thanh toán diễn ra tuần tự trên cùng một suất chiếu nên không xảy ra bán vượt ghế và không từ chối nhầm `409 NOT_ENOUGH_SEATS` khi một request khác bị thanh toán lỗi rồi hoàn tác; trong khi `ReentrantLock` theo từng `showtimeId` giúp tối đa chỉ 1 kết nối DB chờ trên mỗi suất (tránh cạn HikariCP pool và tránh H2 `LOCK_TIMEOUT`) mà các suất chiếu khác nhau vẫn chạy song song.
- **Cách kiểm chứng:** Viết và chạy 2 test đa luồng (`nhieuNguoiDatCungLuc_khongBanVuotKhongTuChoiNham` và `dongThoiLanThanhToanLoi_maTraVeVaDuLieuVanDung`) cùng test ràng buộc DB (`rangBuocCoSoDuLieu_chanSoGheAm`) trong `BookingApiTest`; tất cả chạy xanh với `./gradlew test`.

### Cách bạn hoàn tác khi thanh toán lỗi

- Toàn bộ quy trình đặt vé (kiểm tra khách/suất chiếu, trừ `available_seats`, lưu flush tạm trên transaction đang mở, gọi `paymentGateway.charge`, tạo `Booking` trạng thái `CONFIRMED`) được thực thi trong một transaction tường minh bằng `TransactionTemplate` trong `BookingService.createInTransaction`.
- Khi cổng thanh toán từ chối và ném `PaymentFailedException` (một `RuntimeException`), `TransactionTemplate` tự động **rollback toàn bộ transaction**: lệnh cập nhật trừ ghế trên bảng `showtimes` bị hoàn tác về đúng số ghế ban đầu và không có bản ghi `bookings` nào được commit. Sau đó `GlobalExceptionHandler` bắt `PaymentFailedException` và trả về HTTP `402` với mã lỗi `PAYMENT_FAILED` đúng định dạng `ApiError`.

### Test bạn đã viết (tên lớp, tên test, mỗi test kiểm tra điều gì)

- **`CustomerApiTest`** (`src/test/java/vn/rikkei/cinemabox/CustomerApiTest.java`):
  - `createReadDuplicateAndNotFound`: Kiểm tra tạo khách hàng mặc định `STANDARD` trả `201`, đọc lại bằng `GET /api/customers/{id}`, email trùng trả `409 CONFLICT`, id không tồn tại trả `404 NOT_FOUND`.
  - `validationAndBadRequests`: Kiểm tra validate đủ 4 trường (gồm đầu số điện thoại, `memberLevel` lạ) trả `400 VALIDATION_FAILED` kèm `details`; JSON hỏng và tham số phân trang/lọc sai (`page=-1`, `size=0`, `size=26`, `page=abc`, `memberLevel=VIP`) trả `400 BAD_REQUEST`.
  - `paginationAndFilter`: Kiểm tra phân trang mặc định `page=0, size=6`, thứ tự `id` tăng dần, trang vượt quá trả `200` với `content` rỗng và `totalElements` đúng, lọc theo `memberLevel=GOLD`.
- **`BookingApiTest`** (`src/test/java/vn/rikkei/cinemabox/BookingApiTest.java`):
  - `datVeHopLe_tinhGiamGiaGoldVaTruGhe`: Kiểm tra đặt vé hợp lệ cho `STANDARD` và `GOLD` (giảm 5% làm tròn xuống tới đồng), đặt đúng bằng số ghế còn lại và bị từ chối `409 NOT_ENOUGH_SEATS` khi hết ghế.
  - `duLieuSaiVaKhongTonTai_tra400Va404`: Kiểm tra dữ liệu đặt vé sai (`quantity` ngoài 1..5, thiếu trường) trả `400 VALIDATION_FAILED`, khách/suất chiếu không tồn tại trả `404 NOT_FOUND` và không đổi số ghế.
  - `thanhToanBiTuChoi_tra402VaHoanTacDuLieu`: Kiểm tra khi tổng tiền > 1.000.000đ khiến `FakePaymentGateway` từ chối sẽ trả `402 PAYMENT_FAILED`, số ghế suất chiếu được giữ nguyên và không còn vé `CONFIRMED` nào.
  - `nhieuNguoiDatCungLuc_khongBanVuotKhongTuChoiNham`: Dùng 15 luồng đồng thời đặt vào 1 suất còn 6 ghế; kiểm chứng đúng 6 request `201`, 9 request `409`, `available_seats = 0`, tổng vé `CONFIRMED` = 6 và mọi vé đều có `paymentRef`.
  - `dongThoiLanThanhToanLoi_maTraVeVaDuLieuVanDung`: Chạy đồng thời 4 luồng thanh toán lỗi (vượt 1.000.000đ) lẫn 8 luồng hợp lệ vào suất 5 ghế; kiểm chứng đủ 5 luồng hợp lệ đặt được (`201`, không bị từ chối nhầm), các luồng lỗi trả `402`/`409`, dữ liệu ghế và vé khớp tuyệt đối.
  - `huyVe_traLaiGheVaChanHuyLanHai`: Kiểm tra `POST /api/bookings/{id}/cancel` chuyển trạng thái sang `CANCELLED` và hoàn ghế, huỷ lần 2 trả `409 INVALID_STATE` không cộng trùng ghế, vé không tồn tại trả `404 NOT_FOUND`.
  - `rangBuocCoSoDuLieu_chanSoGheAm`: Kiểm tra trực tiếp qua JDBC rằng `UPDATE showtimes SET available_seats = -1` bị H2 chặn bởi ràng buộc `CHECK (available_seats >= 0)`.

### Nhật ký dùng AI

| # | Bạn hỏi AI điều gì | AI gợi ý gì | Bạn giữ / sửa / bỏ, vì sao |
|---|---|---|---|
| 1 | Cách thiết kế khoá chống bán vượt ghế khi `FakePaymentGateway` mất 80ms và có lẫn request thanh toán thất bại. | AI gợi ý hai phương án: (1) giữ ghế trong TX1 rồi gọi payment ngoài TX và hoàn ghế bằng TX2 nếu lỗi; (2) giữ `PESSIMISTIC_WRITE` trong 1 transaction kết hợp `ReentrantLock` theo từng `showtimeId`. | **Bỏ phương án (1), giữ phương án (2).** Vì ở phương án (1), trong lúc TX1 đang chờ 80ms thanh toán lỗi, request hợp lệ khác đến sẽ bị từ chối nhầm `409 NOT_ENOUGH_SEATS`. Đã kiểm chứng bằng test `dongThoiLanThanhToanLoi_maTraVeVaDuLieuVanDung` chạy xanh: đủ 5/5 ghế được bán cho các request hợp lệ. |
| 2 | Cách cấu trúc transaction trong `BookingService` để vừa khoá `ReentrantLock` trước khi mở transaction vừa đảm bảo rollback khi `PaymentFailedException` xảy ra. | AI gợi ý dùng `TransactionTemplate` thay vì gọi hàm `@Transactional` nội bộ trong cùng class (tránh lỗi Spring AOP self-invocation bỏ qua transaction). | **Giữ nguyên.** `TransactionTemplate` kiểm soát rõ phạm vi transaction nằm gọn bên trong `lock.lock() ... finally { lock.unlock(); }` và tự động rollback với `RuntimeException`. Đã kiểm chứng bằng test `thanhToanBiTuChoi_tra402VaHoanTacDuLieu`. |
| 3 | Cách tính giảm giá 5% làm tròn xuống tới đồng cho khách hạng `GOLD` và viết test không phụ thuộc dữ liệu mẫu. | AI gợi ý dùng số học nguyên `(subtotal * 95L) / 100L` thay vì `double`, và tạo dữ liệu fixture riêng (rồi dọn trong `finally`) cho từng test. | **Giữ và bổ sung kiểm chứng với giá lẻ `100_001`đ.** Dùng phép chia nguyên tránh sai số dấu phẩy động (khác với `subtotal - subtotal * 5 / 100` vốn làm tròn lên giá cuối); fixture riêng giúp `./gradlew test` chạy xanh trên mọi bộ dữ liệu chấm. |
