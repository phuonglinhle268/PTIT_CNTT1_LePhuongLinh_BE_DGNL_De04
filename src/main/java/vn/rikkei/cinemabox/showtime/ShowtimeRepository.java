package vn.rikkei.cinemabox.showtime;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ShowtimeRepository extends JpaRepository<Showtime, Long> {
    @Query("select s from Showtime s join fetch s.room where s.movie.id = :movieId order by s.startTime asc , s.id asc")
    List<Showtime> findByMovieIdOrderByStartTimeAsc(@Param("movieId") Long movieId);
}
