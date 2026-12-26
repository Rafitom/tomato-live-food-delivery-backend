package com.tomato.live;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.*;
import java.time.*;
import java.util.*;

@Service
class AuthService {

    private final UserRepository users;
    private final CustomerRepository customers;
    private final PasswordEncoder encoder;
    private final JwtService jwt;

    AuthService(UserRepository u, CustomerRepository c,
                PasswordEncoder e, JwtService j) {
        users = u;
        customers = c;
        encoder = e;
        jwt = j;
    }

    @Transactional
    AuthResponse register(RegisterRequest r) {
        if (users.findByEmail(r.email().toLowerCase()).isPresent()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Email already registered");
        }

        AppUser u = users.save(new AppUser(
                r.email().toLowerCase(),
                encoder.encode(r.password()),
                Role.CUSTOMER));

        customers.save(new Customer(u, r.name()));
        return response(u);
    }

    AuthResponse login(LoginRequest r) {
        AppUser u = users.findByEmail(r.email().toLowerCase())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Invalid credentials"));

        if (!u.active || !encoder.matches(r.password(), u.passwordHash)) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }

        return response(u);
    }

    AuthResponse response(AppUser u) {
        return new AuthResponse(
                jwt.generate(u), "Bearer", u.role.name(), u.id.toString());
    }
}

@Service
class OrderService {

    private final OrderRepository orders;
    private final CustomerRepository customers;
    private final RestaurantRepository restaurants;
    private final DispatchJobRepository queue;
    private final TrackingService tracking;
    private final UserRepository users;

    OrderService(OrderRepository o, CustomerRepository c,
                 RestaurantRepository r, DispatchJobRepository q,
                 TrackingService t, UserRepository users) {
        orders = o;
        customers = c;
        restaurants = r;
        queue = q;
        tracking = t;
        this.users = users;
    }

    @Transactional
    OrderResponse create(String email, String key, CreateOrderRequest req) {
        if (key == null || key.isBlank() || key.length() > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Idempotency-Key header is required (max 100 characters)");
        }

        var existing = orders.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            return view(existing.get());
        }

        AppUser u = findUserByEmail(email);

        Customer customer = customers.findById(u.id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.FORBIDDEN, "Customer account required"));

        Restaurant restaurant = restaurants.findById(req.restaurantId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Restaurant not found"));

        FoodOrder order = orders.save(new FoodOrder(
                customer,
                restaurant,
                req.total().setScale(2, RoundingMode.HALF_UP),
                key));

        queue.save(new DispatchJob(order));
        tracking.publish(order);

        return view(order);
    }

    AppUser findUserByEmail(String email) {
        return users.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED));
    }

    @Transactional
    OrderResponse changeStatus(UUID id, OrderStatus next) {
        FoodOrder o = orders.lockById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Order not found"));

        if (next == OrderStatus.ACCEPTED && !o.paid) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order cannot be accepted before payment succeeds");
        }

        boolean ok = switch (o.status) {
            case PLACED -> next == OrderStatus.ACCEPTED
                    || next == OrderStatus.CANCELLED;
            case ACCEPTED -> next == OrderStatus.READY
                    || next == OrderStatus.CANCELLED;
            case READY -> next == OrderStatus.PICKED_UP
                    || next == OrderStatus.CANCELLED;
            case PICKED_UP -> next == OrderStatus.DELIVERED;
            default -> false;
        };

        if (!ok) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Invalid order status transition: "
                            + o.status + " -> " + next);
        }

        o.status = next;
        o.updatedAt = Instant.now();

        if (next == OrderStatus.ACCEPTED) o.acceptedAt = Instant.now();
        if (next == OrderStatus.READY) o.readyAt = Instant.now();
        if (next == OrderStatus.PICKED_UP) o.pickedUpAt = Instant.now();
        if (next == OrderStatus.DELIVERED) o.deliveredAt = Instant.now();

        tracking.publish(o);
        return view(o);
    }

    @Transactional(readOnly = true)
    OrderResponse get(UUID id) {
        return view(orders.findById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Order not found")));
    }

    OrderResponse view(FoodOrder o) {
        String eta = null;

        if (o.status == OrderStatus.PICKED_UP) eta = "10";
        if (o.status == OrderStatus.DELIVERED) eta = "0";

        return new OrderResponse(
                o.id.toString(),
                o.status.name(),
                o.total,
                o.customer.id.toString(),
                o.restaurant.id.toString(),
                o.rider == null ? null : o.rider.id.toString(),
                o.createdAt.toString(),
                o.updatedAt.toString(),
                eta,
                o.delayReason);
    }
}

