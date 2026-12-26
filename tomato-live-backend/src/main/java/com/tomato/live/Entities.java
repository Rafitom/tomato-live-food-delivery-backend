package com.tomato.live;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name="app_users", indexes=@Index(name="ix_user_email", columnList="email", unique=true))
class AppUser {
    @Id @GeneratedValue(strategy=GenerationType.UUID) UUID id;
    @Column(nullable=false, unique=true, length=190) String email;
    @Column(nullable=false) String passwordHash;
    @Enumerated(EnumType.STRING) @Column(nullable=false, length=20) Role role;
    @Column(nullable=false) boolean active=true;
    Instant createdAt=Instant.now();
    protected AppUser() {}
    AppUser(String email,String passwordHash,Role role){this.email=email;this.passwordHash=passwordHash;this.role=role;}
}

@Entity
@Table(name="customers")
class Customer {
    @Id UUID id;
    @OneToOne @MapsId @JoinColumn(name="user_id") AppUser user;
    String name;
    protected Customer() {}
    Customer(AppUser user,String name){this.user=user;this.name=name;}
}

@Entity
@Table(name="restaurants")
class Restaurant {
    @Id UUID id;
    @OneToOne @MapsId @JoinColumn(name="user_id") AppUser user;
    String name;
    Double latitude;
    Double longitude;
    protected Restaurant() {}
    Restaurant(AppUser user,String name,double lat,double lng){this.user=user;this.name=name;this.latitude=lat;this.longitude=lng;}
}

@Entity
@Table(name="riders", indexes={
    @Index(name="ix_rider_available",columnList="available,online,lastSeenAt"),
    @Index(name="ix_rider_geo",columnList="latitude,longitude")
})
class Rider {
    @Id UUID id;
    @OneToOne @MapsId @JoinColumn(name="user_id") AppUser user;
    Double latitude;
    Double longitude;
    Instant lastSeenAt;
    boolean online=true;
    boolean available=true;
    int capacity=2;
    protected Rider() {}
    Rider(AppUser user,int capacity){this.user=user;this.capacity=capacity;this.lastSeenAt=Instant.now();}
}

@Entity
@Table(name="food_orders", indexes={
    @Index(name="ix_order_customer_created",columnList="customer_id,createdAt"),
    @Index(name="ix_order_status_created",columnList="status,createdAt"),
    @Index(name="ix_order_rider_status",columnList="rider_id,status")
})
class FoodOrder {
    @Id UUID id;
    @ManyToOne(optional=false) @JoinColumn(name="customer_id") Customer customer;
    @ManyToOne(optional=false) @JoinColumn(name="restaurant_id") Restaurant restaurant;
    @ManyToOne @JoinColumn(name="rider_id") Rider rider;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=24) OrderStatus status=OrderStatus.PLACED;
    @Column(nullable=false,precision=12,scale=2) BigDecimal total;
    @Column(nullable=false) boolean paid=false;
    @Column(nullable=false,unique=true,length=100) String idempotencyKey;
    Instant createdAt=Instant.now();
    Instant updatedAt=Instant.now();
    Instant acceptedAt;
    Instant readyAt;
    Instant pickedUpAt;
    Instant deliveredAt;
    String delayReason;
    protected FoodOrder() {}
    FoodOrder(Customer customer,Restaurant restaurant,BigDecimal total,String key){
        this.id=UUID.randomUUID();this.customer=customer;this.restaurant=restaurant;this.total=total;this.idempotencyKey=key;
    }
}

@Entity
@Table(name="rider_offers", indexes={
    @Index(name="ix_offer_rider_status",columnList="rider_id,status,expiresAt"),
    @Index(name="ix_offer_order",columnList="order_id")
})
class RiderOffer {
    @Id UUID id=UUID.randomUUID();
    @ManyToOne(optional=false) @JoinColumn(name="rider_id") Rider rider;
    @ManyToOne(optional=false) @JoinColumn(name="order_id") FoodOrder order;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=16) OfferStatus status=OfferStatus.PENDING;
    Instant createdAt=Instant.now();
    Instant expiresAt;
    Instant respondedAt;
    protected RiderOffer() {}
    RiderOffer(Rider rider,FoodOrder order,Instant expiresAt){this.rider=rider;this.order=order;this.expiresAt=expiresAt;}
}

@Entity
@Table(name="dispatch_queue", indexes=@Index(name="ix_dispatch_queue_status",columnList="status,createdAt"))
class DispatchJob {
    @Id UUID id=UUID.randomUUID();
    @OneToOne(optional=false) @JoinColumn(name="order_id",unique=true) FoodOrder order;
    @Enumerated(EnumType.STRING) @Column(nullable=false,length=16) QueueStatus status=QueueStatus.PENDING;
    Instant createdAt=Instant.now();
    Instant updatedAt=Instant.now();
    protected DispatchJob() {}
    DispatchJob(FoodOrder order){this.order=order;}
}

@Entity
@Table(name="rider_location_pings", indexes=@Index(name="ix_ping_rider_time",columnList="rider_id,recordedAt"))
class RiderLocationPing {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @ManyToOne(optional=false) @JoinColumn(name="rider_id") Rider rider;
    Double latitude;
    Double longitude;
    Instant recordedAt=Instant.now();
    protected RiderLocationPing() {}
    RiderLocationPing(Rider rider,double lat,double lng){this.rider=rider;this.latitude=lat;this.longitude=lng;}
}

@Entity
@Table(name="payment_events", uniqueConstraints=@UniqueConstraint(name="uk_payment_provider_event",columnNames="providerEventId"))
class PaymentEvent {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) Long id;
    @Column(nullable=false,unique=true,length=190) String providerEventId;
    @Column(nullable=false,length=80) String eventType;
    Instant receivedAt=Instant.now();
    protected PaymentEvent() {}
    PaymentEvent(String id,String type){this.providerEventId=id;this.eventType=type;}
}
