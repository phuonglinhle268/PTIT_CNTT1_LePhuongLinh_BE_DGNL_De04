-- I1. Phim dành cho khán giả từ 16 tuổi (xem đề). Viết MỘT câu SELECT bên dưới, kết thúc bằng dấu ;
select m.title, m.age_rating, m.duration_min
from movies m
where m.age_rating in ('T16', 'T18')
order by m.age_rating desc , m.title asc ;
