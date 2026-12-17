package com.eventhub;

import java.util.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.eventhub.InventoryController.*;

class ReservationRulesTest {
 private final DynamoDbClient db=mock(DynamoDbClient.class);
 private final ReservationController reservations=new ReservationController(db);
 private Map<String,AttributeValue> order(){return new HashMap<>(Map.of("orderId",s("o"),"ownerId",s("u"),"eventId",s("e"),"seatIds",AttributeValue.builder().ss("A1","A2").build(),"status",s("RESERVED"),"expiresAt",n(Instant.now().getEpochSecond()+600),"totalMinor",n(2000)));}
 @Test void duplicatesRejectedBeforeDatabase(){assertEquals(400,assertThrows(ResponseStatusException.class,()->reservations.reserveNow("u","key",new ReservationController.Request("e",List.of("A1","A1")))).getStatusCode().value());verifyNoInteractions(db);}
 @Test void missingSeatsRejected(){assertEquals(400,assertThrows(ResponseStatusException.class,()->reservations.reserveNow("u","key",new ReservationController.Request("e",List.of()))).getStatusCode().value());verifyNoInteractions(db);}
 @Test void tooManySeatsRejected(){assertEquals(400,assertThrows(ResponseStatusException.class,()->reservations.reserveNow("u","key",new ReservationController.Request("e",java.util.stream.IntStream.range(0,11).mapToObj(i->"A"+i).toList()))).getStatusCode().value());verifyNoInteractions(db);}
 @Test void missingKeyRejected(){assertEquals(400,assertThrows(ResponseStatusException.class,()->reservations.reserveNow("u","",new ReservationController.Request("e",List.of("A1")))).getStatusCode().value());verifyNoInteractions(db);}
 @Test void sameRequestReplays(){assertEquals("o",ReservationController.replay(order(),"u","e",Set.of("A2","A1")).get("orderId"));}
 @Test void replayDifferentSeatRejected(){assertEquals(409,assertThrows(ResponseStatusException.class,()->ReservationController.replay(order(),"u","e",Set.of("A3"))).getStatusCode().value());}
 @Test void replayDifferentOwnerRejected(){assertEquals(409,assertThrows(ResponseStatusException.class,()->ReservationController.replay(order(),"other","e",Set.of("A1","A2"))).getStatusCode().value());}
 @Test void expiredViewDoesNotMutateOrder(){var a=order();a.put("expiresAt",n(0));assertEquals("EXPIRED",ReservationController.orderView(a).get("status"));assertEquals(s("RESERVED"),a.get("status"));}
 @Test void missingJwtRejected(){assertEquals(401,assertThrows(ResponseStatusException.class,()->ReservationController.owner(null)).getStatusCode().value());}
 @Test void adminRoleRequired(){assertEquals(403,assertThrows(ResponseStatusException.class,()->admin(null)).getStatusCode().value());var jwt=Jwt.withTokenValue("test").header("alg","RS256").subject("u").claim("cognito:groups",List.of("Admins")).build();assertDoesNotThrow(()->admin(jwt));}
 @Test void customerCannotAdmin(){var jwt=Jwt.withTokenValue("test").header("alg","RS256").subject("u").claim("cognito:groups",List.of("Customers")).build();assertEquals(403,assertThrows(ResponseStatusException.class,()->admin(jwt)).getStatusCode().value());}
}
