package com.eventhub;
import java.util.*;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;
import java.net.URI;
import java.net.http.*;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import com.fasterxml.jackson.databind.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import static com.eventhub.InventoryController.*;
import static com.eventhub.ReservationController.*;
@RestController
public class PaymentController {
 private final DynamoDbClient db; private final ReservationController orders; private final ObjectMapper json; private final HttpClient http=HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(5)).build();
 public PaymentController(DynamoDbClient db,ReservationController orders,ObjectMapper json){this.db=db;this.orders=orders;this.json=json;}
 private static final class Parameters {
  static final software.amazon.awssdk.services.ssm.SsmClient CLIENT = software.amazon.awssdk.services.ssm.SsmClient.builder().httpClientBuilder(software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient.builder()).build();
 }
 static String secret(String key){
  if(!Set.of("STRIPE_SECRET_KEY","STRIPE_WEBHOOK_SECRET").contains(key))throw new IllegalArgumentException("Unknown parameter");
  try {
   String v=Parameters.CLIENT.getParameter(r->r.name("/eventhub/dev/"+key).withDecryption(true)).parameter().value();
   if(v==null||v.isBlank())throw new IllegalStateException("Empty parameter");
   return v;
  } catch(RuntimeException e){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Payment configuration unavailable");}
 }
 static String enc(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8);}
 JsonNode stripe(String path,String form,String key)throws Exception{String token=secret("STRIPE_SECRET_KEY");if(!token.startsWith("sk_test_"))throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Test mode required");var req=HttpRequest.newBuilder(URI.create("https://api.stripe.com/v1/"+path)).timeout(java.time.Duration.ofSeconds(15)).header("Authorization","Bearer "+token).header("Content-Type","application/x-www-form-urlencoded").header("Idempotency-Key",key).POST(HttpRequest.BodyPublishers.ofString(form)).build();var res=http.send(req,HttpResponse.BodyHandlers.ofString());if(res.statusCode()/100!=2)throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Payment provider rejected request");return json.readTree(res.body());}
 static boolean demoMode(){return "demo".equals(System.getenv("EVENTHUB_PAYMENT_MODE"));}
 @PostMapping("/orders/{id}/payment") Mono<Map<String,Object>> payment(@AuthenticationPrincipal Jwt jwt,@PathVariable String id,@RequestParam(name="outcome",defaultValue="success") String outcome){return work(()->{String user=owner(jwt);var a=orders.owned(id,user);if(demoMode()){if("declined".equals(outcome))return demoDecline(id,user,a);if(!"success".equals(outcome))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid demo outcome");return demoConfirm(id,user,a);}if(!"success".equals(outcome))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Simulation is only available in demo mode");if(!"RESERVED".equals(str(a,"status"))||num(a,"expiresAt")<=Instant.now().getEpochSecond())throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation expired");var p=stripe("payment_intents","amount="+num(a,"totalMinor")+"&currency="+enc(str(a,"currency"))+"&payment_method_types[]=card&metadata[orderId]="+enc(id),"eventhub-pay-"+id);return Map.of("mode","stripe","clientSecret",p.path("client_secret").asText(),"paymentIntentId",p.path("id").asText());});}
 static boolean signature(String body,String header,String secret,long now)throws Exception{String t=null;List<String> sigs=new ArrayList<>();for(String part:header.split(",")){String[] kv=part.trim().split("=",2);if(kv.length!=2)continue;if(kv[0].equals("t"))t=kv[1];if(kv[0].equals("v1"))sigs.add(kv[1]);}if(t==null)return false;try{if(Math.abs(Math.subtractExact(now,Long.parseLong(t)))>300)return false;}catch(ArithmeticException|NumberFormatException e){return false;}Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));byte[] expected=mac.doFinal((t+"."+body).getBytes(StandardCharsets.UTF_8));for(String sig:sigs){try{if(MessageDigest.isEqual(expected,HexFormat.of().parseHex(sig)))return true;}catch(IllegalArgumentException ignored){}}return false;}
 @PostMapping("/payments/webhook") Mono<Map<String,Object>> webhook(@RequestHeader("Stripe-Signature") String header,@RequestBody String body){return work(()->{if(demoMode())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Stripe disabled in demo mode");if(!signature(body,header,secret("STRIPE_WEBHOOK_SECRET"),Instant.now().getEpochSecond()))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid signature");var event=json.readTree(body);if(event.path("livemode").asBoolean()||!"payment_intent.succeeded".equals(event.path("type").asText()))return Map.of("received",true);var p=event.path("data").path("object");String id=p.path("metadata").path("orderId").asText(), pi=p.path("id").asText();if(id.isBlank()||pi.isBlank())return Map.of("received",true);var a=orders.read("orders",orderKey(id));if(a.isEmpty()||p.path("amount_received").asLong(-1)!=num(a,"totalMinor")||!p.path("currency").asText().equals(str(a,"currency")))throw new ResponseStatusException(HttpStatus.CONFLICT,"Payment mismatch");if("PAID".equals(str(a,"status"))&&pi.equals(str(a,"paymentIntentId")))return Map.of("received",true);long now=Instant.now().getEpochSecond();if("RESERVED".equals(str(a,"status"))&&num(a,"expiresAt")>now){complete(id,a,pi,"stripe",now);return Map.of("received",true);}
 stripe("refunds","payment_intent="+enc(pi),"eventhub-refund-"+pi);return Map.of("received",true,"refunded",true);});}
 Map<String,Object> demoConfirm(String id,String user,Map<String,AttributeValue> a){
  if(!user.equals(str(a,"ownerId")))throw new ResponseStatusException(HttpStatus.NOT_FOUND);
  String pi="demo-"+id;
  if(demoPaid(a,pi))return Map.of("mode","demo","status","PAID","orderId",id);
  long now=Instant.now().getEpochSecond();
  if(!"RESERVED".equals(str(a,"status"))||num(a,"expiresAt")<=now)throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation not active");
  try{complete(id,a,pi,"demo",now);}catch(ResponseStatusException e){
   var latest=orders.owned(id,user);if(!demoPaid(latest,pi))throw e;
  }
  return Map.of("mode","demo","status","PAID","orderId",id);
 }
 Map<String,Object> demoDecline(String id,String user,Map<String,AttributeValue> a){
  if(!user.equals(str(a,"ownerId")))throw new ResponseStatusException(HttpStatus.NOT_FOUND);
  if(demoFailed(a))return Map.of("mode","demo","status","PAYMENT_FAILED","orderId",id);
  long now=Instant.now().getEpochSecond();
  if(!"RESERVED".equals(str(a,"status"))||num(a,"expiresAt")<=now)throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation not active");
  List<TransactWriteItem> tx=new ArrayList<>();
  tx.add(TransactWriteItem.builder().update(Update.builder().tableName(table("orders")).key(orderKey(id))
    .conditionExpression("#s = :r AND ownerId = :u AND expiresAt > :now")
    .updateExpression("SET #s = :f, paymentProvider = :demo, failureReason = :reason")
    .expressionAttributeNames(Map.of("#s","status"))
    .expressionAttributeValues(Map.of(":r",s("RESERVED"),":u",s(user),":now",n(now),":f",s("PAYMENT_FAILED"),":demo",s("demo"),":reason",s("SIMULATED_DECLINE"))).build()).build());
  for(String seat:a.get("seatIds").ss())tx.add(TransactWriteItem.builder().update(Update.builder().tableName(table("seats")).key(seatKey(str(a,"eventId"),seat))
    .conditionExpression("#s = :r AND reservationId = :id AND expiresAt > :now")
    .updateExpression("SET #s = :a REMOVE reservationId, expiresAt ADD version :one")
    .expressionAttributeNames(Map.of("#s","status"))
    .expressionAttributeValues(Map.of(":r",s("RESERVED"),":id",s(id),":now",n(now),":a",s("AVAILABLE"),":one",n(1))).build()).build());
  try{db.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(tx).build());}
  catch(TransactionCanceledException e){if(!demoFailed(orders.owned(id,user)))throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation changed; refresh order");}
  return Map.of("mode","demo","status","PAYMENT_FAILED","orderId",id);
 }
 static boolean demoFailed(Map<String,AttributeValue> a){return "PAYMENT_FAILED".equals(str(a,"status"))&&s("demo").equals(a.get("paymentProvider"))&&s("SIMULATED_DECLINE").equals(a.get("failureReason"));}
 static boolean demoPaid(Map<String,AttributeValue> a,String pi){return "PAID".equals(str(a,"status"))&&s(pi).equals(a.get("paymentIntentId"))&&s("demo").equals(a.get("paymentProvider"));}
 void complete(String id,Map<String,AttributeValue> a,String pi,String provider,long now){
 List<TransactWriteItem> tx=new ArrayList<>();tx.add(TransactWriteItem.builder().update(Update.builder().tableName(table("orders")).key(orderKey(id)).conditionExpression("#s = :r AND expiresAt > :now AND ownerId = :owner AND totalMinor = :total").updateExpression("SET #s = :p, paymentIntentId = :pi, paymentProvider = :provider").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":r",s("RESERVED"),":now",n(now),":p",s("PAID"),":pi",s(pi),":provider",s(provider),":owner",a.get("ownerId"),":total",a.get("totalMinor"))).build()).build());for(String seat:a.get("seatIds").ss()){tx.add(TransactWriteItem.builder().update(Update.builder().tableName(table("seats")).key(seatKey(str(a,"eventId"),seat)).conditionExpression("#s = :r AND reservationId = :id AND expiresAt > :now").updateExpression("SET #s = :sold REMOVE expiresAt ADD version :one").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":r",s("RESERVED"),":id",s(id),":now",n(now),":sold",s("SOLD"),":one",n(1))).build()).build());String ticket=UUID.randomUUID().toString();tx.add(TransactWriteItem.builder().put(Put.builder().tableName(table("tickets")).item(Map.of("ticketId",s(ticket),"orderId",s(id),"ownerId",a.get("ownerId"),"eventId",a.get("eventId"),"seatId",s(seat),"createdAt",s(Instant.now().toString()),"status",s("VALID"),"paymentProvider",s(provider))).conditionExpression("attribute_not_exists(ticketId)").build()).build());}try{db.transactWriteItems(TransactWriteItemsRequest.builder().transactItems(tx).build());}catch(TransactionCanceledException e){throw new ResponseStatusException(HttpStatus.CONFLICT,"Reservation changed; retry or refresh order");}
 }
}
