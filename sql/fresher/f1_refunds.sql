-- F1. Lệnh CREATE TABLE refunds (xem đề). Chỉ tạo bảng refunds, không sửa bảng có sẵn.
create table refunds (
    id bigint auto_increment primary key,
    booking_id bigint not null,
    amount bigint not null,
    reason varchar(200) not null,
    status varchar(20) not null default 'PENDING',
    created_at timestamp not null default current_timestamp,
    constraint fk_refunds_booking foreign key (booking_id) references bookings (id),
    constraint uq_refunds_booking unique (booking_id),
    constraint ck_refunds_amount check(amount > 0),
    constraint ck_refunds_status check (status IN ('PENDING', 'APPROVED', 'REJECTED'))
);
