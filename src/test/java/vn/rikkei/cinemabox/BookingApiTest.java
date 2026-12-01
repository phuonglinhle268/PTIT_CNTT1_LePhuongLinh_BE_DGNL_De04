package vn.rikkei.cinemabox;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import vn.rikkei.cinemabox.booking.Booking;
import vn.rikkei.cinemabox.booking.BookingRepository;
import vn.rikkei.cinemabox.customer.Customer;
import vn.rikkei.cinemabox.customer.CustomerRepository;
import vn.rikkei.cinemabox.movie.Movie;
import vn.rikkei.cinemabox.movie.MovieRepository;
import vn.rikkei.cinemabox.showtime.Room;
import vn.rikkei.cinemabox.showtime.RoomRepository;
import vn.rikkei.cinemabox.showtime.Showtime;
import vn.rikkei.cinemabox.showtime.ShowtimeRepository;

@SpringBootTest
@AutoConfigureMockMvc
class BookingApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MovieRepository movieRepository;

    @Autowired
    private RoomRepository roomRepository;

    @Autowired
    private ShowtimeRepository showtimeRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private BookingRepository bookingRepository;

    @Autowired
    private DataSource dataSource;

    private record Fixture(Movie movie, Room room, Showtime showtime, Customer standardCustomer, Customer goldCustomer) {
    }

    private Fixture createFixture(long price, int seats) {
        String tag = String.valueOf(System.nanoTime());

        Movie movie = new Movie();
        movie.setTitle("Test Movie " + tag);
        movie.setGenre("ACTION");
        movie.setDurationMin(120);
        movie.setAgeRating("T13");
        movie.setReleaseDate(LocalDate.of(2026, 12, 1));
        movie = movieRepository.save(movie);

        Room room = new Room();
        room.setName("Room-" + tag.substring(Math.max(0, tag.length() - 10)));
        room.setTotalSeats(Math.max(seats, 50));
        room = roomRepository.save(room);

        Showtime showtime = new Showtime();
        showtime.setMovie(movie);
        showtime.setRoom(room);
        showtime.setStartTime(LocalDateTime.of(2026, 12, 10, 19, 0, 0));
        showtime.setPrice(price);
        showtime.setAvailableSeats(seats);
        showtime = showtimeRepository.save(showtime);

        Customer standard = new Customer();
        standard.setFullName("Standard User");
        standard.setEmail("std." + tag + "@example.com");
        standard.setPhone("0901234567");
        standard.setMemberLevel("STANDARD");
        standard = customerRepository.save(standard);

        Customer gold = new Customer();
        gold.setFullName("Gold User");
        gold.setEmail("gold." + tag + "@example.com");
        gold.setPhone("0912345678");
        gold.setMemberLevel("GOLD");
        gold = customerRepository.save(gold);

        return new Fixture(movie, room, showtime, standard, gold);
    }

    private void cleanup(Fixture f) {
        bookingRepository.deleteAll(bookingRepository.findByShowtimeId(f.showtime().getId()));
        showtimeRepository.deleteById(f.showtime().getId());
        roomRepository.deleteById(f.room().getId());
        movieRepository.deleteById(f.movie().getId());
        customerRepository.deleteById(f.standardCustomer().getId());
        customerRepository.deleteById(f.goldCustomer().getId());
    }

    @Test
    void datVeHopLe_tinhGiamGiaGoldVaTruGhe() throws Exception {
        // price = 100001 -> kiểm tra luôn làm tròn xuống tới đồng khi giảm 5% cho GOLD
        Fixture f = createFixture(100_001L, 5);
        try {
            // STANDARD đặt 2 vé -> 200002
            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": %d, "showtimeId": %d, "quantity": 2}
                                    """.formatted(f.standardCustomer().getId(), f.showtime().getId())))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.customerId").value(f.standardCustomer().getId()))
                    .andExpect(jsonPath("$.showtimeId").value(f.showtime().getId()))
                    .andExpect(jsonPath("$.quantity").value(2))
                    .andExpect(jsonPath("$.totalAmount").value(200_002L))
                    .andExpect(jsonPath("$.status").value("CONFIRMED"))
                    .andExpect(jsonPath("$.paymentRef").isNotEmpty())
                    .andExpect(jsonPath("$.createdAt").isNotEmpty());

            // GOLD đặt đúng 3 vé còn lại -> (300003 * 95) / 100 = 285002 (làm tròn xuống)
            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": %d, "showtimeId": %d, "quantity": 3}
                                    """.formatted(f.goldCustomer().getId(), f.showtime().getId())))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.totalAmount").value(285_002L))
                    .andExpect(jsonPath("$.status").value("CONFIRMED"))
                    .andExpect(jsonPath("$.paymentRef").isNotEmpty());

            Showtime updated = showtimeRepository.findById(f.showtime().getId()).orElseThrow();
            assertEquals(0, updated.getAvailableSeats());

            // Hết ghế -> 409 NOT_ENOUGH_SEATS
            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": %d, "showtimeId": %d, "quantity": 1}
                                    """.formatted(f.standardCustomer().getId(), f.showtime().getId())))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.status").value(409))
                    .andExpect(jsonPath("$.error").value("NOT_ENOUGH_SEATS"));
        } finally {
            cleanup(f);
        }
    }

    @Test
    void duLieuSaiVaKhongTonTai_tra400Va404() throws Exception {
        Fixture f = createFixture(80_000L, 10);
        try {
            // Thiếu trường / quantity ngoài 1..5 -> 400 VALIDATION_FAILED
            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"quantity": 6}
                                    """))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400))
                    .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.details[*].field", containsInAnyOrder("customerId", "showtimeId", "quantity")));

            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": %d, "showtimeId": %d, "quantity": 0}
                                    """.formatted(f.standardCustomer().getId(), f.showtime().getId())))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("VALIDATION_FAILED"));

            // Khách không tồn tại -> 404 NOT_FOUND
            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": 999999, "showtimeId": %d, "quantity": 1}
                                    """.formatted(f.showtime().getId())))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));

            // Suất chiếu không tồn tại -> 404 NOT_FOUND
            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": %d, "showtimeId": 999999, "quantity": 1}
                                    """.formatted(f.standardCustomer().getId())))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));

            // Không thay đổi số ghế sau các request lỗi
            Showtime unchanged = showtimeRepository.findById(f.showtime().getId()).orElseThrow();
            assertEquals(10, unchanged.getAvailableSeats());
        } finally {
            cleanup(f);
        }
    }

    @Test
    void thanhToanBiTuChoi_tra402VaHoanTacDuLieu() throws Exception {
        // 300_000 * 4 = 1_200_000 > 1_000_000 -> FakePaymentGateway ném PaymentFailedException
        Fixture f = createFixture(300_000L, 10);
        try {
            mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": %d, "showtimeId": %d, "quantity": 4}
                                    """.formatted(f.standardCustomer().getId(), f.showtime().getId())))
                    .andExpect(status().isPaymentRequired())
                    .andExpect(jsonPath("$.status").value(402))
                    .andExpect(jsonPath("$.error").value("PAYMENT_FAILED"));

            // Số ghế phải giữ nguyên và không có vé CONFIRMED nào được lưu
            Showtime after = showtimeRepository.findById(f.showtime().getId()).orElseThrow();
            assertEquals(10, after.getAvailableSeats());
            List<Booking> bookings = bookingRepository.findByShowtimeId(f.showtime().getId());
            assertTrue(bookings.isEmpty());
        } finally {
            cleanup(f);
        }
    }

    @Test
    void nhieuNguoiDatCungLuc_khongBanVuotKhongTuChoiNham() throws Exception {
        int initialSeats = 6;
        int totalThreads = 15;
        Fixture f = createFixture(100_000L, initialSeats);
        ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
        try {
            CountDownLatch ready = new CountDownLatch(totalThreads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();

            String body = """
                    {"customerId": %d, "showtimeId": %d, "quantity": 1}
                    """.formatted(f.standardCustomer().getId(), f.showtime().getId());

            for (int i = 0; i < totalThreads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    MvcResult res = mvc.perform(post("/api/bookings")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                            .andReturn();
                    return res.getResponse().getStatus();
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            int createdCount = 0;
            int conflictCount = 0;
            for (Future<Integer> future : futures) {
                int code = future.get(30, TimeUnit.SECONDS);
                if (code == 201) {
                    createdCount++;
                } else if (code == 409) {
                    conflictCount++;
                } else {
                    throw new AssertionError("Mã trạng thái không mong đợi: " + code);
                }
            }

            assertEquals(initialSeats, createdCount);
            assertEquals(totalThreads - initialSeats, conflictCount);

            Showtime after = showtimeRepository.findById(f.showtime().getId()).orElseThrow();
            assertEquals(0, after.getAvailableSeats());

            List<Booking> confirmed = bookingRepository.findByShowtimeId(f.showtime().getId()).stream()
                    .filter(b -> "CONFIRMED".equals(b.getStatus()))
                    .toList();
            int soldSeats = confirmed.stream().mapToInt(Booking::getQuantity).sum();
            assertEquals(initialSeats, after.getAvailableSeats() + soldSeats);
            confirmed.forEach(b -> assertNotNull(b.getPaymentRef()));
        } finally {
            pool.shutdownNow();
            cleanup(f);
        }
    }

    @Test
    void dongThoiLanThanhToanLoi_maTraVeVaDuLieuVanDung() throws Exception {
        // Suất có 5 ghế, giá 250_000:
        // - 4 luồng đặt 5 vé (1_250_000 > 1_000_000 -> bị từ chối 402 khi còn đủ 5 ghế, hoặc 409 khi ghế đã giảm < 5)
        // - 8 luồng đặt 1 vé (250_000 hợp lệ -> phải mua trọn đủ 5 ghế, không bị từ chối nhầm)
        int initialSeats = 5;
        int failingThreads = 4;
        int validThreads = 8;
        int totalThreads = failingThreads + validThreads;

        Fixture f = createFixture(250_000L, initialSeats);
        ExecutorService pool = Executors.newFixedThreadPool(totalThreads);
        try {
            CountDownLatch ready = new CountDownLatch(totalThreads);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> failingFutures = new ArrayList<>();
            List<Future<Integer>> validFutures = new ArrayList<>();

            String failBody = """
                    {"customerId": %d, "showtimeId": %d, "quantity": 5}
                    """.formatted(f.standardCustomer().getId(), f.showtime().getId());
            String validBody = """
                    {"customerId": %d, "showtimeId": %d, "quantity": 1}
                    """.formatted(f.standardCustomer().getId(), f.showtime().getId());

            for (int i = 0; i < failingThreads; i++) {
                failingFutures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return mvc.perform(post("/api/bookings")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(failBody))
                            .andReturn().getResponse().getStatus();
                }));
            }
            for (int i = 0; i < validThreads; i++) {
                validFutures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return mvc.perform(post("/api/bookings")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(validBody))
                            .andReturn().getResponse().getStatus();
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            for (Future<Integer> future : failingFutures) {
                int code = future.get(30, TimeUnit.SECONDS);
                assertTrue(code == 402 || code == 409, "Request thanh toán lỗi phải trả 402 hoặc 409, thực tế: " + code);
            }

            int validCreated = 0;
            int validConflict = 0;
            for (Future<Integer> future : validFutures) {
                int code = future.get(30, TimeUnit.SECONDS);
                if (code == 201) {
                    validCreated++;
                } else if (code == 409) {
                    validConflict++;
                } else {
                    throw new AssertionError("Request hợp lệ trả mã không mong đợi: " + code);
                }
            }

            assertEquals(initialSeats, validCreated);
            assertEquals(validThreads - initialSeats, validConflict);

            Showtime after = showtimeRepository.findById(f.showtime().getId()).orElseThrow();
            assertEquals(0, after.getAvailableSeats());

            List<Booking> confirmed = bookingRepository.findByShowtimeId(f.showtime().getId()).stream()
                    .filter(b -> "CONFIRMED".equals(b.getStatus()))
                    .toList();
            assertEquals(initialSeats, confirmed.stream().mapToInt(Booking::getQuantity).sum());
            confirmed.forEach(b -> assertNotNull(b.getPaymentRef()));
        } finally {
            pool.shutdownNow();
            cleanup(f);
        }
    }

    @Test
    void huyVe_traLaiGheVaChanHuyLanHai() throws Exception {
        Fixture f = createFixture(90_000L, 10);
        try {
            MvcResult created = mvc.perform(post("/api/bookings")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"customerId": %d, "showtimeId": %d, "quantity": 3}
                                    """.formatted(f.standardCustomer().getId(), f.showtime().getId())))
                    .andExpect(status().isCreated())
                    .andReturn();

            long bookingId = objectMapper.readTree(created.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .get("id").asLong();

            assertEquals(7, showtimeRepository.findById(f.showtime().getId()).orElseThrow().getAvailableSeats());

            // Huỷ lần 1 -> 200 CANCELLED, trả lại 3 ghế
            mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(bookingId))
                    .andExpect(jsonPath("$.status").value("CANCELLED"))
                    .andExpect(jsonPath("$.quantity").value(3));

            assertEquals(10, showtimeRepository.findById(f.showtime().getId()).orElseThrow().getAvailableSeats());

            // Huỷ lần 2 -> 409 INVALID_STATE, không cộng thêm ghế
            mvc.perform(post("/api/bookings/" + bookingId + "/cancel"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.status").value(409))
                    .andExpect(jsonPath("$.error").value("INVALID_STATE"));

            assertEquals(10, showtimeRepository.findById(f.showtime().getId()).orElseThrow().getAvailableSeats());

            // Huỷ vé không tồn tại -> 404 NOT_FOUND
            mvc.perform(post("/api/bookings/999999/cancel"))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));
        } finally {
            cleanup(f);
        }
    }

    @Test
    void rangBuocCoSoDuLieu_chanSoGheAm() throws Exception {
        Fixture f = createFixture(90_000L, 5);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE showtimes SET available_seats = -1 WHERE id = ?")) {
            ps.setLong(1, f.showtime().getId());
            assertThrows(SQLException.class, ps::executeUpdate);
        } finally {
            cleanup(f);
        }
    }
}
