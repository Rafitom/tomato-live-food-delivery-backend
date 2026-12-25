package com.tomato.live;

import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;

interface UserRepository extends JpaRepository<AppUser,UUID> { Optional<AppUser> findByEmail(String email); }
interface CustomerRepository extends JpaRepository<Customer,UUID> {}
interface RestaurantRepository extends JpaRepository<Restaurant,UUID> {}
interface RiderRepository extends JpaRepository<Rider,UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select r from Rider r where r.id=:id") Optional<Rider> lockById(@Param("id") UUID id);
    List<Rider> findByOnlineTrueAndAvailableTrue();
}
interface OrderRepository extends JpaRepository<FoodOrder,UUID> {
    Optional<FoodOrder> findByIdempotencyKey(String key);
    long countByRiderAndStatusIn(Rider rider,Collection<OrderStatus> statuses);
    List<FoodOrder> findTop20ByCustomerIdOrderByCreatedAtDesc(UUID customerId);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select o from FoodOrder o where o.id=:id") Optional<FoodOrder> lockById(@Param("id") UUID id);
}
interface OfferRepository extends JpaRepository<RiderOffer,UUID> {
    List<RiderOffer> findByRiderIdAndStatusOrderByCreatedAtDesc(UUID riderId,OfferStatus status);
    boolean existsByOrderIdAndRiderId(UUID orderId,UUID riderId);
    @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select x from RiderOffer x where x.id=:id") Optional<RiderOffer> lockById(@Param("id") UUID id);
    List<RiderOffer> findByStatusAndExpiresAtBefore(OfferStatus status,Instant time);
}
interface DispatchJobRepository extends JpaRepository<DispatchJob,UUID> {
    List<DispatchJob> findTop30ByStatusOrderByCreatedAtAsc(QueueStatus status);
}
interface LocationPingRepository extends JpaRepository<RiderLocationPing,Long> {}
interface PaymentEventRepository extends JpaRepository<PaymentEvent,Long> { boolean existsByProviderEventId(String id); }
