package vn.rikkei.cinemabox.booking;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.rikkei.cinemabox.common.InvalidStateException;
import vn.rikkei.cinemabox.common.NotEnoughSeatsException;
import vn.rikkei.cinemabox.common.ResourceNotFoundException;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.payment.PaymentGateway;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

/**
 * Nghiệp vụ đặt vé và huỷ vé an toàn đồng thời:
 * - Khoá theo từng showtimeId (ReentrantLock) để tối đa 1 kết nối DB/suất chiếu chờ khoá,
 *   tránh cạn pool kết nối hoặc lock timeout trong khi các suất chiếu khác vẫn chạy song song.
 * - Trong transaction (TransactionTemplate), khoá bản ghi showtime bằng PESSIMISTIC_WRITE (FOR UPDATE).
 * - Nếu cổng thanh toán ném PaymentFailedException, toàn bộ transaction tự động rollback.
 */
@Service
public class BookingService {

    private final BookingRepository bookingRepository;
    private final CustomerRepository customerRepository;
    private final ShowtimeRepository showtimeRepository;
    private final PaymentGateway paymentGateway;
    private final TransactionTemplate transactionTemplate;
    private final ConcurrentHashMap<Long, ReentrantLock> showtimeLocks = new ConcurrentHashMap<>();

    public BookingService(
            BookingRepository bookingRepository,
            CustomerRepository customerRepository,
            ShowtimeRepository showtimeRepository,
            PaymentGateway paymentGateway,
            PlatformTransactionManager transactionManager) {
        this.bookingRepository = bookingRepository;
        this.customerRepository = customerRepository;
        this.showtimeRepository = showtimeRepository;
        this.paymentGateway = paymentGateway;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public BookingResponse create(CreateBookingRequest req) {
        ReentrantLock lock = showtimeLocks.computeIfAbsent(req.showtimeId(), k -> new ReentrantLock(true));
        lock.lock();
        try {
            return transactionTemplate.execute(status -> createInTransaction(req));
        } finally {
            lock.unlock();
        }
    }

    private BookingResponse createInTransaction(CreateBookingRequest req) {
        Customer customer = customerRepository.findById(req.customerId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy khách hàng id=" + req.customerId()));

        Showtime showtime = showtimeRepository.findByIdForUpdate(req.showtimeId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy suất chiếu id=" + req.showtimeId()));

        int quantity = req.quantity();
        if (showtime.getAvailableSeats() < quantity) {
            throw new NotEnoughSeatsException("Suất chiếu không còn đủ ghế trống");
        }

        long subtotal = showtime.getPrice() * quantity;
        long totalAmount = "GOLD".equals(customer.getMemberLevel())
                ? (subtotal * 95L) / 100L
                : subtotal;

        showtime.setAvailableSeats(showtime.getAvailableSeats() - quantity);
        showtimeRepository.saveAndFlush(showtime);

        // Nếu thanh toán bị từ chối (PaymentFailedException), TransactionTemplate tự động rollback
        // toàn bộ thay đổi trên showtimes và không có bản ghi booking nào được lưu.
        String paymentRef = paymentGateway.charge(customer.getId(), totalAmount);

        Booking booking = new Booking();
        booking.setCustomer(customer);
        booking.setShowtime(showtime);
        booking.setQuantity(quantity);
        booking.setTotalAmount(totalAmount);
        booking.setStatus("CONFIRMED");
        booking.setPaymentRef(paymentRef);

        Booking saved = bookingRepository.saveAndFlush(booking);
        return BookingResponse.from(saved);
    }

    public BookingResponse cancel(Long bookingId) {
        Long showtimeId = bookingRepository.findShowtimeIdById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy vé id=" + bookingId));

        ReentrantLock lock = showtimeLocks.computeIfAbsent(showtimeId, k -> new ReentrantLock(true));
        lock.lock();
        try {
            return transactionTemplate.execute(status -> cancelInTransaction(bookingId, showtimeId));
        } finally {
            lock.unlock();
        }
    }

    private BookingResponse cancelInTransaction(Long bookingId, Long showtimeId) {
        Booking booking = bookingRepository.findByIdForUpdate(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy vé id=" + bookingId));

        if (!"CONFIRMED".equals(booking.getStatus())) {
            throw new InvalidStateException("Chỉ có thể huỷ vé đang ở trạng thái CONFIRMED");
        }

        Showtime showtime = showtimeRepository.findByIdForUpdate(showtimeId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy suất chiếu id=" + showtimeId));

        showtime.setAvailableSeats(showtime.getAvailableSeats() + booking.getQuantity());
        showtimeRepository.saveAndFlush(showtime);

        booking.setStatus("CANCELLED");
        Booking saved = bookingRepository.saveAndFlush(booking);
        return BookingResponse.from(saved);
    }
}
