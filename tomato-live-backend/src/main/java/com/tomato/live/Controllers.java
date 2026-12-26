package com.tomato.live;

import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.time.Instant;
import java.util.*;

@RestController
class RootController {
    @GetMapping("/")
    ResponseEntity<Void> root() {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(java.net.URI.create("/docs"))
                .build();
    }
}

@RestController
@RequestMapping("/api")
class AuthController {
    private final AuthService auth;
    AuthController(AuthService a){auth=a;}
    @PostMapping("/auth/register") ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest r){return ResponseEntity.status(201).body(auth.register(r));}
    @PostMapping("/auth/login") AuthResponse login(@Valid @RequestBody LoginRequest r){return auth.login(r);}
    @GetMapping("/health") Map<String,String> health(){return Map.of("service","tomato-live","status","UP");}
}

@RestController
@RequestMapping("/api/orders")
class OrderController {
    private final OrderService service;private final TrackingService tracking;
    OrderController(OrderService s,TrackingService t){service=s;tracking=t;}
    @PostMapping OrderResponse create(Authentication a,@RequestHeader(value="Idempotency-Key",required=false) String key,@Valid @RequestBody CreateOrderRequest r){return service.create(a.getName(),key,r);}
    @GetMapping("/{id}") OrderResponse get(@PathVariable UUID id){return service.get(id);}
    @PostMapping("/{id}/status") @PreAuthorize("hasAnyRole('RESTAURANT','ADMIN')") OrderResponse status(@PathVariable UUID id,@Valid @RequestBody StatusRequest r){return service.changeStatus(id,r.status());}
    @GetMapping(value="/{id}/track",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter track(@PathVariable UUID id){
        service.get(id);
        SseEmitter emitter=new SseEmitter(0L);tracking.subscribe(id,emitter);
        try{emitter.send(SseEmitter.event().name("connected").data(Map.of("order_id",id.toString(),"connected_at",Instant.now().toString())));}catch(Exception e){emitter.completeWithError(e);}
        return emitter;
    }
}

@RestController
@RequestMapping("/api/riders")
class RiderController {
    private final RiderService riders;
    RiderController(RiderService r){riders=r;}
    @PostMapping("/{id}/location") @PreAuthorize("hasAnyRole('RIDER','ADMIN')") ResponseEntity<Void> location(@PathVariable UUID id,@Valid @RequestBody LocationRequest r){riders.location(id,r.lat(),r.lng());return ResponseEntity.noContent().build();}
    @GetMapping("/{id}/offers") @PreAuthorize("hasAnyRole('RIDER','ADMIN')") OffersEnvelope offers(@PathVariable UUID id){return riders.offers(id);}
    @PostMapping("/{id}/offers/{offerId}/accept") @PreAuthorize("hasAnyRole('RIDER','ADMIN')") AcceptResponse accept(@PathVariable UUID id,@PathVariable UUID offerId){return riders.accept(id,offerId);}
}

@RestController
@RequestMapping("/api/payments")
class PaymentController {
    private final PaymentService payments;
    PaymentController(PaymentService p){payments=p;}
    @PostMapping(value="/webhook",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Map<String,String>> webhook(@RequestBody String raw,@RequestHeader("X-Signature") String signature){
        String result=payments.handle(raw,signature);return ResponseEntity.ok(Map.of("status",result));
    }
}

@RestController
@RequestMapping("/api/support")
class SupportController {
    private final SupportService support;
    SupportController(SupportService s){support=s;}
    @PostMapping({"/ask","/chat"}) SupportResponse ask(@Valid @RequestBody SupportRequest r){return support.answer(r.orderId(),r.question());}
}

@RestController
@RequestMapping("/api/eval")
class EvaluationController {
    private final UserRepository users;private final CustomerRepository customers;private final RestaurantRepository restaurants;private final RiderRepository riders;
    private final org.springframework.security.crypto.password.PasswordEncoder encoder;private final JwtService jwt;
    @Value("${app.eval.enabled:false}") boolean enabled;
    EvaluationController(UserRepository u,CustomerRepository c,RestaurantRepository r,RiderRepository riders,org.springframework.security.crypto.password.PasswordEncoder e,JwtService j){
        users=u;customers=c;restaurants=r;this.riders=riders;encoder=e;jwt=j;
    }
    @PostMapping("/actors")
    @org.springframework.transaction.annotation.Transactional
    ActorsResponse actors(@Valid @RequestBody ActorRequest req){
        if(!enabled)throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND,"Evaluation hooks are disabled");
        var ra=new ArrayList<Actor>();var resa=new ArrayList<Actor>();var ca=new ArrayList<Actor>();
        for(int i=0;i<req.riders();i++){
            AppUser u=create("rider"+UUID.randomUUID()+"@eval.local",Role.RIDER);Rider r=new Rider(u,req.rider_capacity());r.latitude=req.near().lat();r.longitude=req.near().lng();riders.save(r);
            ra.add(actor(u,req.rider_capacity()));
        }
        for(int i=0;i<req.restaurants();i++){
            AppUser u=create("restaurant"+UUID.randomUUID()+"@eval.local",Role.RESTAURANT);restaurants.save(new Restaurant(u,"Eval Restaurant "+(i+1),req.near().lat(),req.near().lng()));
            resa.add(actor(u,null));
        }
        for(int i=0;i<req.customers();i++){
            AppUser u=create("customer"+UUID.randomUUID()+"@eval.local",Role.CUSTOMER);customers.save(new Customer(u,"Eval Customer "+(i+1)));
            ca.add(actor(u,null));
        }
        return new ActorsResponse(ra,resa,ca);
    }
    private AppUser create(String email,Role role){return users.save(new AppUser(email,encoder.encode(UUID.randomUUID().toString()),role));}
    private Actor actor(AppUser u,Integer capacity){return new Actor(u.id.toString(),u.email,jwt.generate(u),capacity);}
}

