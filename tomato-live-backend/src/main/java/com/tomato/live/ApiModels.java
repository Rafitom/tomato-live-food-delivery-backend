package com.tomato.live;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.*;

record RegisterRequest(@Email @NotBlank String email,@Size(min=8,max=100) String password,@NotBlank String name) {}
record LoginRequest(@Email @NotBlank String email,@NotBlank String password) {}
record AuthResponse(String token,String tokenType,String role,String userId) {}
record CreateOrderRequest(@NotNull UUID restaurantId,@NotNull @DecimalMin("0.01") BigDecimal total) {}
record StatusRequest(@NotNull OrderStatus status) {}
record LocationRequest(@DecimalMin("-90.0") @DecimalMax("90.0") double lat,@DecimalMin("-180.0") @DecimalMax("180.0") double lng) {}
record OrderResponse(String id,String status,BigDecimal total,String customerId,String restaurantId,String riderId,
                     String createdAt,String updatedAt,String etaMinutes,String delayReason) {}
record OfferResponse(String offer_id,String order_id,String expires_at) {}
record OffersEnvelope(List<OfferResponse> offers) {}
record AcceptResponse(String offer_id,String order_id,String status) {}
record ActorRequest(@Min(0) int riders,@Min(0) int restaurants,@Min(0) int customers,Near near,@Min(1) @Max(20) int rider_capacity) {
    record Near(@DecimalMin("-90.0") @DecimalMax("90.0") double lat,@DecimalMin("-180.0") @DecimalMax("180.0") double lng) {}
}
record Actor(String id,String email,String token,Integer capacity) {}
record ActorsResponse(List<Actor> riders,List<Actor> restaurants,List<Actor> customers) {}
record SupportRequest(@NotNull UUID orderId,@NotBlank String question) {}
record SupportResponse(String answer,String orderId,String status,String delayReason,String source) {}
