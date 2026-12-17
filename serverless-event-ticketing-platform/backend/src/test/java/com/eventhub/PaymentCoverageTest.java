package com.eventhub;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import org.springframework.web.server.ResponseStatusException;
import static com.eventhub.ControllerFixtures.*;
import static com.eventhub.InventoryController.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentCoverageTest {
 final DynamoDbClient db=mock(DynamoDbClient.class);
 final ReservationController orders=mock(ReservationController.class);
 final PaymentController api=spy(new PaymentController(db,orders,new ObjectMapper()));
 @Test void rejectsUnknownSecretBeforeAnySsmAccess(){assertThrows(IllegalArgumentException.class,()->PaymentController.secret("NOT_ALLOWED"));assertEquals("a+b%26c",PaymentController.enc("a b&c"));}
 @Test void validatesHmacAndMalformedSignatures()throws Exception{String body="{\"test\":true}",secret="test-secret";long now=1234567890L;Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));String sig=HexFormat.of().formatHex(mac.doFinal((now+"."+body).getBytes(StandardCharsets.UTF_8)));assertTrue(PaymentController.signature(body,"junk,t="+now+",v1=invalid,v1="+sig,secret,now));assertFalse(PaymentController.signature(body+"x","t="+now+",v1="+sig,secret,now));assertFalse(PaymentController.signature(body,"v1="+sig,secret,now));assertFalse(PaymentController.signature(body,"t=invalid,v1="+sig,secret,now));assertFalse(PaymentController.signature(body,"t="+now+",v1="+sig,secret,now+301));assertFalse(PaymentController.signature(body,"t="+Long.MIN_VALUE+",v1="+sig,secret,now));}
 @Test void rejectsUnauthorizedAndUnknownOutcome(){status(401,()->api.payment(null,"o","success").block());when(orders.owned("o","u")).thenReturn(order("o","u","RESERVED",future()));status(400,()->api.payment(jwt("u",false),"o","invalid").block());verifyNoInteractions(db);}
 @Test void paymentEndpointUsesProviderWithoutRealNetwork()throws Exception{when(orders.owned("o","u")).thenReturn(order("o","u","RESERVED",future()));doReturn(new ObjectMapper().readTree("{\"id\":\"pi_test\",\"client_secret\":\"fake_secret\"}")).when(api).stripe(anyString(),anyString(),anyString());var r=api.payment(jwt("u",false),"o","success").block();if(PaymentController.demoMode()){assertEquals("PAID",r.get("status"));verify(db).transactWriteItems(any(TransactWriteItemsRequest.class));}else{assertEquals("stripe",r.get("mode"));assertEquals("pi_test",r.get("paymentIntentId"));verify(api).stripe(eq("payment_intents"),contains("amount=3000&currency=inr"),eq("eventhub-pay-o"));verifyNoInteractions(db);}}
 @Test void completedTransactionConflictCannotBeReportedAsPaid(){var reserved=order("o","u","RESERVED",future());when(db.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(conflict());when(orders.owned("o","u")).thenReturn(order("o","u","CANCELLED",0));status(409,()->api.demoConfirm("o","u",reserved));}
 @Test void declineRetryReturnsExistingFailure(){var failed=order("o","u","PAYMENT_FAILED",0);failed.put("paymentProvider",s("demo"));failed.put("failureReason",s("SIMULATED_DECLINE"));when(db.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(conflict());when(orders.owned("o","u")).thenReturn(failed);assertEquals("PAYMENT_FAILED",api.demoDecline("o","u",order("o","u","RESERVED",future())).get("status"));}
}
