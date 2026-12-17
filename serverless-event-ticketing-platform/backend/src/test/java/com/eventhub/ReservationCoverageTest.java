package com.eventhub;
import java.util.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.*;
import static com.eventhub.ControllerFixtures.*;
import static com.eventhub.InventoryController.*;
import static com.eventhub.ReservationController.*;
import static org.junit.jupiter.api.Assertions.*;

class ReservationCoverageTest {
 final ControllerFixtures f=new ControllerFixtures();
 final ReservationController api=new ReservationController(f.db);
 final org.springframework.security.oauth2.jwt.Jwt user=jwt("u",false);
 final Request req=new Request("e",List.of("A2","A1"));
 String id(){return UUID.nameUUIDFromBytes("u\nkey".getBytes(StandardCharsets.UTF_8)).toString();}
 void inventory(){f.row("events",Map.of("eventId",s("e")),event("PUBLISHED"));for(String seat:List.of("A1","A2"))f.row("seats",seatKey("e",seat),seat(seat,"AVAILABLE",0));}
 void existing(String status,long expiry){f.row("orders",orderKey(id()),ControllerFixtures.order(id(),"u",status,expiry));}
 @Test void reserveValidSeatsInOneTransaction(){inventory();var result=api.reserve(user,"key",req).block();assertEquals(id(),result.get("orderId"));assertEquals(3000L,result.get("totalMinor"));assertEquals("RESERVED",result.get("status"));assertTrue((long)result.get("expiresAt")>System.currentTimeMillis()/1000);var tx=f.transactions.getFirst().transactItems();assertEquals(4,tx.size());assertEquals(s("PUBLISHED"),tx.getFirst().conditionCheck().expressionAttributeValues().get(":p"));for(int i=1;i<=2;i++){var u=tx.get(i).update();assertTrue(u.conditionExpression().contains("expiresAt <= :now"));assertEquals(s(id()),u.expressionAttributeValues().get(":id"));assertEquals(n(1500),u.expressionAttributeValues().get(":price"));}assertEquals("attribute_not_exists(orderId)",tx.getLast().put().conditionExpression());assertTrue(f.reads.stream().allMatch(r->r.consistentRead()));}
 @Test void invalidInputsNeverWrite(){for(String key:List.of(" ","x".repeat(129)))status(400,()->api.reserveNow("u",key,req));for(String e:Arrays.asList(null," ","x".repeat(201)))status(400,()->api.reserveNow("u","key",new Request(e,List.of("A1"))));for(List<String> seats:Arrays.<List<String>>asList(null,List.of(),Collections.nCopies(11,"A1"),Arrays.asList((String)null),List.of(" "),List.of("x".repeat(201)),List.of("A1","A1")))status(400,()->api.reserveNow("u","key",new Request("e",seats)));status(401,()->api.reserve(null,"key",req).block());assertTrue(f.reads.isEmpty());assertTrue(f.transactions.isEmpty());}
 @Test void missingEventOrSeat(){status(404,()->api.reserveNow("u","key",req));f.row("events",Map.of("eventId",s("e")),event("DRAFT"));status(404,()->api.reserveNow("u","key",req));f.row("events",Map.of("eventId",s("e")),event("PUBLISHED"));status(404,()->api.reserveNow("u","key",req));assertTrue(f.transactions.isEmpty());}
 @Test void replayDoesNotWrite(){existing("RESERVED",future());assertEquals(id(),api.reserveNow("u","key",req).get("orderId"));status(409,()->api.reserveNow("u","key",new Request("other",req.seatIds())));assertTrue(f.transactions.isEmpty());}
 @Test void competingReservationRejected(){inventory();f.beforeTransaction=()->{throw conflict();};status(409,()->api.reserveNow("u","key",req));assertEquals(1,f.transactions.size());}
 @Test void competingRetryReturnsSameOrder(){inventory();f.beforeTransaction=()->{existing("RESERVED",future());throw conflict();};assertEquals(id(),api.reserveNow("u","key",req).get("orderId"));assertEquals(1,f.transactions.size());}
 @Test void ownershipAndOrderHistory(){status(404,()->api.order(user,id()).block());f.row("orders",orderKey(id()),ControllerFixtures.order(id(),"other","PAID",0));status(404,()->api.order(user,id()).block());existing("RESERVED",0);assertEquals("EXPIRED",api.order(user,id()).block().get("status"));f.query=QueryResponse.builder().items(List.of(ControllerFixtures.order(id(),"u","PAID",0),ControllerFixtures.order("expired","u","RESERVED",0))).lastEvaluatedKey(orderKey(id())).build();var result=api.orders(user).block();assertEquals(true,result.get("truncated"));assertEquals("EXPIRED",((Map<?,?>)((List<?>)result.get("items")).get(1)).get("status"));var q=f.queries.getFirst();assertEquals("owner",q.indexName());assertEquals(s("u"),q.expressionAttributeValues().get(":u"));assertFalse(q.scanIndexForward());status(401,()->api.orders(null).block());}
 @Test void cancelReleasesExactlyOwnedSeats(){existing("RESERVED",future());f.beforeTransaction=()->existing("CANCELLED",future());assertEquals("CANCELLED",api.cancel(user,id()).block().get("status"));var tx=f.transactions.getFirst().transactItems();assertEquals(3,tx.size());assertTrue(tx.getFirst().update().conditionExpression().contains("ownerId = :u"));for(int i=1;i<=2;i++){assertEquals(s(id()),tx.get(i).update().expressionAttributeValues().get(":id"));assertEquals(s("AVAILABLE"),tx.get(i).update().expressionAttributeValues().get(":a"));}assertEquals("CANCELLED",api.cancel(user,id()).block().get("status"));assertEquals(1,f.transactions.size());}
 @Test void cancelRejectsPaidExpiredAndConflictingOrders(){existing("PAID",0);status(409,()->api.cancel(user,id()).block());existing("RESERVED",0);status(409,()->api.cancel(user,id()).block());assertTrue(f.transactions.isEmpty());existing("RESERVED",future());f.beforeTransaction=()->{throw conflict();};status(409,()->api.cancel(user,id()).block());}
}