@Service
class TrackingService {

    private final Map<UUID, List<org.springframework.web.servlet.mvc.method.annotation.SseEmitter>>
            clients = new java.util.concurrent.ConcurrentHashMap<>();

    void subscribe(UUID id,
                   org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter) {
        clients.computeIfAbsent(
                id, k -> new java.util.concurrent.CopyOnWriteArrayList<>())
                .add(emitter);

        emitter.onCompletion(() -> remove(id, emitter));
        emitter.onTimeout(() -> remove(id, emitter));
        emitter.onError(e -> remove(id, emitter));
    }

    void publish(FoodOrder o) {
        var list = clients.get(o.id);

        if (list == null) return;

        var payload = Map.of(
                "order_id", o.id.toString(),
                "status", o.status.name(),
                "rider_id", o.rider == null ? "" : o.rider.id.toString(),
                "updated_at", o.updatedAt.toString());

        for (var e : list) {
            try {
                e.send(
                        org.springframework.web.servlet.mvc.method.annotation.SseEmitter
                                .event()
                                .name("order-update")
                                .data(payload));
            } catch (Exception ex) {
                remove(o.id, e);
            }
        }
    }

    private void remove(
            UUID id,
            org.springframework.web.servlet.mvc.method.annotation.SseEmitter e) {
        var l = clients.get(id);
        if (l != null) l.remove(e);
    }
}

@Service
class RiderService {

    private final RiderRepository riders;
    private final LocationPingRepository pings;
    private final OrderRepository orders;
    private final OfferRepository offers;
    private final TrackingService tracking;

    RiderService(RiderRepository r, LocationPingRepository p,
                 OrderRepository o, OfferRepository f,
                 TrackingService t) {
        riders = r;
        pings = p;
        orders = o;
        offers = f;
        tracking = t;
    }

    @Transactional
    void location(UUID id, double lat, double lng) {
        Rider r = riders.lockById(id)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Rider not found"));

        r.latitude = lat;
        r.longitude = lng;
        r.lastSeenAt = Instant.now();
        r.online = true;
        r.available = true;

        pings.save(new RiderLocationPing(r, lat, lng));
    }

    @Transactional(readOnly = true)
    OffersEnvelope offers(UUID id) {
        if (!riders.existsById(id)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Rider not found");
        }

        var list = offers.findByRiderIdAndStatusOrderByCreatedAtDesc(
                id, OfferStatus.PENDING)
                .stream()
                .filter(x -> x.expiresAt.isAfter(Instant.now()))
                .map(x -> new OfferResponse(
                        x.id.toString(),
                        x.order.id.toString(),
                        x.expiresAt.toString()))
                .toList();

        return new OffersEnvelope(list);
    }

    @Transactional
    AcceptResponse accept(UUID riderId, UUID offerId) {
        RiderOffer offer = offers.lockById(offerId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Offer not found"));

        if (!offer.rider.id.equals(riderId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Offer belongs to another rider");
        }

        if (offer.status != OfferStatus.PENDING) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Offer is no longer pending");
        }

        if (offer.expiresAt.isBefore(Instant.now())) {
            offer.status = OfferStatus.EXPIRED;
            throw new ResponseStatusException(
                    HttpStatus.GONE, "Offer expired");
        }

        FoodOrder order = orders.lockById(offer.order.id)
                .orElseThrow();

        Rider rider = riders.lockById(riderId)
                .orElseThrow();

        if (!order.paid) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order payment has not succeeded");
        }

        if (order.rider != null || order.status != OrderStatus.PLACED) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Order already assigned");
        }

        long active = orders.countByRiderAndStatusIn(
                rider,
                List.of(
                        OrderStatus.ACCEPTED,
                        OrderStatus.READY,
                        OrderStatus.PICKED_UP));

