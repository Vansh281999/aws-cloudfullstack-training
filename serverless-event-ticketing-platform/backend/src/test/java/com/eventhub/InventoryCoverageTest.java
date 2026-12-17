package com.eventhub;
import java.util.*;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.*;
import static com.eventhub.ControllerFixtures.*;
import static com.eventhub.InventoryController.*;
import static org.junit.jupiter.api.Assertions.*;

class InventoryCoverageTest {
 final ControllerFixtures f=new ControllerFixtures();
 final InventoryController api=new InventoryController(f.db);
 final org.springframework.security.oauth2.jwt.Jwt admin=jwt("admin",true),customer=jwt("u",false);
 Map<String,Object> body(){return new HashMap<>(Map.of("title","Live","category","Music","venue","Hall","startAt","2028-01-01T12:00:00Z","currency","INR"));}
 Map<String,Object> seatBody(String id,Object price){return new HashMap<>(Map.of("seatId",id,"section","Standard","row","A","number","1","priceMinor",price));}
 void event(String state){f.row("events",Map.of("eventId",s("e")),ControllerFixtures.event(state));}
 @Test void createsDraft(){var result=api.create(admin,body()).block();assertEquals("DRAFT",result.get("status"));assertEquals("inr",result.get("currency"));assertDoesNotThrow(()->UUID.fromString((String)result.get("eventId")));assertEquals("attribute_not_exists(eventId)",f.puts.getFirst().conditionExpression());}
 @Test void createRejectsBadInputs(){status(403,()->api.create(customer,body()).block());for(var entry:Map.of("startAt","not-a-date","currency","rupees","title"," ","category","x".repeat(201)).entrySet()){var b=body();b.put(entry.getKey(),entry.getValue());status(400,()->api.create(admin,b).block());}var b=body();b.remove("venue");status(400,()->api.create(admin,b).block());assertTrue(f.puts.isEmpty());}
 @Test void publishedListAndPagination(){f.query=QueryResponse.builder().items(List.of(ControllerFixtures.event("PUBLISHED"))).lastEvaluatedKey(Map.of("eventId",s("e"))).build();var result=api.events().block();assertEquals(true,result.get("truncated"));assertEquals(1,((List<?>)result.get("items")).size());assertEquals("status",f.queries.getFirst().indexName());assertEquals(s("PUBLISHED"),f.queries.getFirst().expressionAttributeValues().get(":p"));f.query=QueryResponse.builder().build();assertEquals(false,api.events().block().get("truncated"));}
 @Test void detailHidesDraftAndMissing(){status(404,()->api.event("e").block());event("DRAFT");status(404,()->api.event("e").block());event("PUBLISHED");assertEquals("e",api.event("e").block().get("eventId"));assertTrue(f.reads.getLast().consistentRead());}
 @Test void createsSeatsWithDraftCondition(){assertEquals(2,api.seats(admin,"e",List.of(seatBody("A1",1500),seatBody("A2",2000))).block().get("created"));var tx=f.transactions.getFirst().transactItems();assertEquals(3,tx.size());assertEquals(s("DRAFT"),tx.getFirst().conditionCheck().expressionAttributeValues().get(":d"));assertEquals(n(1500),tx.get(1).put().item().get("priceMinor"));assertEquals(s("AVAILABLE"),tx.get(1).put().item().get("status"));assertEquals("attribute_not_exists(seatId)",tx.get(2).put().conditionExpression());}
 @Test void invalidSeatRequests(){status(403,()->api.seats(customer,"e",List.of(seatBody("A1",1))).block());status(400,()->api.seats(admin,"e",List.of()).block());status(400,()->api.seats(admin,"e",Collections.nCopies(99,seatBody("A1",1))).block());status(400,()->api.seats(admin,"e",List.of(seatBody("A1",1),seatBody("A1",1))).block());for(Object price:List.of("no",0,100000001))status(400,()->api.seats(admin,"e",List.of(seatBody("A1",price))).block());assertTrue(f.transactions.isEmpty());}
 @Test void seatConflict(){f.beforeTransaction=()->{throw conflict();};status(409,()->api.seats(admin,"e",List.of(seatBody("A1",1))).block());}
 @Test void publishRequiresSeatsAndDraft(){status(403,()->api.publish(customer,"e").block());f.query=QueryResponse.builder().count(0).build();status(409,()->api.publish(admin,"e").block());f.query=QueryResponse.builder().count(1).build();assertEquals("PUBLISHED",api.publish(admin,"e").block().get("status"));assertEquals("#s = :d",f.updates.getFirst().conditionExpression());f.rejectUpdate=true;status(409,()->api.publish(admin,"e").block());}
 @Test void availabilityMasksReservationMetadataAndExpiredSeats(){event("DRAFT");status(404,()->api.availability("e").block());event("PUBLISHED");f.query=QueryResponse.builder().items(List.of(seat("A1","RESERVED",0),seat("A2","RESERVED",future()),seat("A3","SOLD",0),Map.of("seatId",s("A4"),"status",s("RESERVED")))).build();var list=(List<?>)api.availability("e").block().get("items");assertEquals("AVAILABLE",((Map<?,?>)list.get(0)).get("status"));assertEquals("RESERVED",((Map<?,?>)list.get(1)).get("status"));assertEquals("SOLD",((Map<?,?>)list.get(2)).get("status"));assertEquals("RESERVED",((Map<?,?>)list.get(3)).get("status"));for(Object o:list){assertFalse(((Map<?,?>)o).containsKey("reservationId"));assertFalse(((Map<?,?>)o).containsKey("expiresAt"));}assertTrue(f.queries.getLast().consistentRead());}
 @Test void viewHandlesSupportedAttributeTypes(){assertEquals(Map.of("s","x","n",7L,"ss",List.of("A")),view(Map.of("s",s("x"),"n",n(7),"ss",AttributeValue.builder().ss("A").build(),"bool",AttributeValue.builder().bool(true).build())));}
}
