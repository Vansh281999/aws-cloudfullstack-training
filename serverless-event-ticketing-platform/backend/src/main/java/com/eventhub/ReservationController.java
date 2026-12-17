package com.eventhub;

import java.time.Instant;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import static com.eventhub.InventoryController.*;

@RestController
public class ReservationController {
 private final DynamoDbClient db;
 public ReservationController(DynamoDbClient db){this.db=db;}
 record Request(String eventId,List<String> seatIds){}
 static String owner(Jwt jwt){if(jwt==null||jwt.getSubject()==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);return jwt.getSubject();}
 Map<String,AttributeValue> read(String t,Map<String,AttributeValue> key){return db.getItem(r->r.tableName(table(t)).key(key).consistentRead(true)).item();}
 static Map<String,AttributeValue> seatKey(String event,String seat){return Map.of("eventId",s(event),"seatId",s(seat));}
 static Map<String,AttributeValue> orderKey(String id){return Map.of("orderId",s(id));}
 static String str(Map<String,AttributeValue> a,String k){return a.get(k).s();}
 static long num(Map<String,AttributeValue> a,String k){return Long.parseLong(a.get(k).n());}
 static Map<String,Object> orderView(Map<String,AttributeValue> a){var m=view(a);if("RESERVED".equals(m.get("status"))&&num(a,"expiresAt")<=Instant.now().getEpochSecond())m.put("status","EXPIRED");return m;}
 Map<String,AttributeValue> owned(String id,String user){var a=read("orders",orderKey(id));if(a.isEmpty()||!user.equals(str(a,"ownerId")))throw new ResponseStatusException(HttpStatus.NOT_FOUND);return a;}
 @PostMapping("/reservations") Mono<Map<String,Object>> reserve(@AuthenticationPrincipal Jwt jwt,@RequestHeader("Idempotency-Key") String key,@RequestBody Request body){return work(()->reserveNow(owner(jwt),key,body));}
 Map<String,Object> reserveNow(String user,String key,Request body){
  if(key.isBlank()||key.length()>128||body.eventId()==null||body.eventId().isBlank()||body.eventId().length()>200||body.seatIds()==null||body.seatIds().isEmpty()||body.seatIds().size()>10||body.seatIds().stream().anyMatch(x->x==null||x.isBlank()||x.length()>200)||new HashSet<>(body.seatIds()).size()!=body.seatIds().size())throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid reservation");
  String event=body.eventId();var seats=new TreeSet<>(body.seatIds());String id=UUID.nameUUIDFromBytes((user+"\n"+key).getBytes(StandardCharsets.UTF_8)).toString();
  var previous=read("orders",orderKey(id));if(!previous.isEmpty())return replay(previous,user,event,seats);
  var ev=read("events",Map.of("eventId",s(event)));if(ev.isEmpty()||!"PUBLISHED".equals(str(ev,"status")))throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Event not found");
  long now=Instant.now().getEpochSecond(), expiry=now+600,total=0;
  List<TransactWriteItem> tx=new ArrayList<>();
  tx.add(TransactWriteItem.builder().conditionCheck(ConditionCheck.builder().tableName(table("events")).key(Map.of("eventId",s(event))).conditionExpression("#s = :p AND currency = :c").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":p",s("PUBLISHED"),":c",ev.get("currency"))).build()).build());
  for(String seat:seats){var a=read("seats",seatKey(event,seat));if(a.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Seat not found");long price=num(a,"priceMinor");total=Math.addExact(total,price);
   tx.add(TransactWriteItem.builder().update(Update.builder().tableName(table("seats")).key(seatKey(event,seat)).conditionExpression("priceMinor = :price AND (#s = :a OR (#s = :r AND expiresAt <= :now))").updateExpression("SET #s = :r, reservationId = :id, expiresAt = :expiry ADD version :one").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":price",n(price),":a",s("AVAILABLE"),":r",s("RESERVED"),":now",n(now),":id",s(id),":expiry",n(expiry),":one",n(1))).build()).build());
  }
  Map<String,AttributeValue> order=new HashMap<>(Map.of("orderId",s(id),"ownerId",s(user),"eventId",s(event),"seatIds",AttributeValue.builder().ss(seats).build(),"status",s("RESERVED"),"createdAt",s(Instant.ofEpochSecond(now).toString()),"expiresAt",n(expiry),"totalMinor",n(total),"currency",ev.get("currency")));
  tx.add(TransactWriteItem.builder().put(Put.builder().tableName(table("orders")).item(order).conditionExpression("attribute_not_exists(orderId)").build()).build());
  try{db.transactWriteItems(r->r.transactItems(tx));}catch(TransactionCanceledException e){var existing=read("orders",orderKey(id));if(!existing.isEmpty())return replay(existing,user,event,seats);throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation conflict; refresh availability");}
  return orderView(order);
 }
 static Map<String,Object> replay(Map<String,AttributeValue> a,String user,String event,Set<String> seats){if(!user.equals(str(a,"ownerId"))||!event.equals(str(a,"eventId"))||!seats.equals(new HashSet<>(a.get("seatIds").ss())))throw new ResponseStatusException(HttpStatus.CONFLICT,"Idempotency key already used");return orderView(a);}
 @GetMapping("/orders/{id}") Mono<Map<String,Object>> order(@AuthenticationPrincipal Jwt jwt,@PathVariable String id){return work(()->orderView(owned(id,owner(jwt))));}
 @GetMapping("/orders") Mono<Map<String,Object>> orders(@AuthenticationPrincipal Jwt jwt){return work(()->{var r=db.query(q->q.tableName(table("orders")).indexName("owner").keyConditionExpression("ownerId = :u").expressionAttributeValues(Map.of(":u",s(owner(jwt)))).scanIndexForward(false).limit(100));return Map.of("items",r.items().stream().map(ReservationController::orderView).toList(),"truncated",!r.lastEvaluatedKey().isEmpty());});}
 @PostMapping("/orders/{id}/cancel") Mono<Map<String,Object>> cancel(@AuthenticationPrincipal Jwt jwt,@PathVariable String id){return work(()->{String user=owner(jwt);var a=owned(id,user);if("CANCELLED".equals(str(a,"status")))return orderView(a);if(!"RESERVED".equals(str(a,"status"))||num(a,"expiresAt")<=Instant.now().getEpochSecond())throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation not active");List<TransactWriteItem> tx=new ArrayList<>();tx.add(TransactWriteItem.builder().update(Update.builder().tableName(table("orders")).key(orderKey(id)).conditionExpression("#s = :r AND ownerId = :u AND expiresAt > :now").updateExpression("SET #s = :c").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":r",s("RESERVED"),":u",s(user),":now",n(Instant.now().getEpochSecond()),":c",s("CANCELLED"))).build()).build());for(String seat:a.get("seatIds").ss())tx.add(TransactWriteItem.builder().update(Update.builder().tableName(table("seats")).key(seatKey(str(a,"eventId"),seat)).conditionExpression("#s = :r AND reservationId = :id").updateExpression("SET #s = :a REMOVE reservationId, expiresAt ADD version :one").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":r",s("RESERVED"),":id",s(id),":a",s("AVAILABLE"),":one",n(1))).build()).build());try{db.transactWriteItems(r->r.transactItems(tx));}catch(TransactionCanceledException e){throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation changed");}return orderView(owned(id,user));});}
}