        if (active >= rider.capacity) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Rider capacity reached");
        }

        rider.available = active + 1 < rider.capacity;

        order.rider = rider;
        order.status = OrderStatus.ACCEPTED;
        order.acceptedAt = Instant.now();
        order.updatedAt = Instant.now();

        offer.status = OfferStatus.ACCEPTED;
        offer.respondedAt = Instant.now();

        offers.findByStatusAndExpiresAtBefore(
                OfferStatus.PENDING, Instant.now())
                .stream()
                .filter(x -> x.order.id.equals(order.id))
                .forEach(x -> x.status = OfferStatus.EXPIRED);

        tracking.publish(order);

        return new AcceptResponse(
                offer.id.toString(),
                order.id.toString(),
                "ACCEPTED");
    }
}

@Service
class DispatchService {

    private final DispatchJobRepository jobs;
    private final OfferRepository offers;
    private final RiderRepository riders;
    private final OrderRepository orders;

    @Value("${app.dispatch.offer-timeout-seconds:30}")
    long timeout;

    @Value("${app.rider.offline-after-seconds:60}")
    long offlineAfter;

    @Value("${app.dispatch.search-radius-km:8.0}")
    double radius;

    DispatchService(DispatchJobRepository j, OfferRepository o,
                    RiderRepository r, OrderRepository orders) {
        jobs = j;
        offers = o;
        riders = r;
        this.orders = orders;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 1000)
    @Transactional
    void processQueue() {
        Instant now = Instant.now();

        for (Rider r : riders.findByOnlineTrueAndAvailableTrue()) {
            if (r.lastSeenAt == null
                    || r.lastSeenAt.isBefore(now.minusSeconds(offlineAfter))) {
                r.online = false;
            }
        }

        for (RiderOffer old : offers.findByStatusAndExpiresAtBefore(
                OfferStatus.PENDING, now)) {
            old.status = OfferStatus.EXPIRED;

            if (old.order.status == OrderStatus.PLACED
                    && old.order.rider == null) {
                enqueueAgain(old.order);
            }
        }

        for (DispatchJob job : jobs.findTop30ByStatusOrderByCreatedAtAsc(
                QueueStatus.PENDING)) {

            FoodOrder order = orders.lockById(job.order.id).orElse(null);

            if (order != null && !order.paid) {
                continue;
            }

            if (order == null || order.status != OrderStatus.PLACED
                    || order.rider != null) {
                job.status = QueueStatus.DONE;
                continue;
            }

            Set<UUID> already = new HashSet<>();

            offers.findAll().stream()
                    .filter(x -> x.order.id.equals(order.id))
                    .forEach(x -> already.add(x.rider.id));

            Rider candidate = riders.findByOnlineTrueAndAvailableTrue()
                    .stream()
                    .filter(r -> r.latitude != null
                            && r.longitude != null
                            && !already.contains(r.id))
                    .filter(r -> orders.countByRiderAndStatusIn(
                            r,
                            List.of(
                                    OrderStatus.ACCEPTED,
                                    OrderStatus.READY,
                                    OrderStatus.PICKED_UP)) < r.capacity)
                    .filter(r -> distanceKm(
                            r.latitude, r.longitude,
                            order.restaurant.latitude,
                            order.restaurant.longitude) <= radius)
                    .min(Comparator.comparingDouble(r -> distanceKm(
                            r.latitude, r.longitude,
                            order.restaurant.latitude,
                            order.restaurant.longitude)))
                    .orElse(null);

            if (candidate == null) {
                job.status = QueueStatus.PENDING;
                job.updatedAt = now;
                continue;
            }

            offers.save(new RiderOffer(
                    candidate, order, now.plusSeconds(timeout)));

            job.status = QueueStatus.DONE;
            job.updatedAt = now;
        }
    }

    private void enqueueAgain(FoodOrder order) {
        jobs.findAll().stream()
                .filter(j -> j.order.id.equals(order.id)
                        && j.status == QueueStatus.DONE)
                .findFirst()
                .ifPresent(j -> {
                    j.status = QueueStatus.PENDING;
                    j.updatedAt = Instant.now();
                });
    }

    static double distanceKm(
            double lat1, double lon1,
            Double lat2, Double lon2) {

        if (lat2 == null || lon2 == null) {
            return Double.MAX_VALUE;
        }

        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lon2 - lon1);

        double a = Math.sin(dp / 2) * Math.sin(dp / 2)
                + Math.cos(p1) * Math.cos(p2)
                * Math.sin(dl / 2) * Math.sin(dl / 2);

        return 6371 * 2 * Math.atan2(
                Math.sqrt(a), Math.sqrt(1 - a));
    }
}

@Service
class PaymentService {

    private final PaymentEventRepository events;
    private final OrderRepository orders;

