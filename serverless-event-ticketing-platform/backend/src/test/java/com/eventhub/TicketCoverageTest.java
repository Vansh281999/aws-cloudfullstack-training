package com.eventhub;
import java.util.*;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.model.*;
import static com.eventhub.ControllerFixtures.*;
import static com.eventhub.InventoryController.*;
import static org.junit.jupiter.api.Assertions.*;

class TicketCoverageTest {
 final ControllerFixtures f=new ControllerFixtures();
 final TicketController api=new TicketController(f.db);
 final org.springframework.security.oauth2.jwt.Jwt user=jwt("u",false),admin=jwt("admin",true);
 final String id="11111111-2222-4333-8444-555555555555";
 Map<String,AttributeValue> ticket(String owner){return Map.of("ticketId",s(id),"ownerId",s(owner),"status",s("VALID"),"seatId",s("A1"));}
 @Test void listIsScopedToOwner(){f.query=QueryResponse.builder().items(List.of(ticket("u"))).lastEvaluatedKey(Map.of("ticketId",s(id))).build();var r=api.list(user).block();assertEquals(true,r.get("truncated"));assertEquals(id,((Map<?,?>)((List<?>)r.get("items")).getFirst()).get("ticketId"));assertEquals("owner",f.queries.getFirst().indexName());assertEquals(s("u"),f.queries.getFirst().expressionAttributeValues().get(":u"));status(401,()->api.list(null).block());}
 @Test void qrIsGeneratedAndProtected(){var key=Map.of("ticketId",s(id));status(404,()->api.qr(user,id).block());f.row("tickets",key,ticket("other"));status(404,()->api.qr(user,id).block());f.row("tickets",key,ticket("u"));String svg=api.qr(user,id).block();assertTrue(svg.startsWith("<svg"));assertTrue(svg.contains("viewBox=\"0 0 200 200\""));assertTrue(svg.contains("h1v1h-1z"));assertTrue(svg.endsWith("</svg>"));status(401,()->api.qr(null,id).block());}
 @Test void validateUsesOneConditionalWriteAndRejectsReplay(){status(403,()->api.validate(user,id).block());assertTrue(f.updates.isEmpty());assertEquals("USED",api.validate(admin,id).block().get("status"));var update=f.updates.getFirst();assertEquals("#s = :v",update.conditionExpression());assertEquals(s("VALID"),update.expressionAttributeValues().get(":v"));assertEquals(s("USED"),update.expressionAttributeValues().get(":u"));f.rejectUpdate=true;status(409,()->api.validate(admin,id).block());}
}
