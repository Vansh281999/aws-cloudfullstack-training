package com.eventhub;
import java.util.*;
import java.time.Instant;
import java.util.concurrent.Callable;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
@RestController
public class InventoryController {
 private final DynamoDbClient db;
 public InventoryController(DynamoDbClient db){this.db=db;}
 static AttributeValue s(String v){return AttributeValue.fromS(v);}
 static AttributeValue n(long v){return AttributeValue.fromN(Long.toString(v));}
 static String table(String v){return "eventhub-dev-"+v;}
 static <T> Mono<T> work(Callable<T> c){return Mono.fromCallable(c).subscribeOn(Schedulers.boundedElastic());}
 static void fail(HttpStatus h,String m){throw new ResponseStatusException(h,m);}
 static void admin(Jwt j){if(j==null||!Optional.ofNullable(j.getClaimAsStringList("cognito:groups")).orElse(List.of()).contains("Admins"))fail(HttpStatus.FORBIDDEN,"Admin required");}
 static String text(Map<String,Object> b,String k){Object v=b.get(k);if(!(v instanceof String t)||t.isBlank()||t.length()>200)fail(HttpStatus.BAD_REQUEST,"Invalid "+k);return (String)v;}
 static Map<String,Object> view(Map<String,AttributeValue> a){Map<String,Object> m=new LinkedHashMap<>();a.forEach((k,v)->{if(v.s()!=null)m.put(k,v.s());else if(v.n()!=null)m.put(k,Long.parseLong(v.n()));else if(v.hasSs())m.put(k,v.ss());});return m;}
 Map<String,AttributeValue> get(String t,Map<String,AttributeValue> key){var a=db.getItem(r->r.tableName(table(t)).key(key).consistentRead(true)).item();if(a.isEmpty())fail(HttpStatus.NOT_FOUND,"Not found");return a;}
 @PostMapping("/admin/events") Mono<Map<String,Object>> create(@AuthenticationPrincipal Jwt j,@RequestBody Map<String,Object>b){return work(()->{admin(j);String id=UUID.randomUUID().toString();String start;try{start=Instant.parse(text(b,"startAt")).toString();}catch(Exception e){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid startAt");}String currency=text(b,"currency").toLowerCase(Locale.ROOT);if(!currency.matches("[a-z]{3}"))fail(HttpStatus.BAD_REQUEST,"Invalid currency");var a=Map.of("eventId",s(id),"title",s(text(b,"title")),"category",s(text(b,"category")),"venue",s(text(b,"venue")),"startAt",s(start),"currency",s(currency),"status",s("DRAFT"));db.putItem(r->r.tableName(table("events")).item(a).conditionExpression("attribute_not_exists(eventId)"));return view(a);});}
 @GetMapping("/events") Mono<Map<String,Object>> events(){return work(()->{var r=db.query(q->q.tableName(table("events")).indexName("status").keyConditionExpression("#s = :p").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":p",s("PUBLISHED"))).limit(100));return Map.of("items",r.items().stream().map(InventoryController::view).toList(),"truncated",!r.lastEvaluatedKey().isEmpty());});}
 @GetMapping("/events/{id}") Mono<Map<String,Object>> event(@PathVariable String id){return work(()->{var a=get("events",Map.of("eventId",s(id)));if(!"PUBLISHED".equals(a.get("status").s()))fail(HttpStatus.NOT_FOUND,"Not found");return view(a);});}
 @PutMapping("/admin/events/{id}/seats") Mono<Map<String,Object>> seats(@AuthenticationPrincipal Jwt j,@PathVariable String id,@RequestBody List<Map<String,Object>> body){return work(()->{admin(j);if(body.isEmpty()||body.size()>98)fail(HttpStatus.BAD_REQUEST,"Provide 1-98 seats per request");List<TransactWriteItem> tx=new ArrayList<>();tx.add(TransactWriteItem.builder().conditionCheck(ConditionCheck.builder().tableName(table("events")).key(Map.of("eventId",s(id))).conditionExpression("#s = :d").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":d",s("DRAFT"))).build()).build());Set<String> ids=new HashSet<>();for(var b:body){String seat=text(b,"seatId");if(!ids.add(seat))fail(HttpStatus.BAD_REQUEST,"Duplicate seat");long price;try{price=Long.parseLong(b.get("priceMinor").toString());}catch(Exception e){throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid price");}if(price<1||price>100000000)fail(HttpStatus.BAD_REQUEST,"Invalid price");var a=Map.of("eventId",s(id),"seatId",s(seat),"section",s(text(b,"section")),"row",s(text(b,"row")),"number",s(text(b,"number")),"priceMinor",n(price),"status",s("AVAILABLE"),"version",n(0));tx.add(TransactWriteItem.builder().put(Put.builder().tableName(table("seats")).item(a).conditionExpression("attribute_not_exists(seatId)").build()).build());}transact(tx);return Map.of("created",body.size());});}
 void transact(List<TransactWriteItem> tx){try{db.transactWriteItems(r->r.transactItems(tx));}catch(TransactionCanceledException e){fail(HttpStatus.CONFLICT,"Inventory conflict");}}
 @PostMapping("/admin/events/{id}/publish") Mono<Map<String,Object>> publish(@AuthenticationPrincipal Jwt j,@PathVariable String id){return work(()->{admin(j);if(db.query(q->q.tableName(table("seats")).keyConditionExpression("eventId = :e").expressionAttributeValues(Map.of(":e",s(id))).consistentRead(true).limit(1)).count()==0)fail(HttpStatus.CONFLICT,"No seats");try{db.updateItem(r->r.tableName(table("events")).key(Map.of("eventId",s(id))).updateExpression("SET #s = :p").conditionExpression("#s = :d").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":p",s("PUBLISHED"),":d",s("DRAFT"))));}catch(ConditionalCheckFailedException e){fail(HttpStatus.CONFLICT,"Not draft");}return Map.of("eventId",id,"status","PUBLISHED");});}
 @GetMapping("/events/{id}/seats") Mono<Map<String,Object>> availability(@PathVariable String id){return work(()->{var a=get("events",Map.of("eventId",s(id)));if(!"PUBLISHED".equals(a.get("status").s()))fail(HttpStatus.NOT_FOUND,"Not found");var r=db.query(q->q.tableName(table("seats")).keyConditionExpression("eventId = :e").expressionAttributeValues(Map.of(":e",s(id))).consistentRead(true).limit(100));return Map.of("items",r.items().stream().map(x->{var m=view(x);m.remove("reservationId");if("RESERVED".equals(m.get("status")) && m.get("expiresAt") instanceof Long expiry && expiry <= Instant.now().getEpochSecond()){m.put("status","AVAILABLE");}m.remove("expiresAt");return m;}).toList(),"truncated",!r.lastEvaluatedKey().isEmpty());});}
}