    @Value("${app.payment.webhook-secret}")
    String secret;

    PaymentService(PaymentEventRepository e, OrderRepository o) {
        events = e;
        orders = o;
    }

    @Transactional
    String handle(String raw, String signature) {
        if (signature == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Missing X-Signature");
        }

        String[] parts = signature.split(",");
        String ts = null;
        String supplied = null;

        for (String p : parts) {
            String[] kv = p.trim().split("=", 2);

            if (kv.length == 2) {
                if (kv[0].equals("t")) ts = kv[1];
                if (kv[0].equals("v1")) supplied = kv[1];
            }
        }

        if (ts == null || supplied == null) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid signature format");
        }

        try {
            long t = Long.parseLong(ts);

            if (Math.abs(Instant.now().getEpochSecond() - t) > 300) {
                throw new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Webhook timestamp outside tolerance");
            }
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid signature timestamp");
        }

        String expected = hmac(ts + "." + raw, secret);

        if (!java.security.MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                supplied.toLowerCase().getBytes(
                        java.nio.charset.StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Invalid webhook signature");
        }

        try {
            var node = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(raw);

            String eventId = node.path("id").asText();
            String type = node.path("type").asText();

            if (eventId.isBlank()) {
                throw new IllegalArgumentException("Missing event id");
            }

            if (events.existsByProviderEventId(eventId)) {
                return "duplicate";
            }

            if ("payment.succeeded".equals(type)) {
                UUID id = UUID.fromString(
                        node.path("data").path("order_id").asText());

                FoodOrder order = orders.lockById(id)
                        .orElseThrow(() -> new ResponseStatusException(
                                HttpStatus.NOT_FOUND, "Order not found"));

                BigDecimal amount = node.path("data")
                        .path("amount").decimalValue();

                if (order.total.compareTo(amount) != 0) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "Payment amount does not match order total");
                }
                order.paid = true;
                order.updatedAt = Instant.now();
            }

            events.save(new PaymentEvent(eventId, type));

            return "processed";

        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid webhook payload");
        }
    }

    private String hmac(String data, String key) {
        try {
            javax.crypto.Mac mac =
                    javax.crypto.Mac.getInstance("HmacSHA256");

            mac.init(new javax.crypto.spec.SecretKeySpec(
                    key.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    "HmacSHA256"));

            return java.util.HexFormat.of().formatHex(
                    mac.doFinal(data.getBytes(
                            java.nio.charset.StandardCharsets.UTF_8)));

        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

@Service
class SupportService {

    private final OrderRepository orders;

    SupportService(OrderRepository o) {
        orders = o;
    }

    @Transactional(readOnly = true)
    SupportResponse answer(UUID orderId, String question) {
        FoodOrder o = orders.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Order not found"));

        String delay = classify(o);

        String answer = "Order " + o.id
                + " is currently " + o.status + ".";

        if (o.status == OrderStatus.DELIVERED) {
            answer += " The order has been delivered.";
        } else if (o.status == OrderStatus.CANCELLED) {
            answer += " The order is cancelled.";
        } else {
            answer += " Current order data does not provide a guaranteed "
                    + "delivery time; please check live tracking for updates.";
        }

        if (delay != null) {
            answer += " Delay classification: " + delay + ".";
        }

        return new SupportResponse(
                answer,
                o.id.toString(),
                o.status.name(),
                delay,
                "database-order-tool");
    }

    private String classify(FoodOrder o) {
        Instant now = Instant.now();

        if (o.status == OrderStatus.PLACED
                && o.createdAt.isBefore(now.minusSeconds(15 * 60))) {
            return "RESTAURANT_CONFIRMATION_DELAY";
        }

        if (o.status == OrderStatus.ACCEPTED
                && o.acceptedAt != null
                && o.acceptedAt.isBefore(now.minusSeconds(20 * 60))) {
            return "PREPARATION_DELAY";
        }

        if (o.status == OrderStatus.READY
                && o.readyAt != null
                && o.readyAt.isBefore(now.minusSeconds(15 * 60))) {
            return "RIDER_PICKUP_DELAY";
        }

        if (o.status == OrderStatus.PICKED_UP
                && o.pickedUpAt != null
                && o.pickedUpAt.isBefore(now.minusSeconds(30 * 60))) {
            return "DELIVERY_DELAY";
        }

        return o.delayReason;
    }
}
