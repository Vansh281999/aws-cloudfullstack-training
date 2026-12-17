package com.eventhub;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.eventhub.InventoryController.*;

class DemoPaymentTest {
 private final DynamoDbClient db = mock(DynamoDbClient.class);
 private final ReservationController orders = mock(ReservationController.class);
 private final PaymentController payments = new PaymentController(db, orders, new ObjectMapper());
 private Map<String,AttributeValue> order(String status,long expires){
  return new HashMap<>(Map.of("orderId",s("order-1"),"ownerId",s("customer"),"eventId",s("event-1"),"seatIds",AttributeValue.builder().ss("A-1","A-2").build(),"status",s(status),"expiresAt",n(expires),"totalMinor",n(5000)));
 }
 @Test void successUsesOneConditionalTransaction(){
  var result=payments.demoConfirm("order-1","customer",order("RESERVED",Instant.now().getEpochSecond()+600));
  assertEquals("PAID",result.get("status"));assertEquals("demo",result.get("mode"));
  var captured=ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
  verify(db).transactWriteItems(captured.capture());
  var writes=captured.getValue().transactItems();assertEquals(5,writes.size());
  assertEquals(s("demo"),writes.get(0).update().expressionAttributeValues().get(":provider"));
  assertTrue(writes.get(0).update().conditionExpression().contains("ownerId = :owner"));
  for(int i=1;i<writes.size();i+=2){assertTrue(writes.get(i).update().conditionExpression().contains("reservationId = :id"));assertEquals(s("SOLD"),writes.get(i).update().expressionAttributeValues().get(":sold"));assertEquals(s("demo"),writes.get(i+1).put().item().get("paymentProvider"));}
 }
 @Test void expiredReservationCannotPay(){
  var e=assertThrows(ResponseStatusException.class,()->payments.demoConfirm("order-1","customer",order("RESERVED",Instant.now().getEpochSecond()-1)));
  assertEquals(409,e.getStatusCode().value());verifyNoInteractions(db);
 }
 @Test void differentOwnerCannotPay(){
  var e=assertThrows(ResponseStatusException.class,()->payments.demoConfirm("order-1","other",order("RESERVED",Instant.now().getEpochSecond()+600)));
  assertEquals(404,e.getStatusCode().value());verifyNoInteractions(db);
 }
 @Test void repeatDoesNotIssueMoreTickets(){
  var paid=order("PAID",0);paid.put("paymentIntentId",s("demo-order-1"));paid.put("paymentProvider",s("demo"));
  assertEquals("PAID",payments.demoConfirm("order-1","customer",paid).get("status"));verifyNoInteractions(db);
 }
 @Test void cancelledOrderCannotPay(){
  var e=assertThrows(ResponseStatusException.class,()->payments.demoConfirm("order-1","customer",order("CANCELLED",Instant.now().getEpochSecond()+600)));
  assertEquals(409,e.getStatusCode().value());verifyNoInteractions(db);
 }
 @Test void concurrentRetryReturnsExistingDemoPayment(){
  var paid=order("PAID",0);paid.put("paymentIntentId",s("demo-order-1"));paid.put("paymentProvider",s("demo"));
  when(db.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(TransactionCanceledException.builder().message("conflict").build());
  when(orders.owned("order-1","customer")).thenReturn(paid);
  assertEquals("PAID",payments.demoConfirm("order-1","customer",order("RESERVED",Instant.now().getEpochSecond()+600)).get("status"));
  verify(db).transactWriteItems(any(TransactWriteItemsRequest.class));
 }

 @Test void declineReleasesSeatsAtomicallyWithoutTickets(){
  var result=payments.demoDecline("order-1","customer",order("RESERVED",Instant.now().getEpochSecond()+600));
  assertEquals("PAYMENT_FAILED",result.get("status"));
  var captured=ArgumentCaptor.forClass(TransactWriteItemsRequest.class);
  verify(db).transactWriteItems(captured.capture());
  var writes=captured.getValue().transactItems();assertEquals(3,writes.size());
  assertEquals(s("PAYMENT_FAILED"),writes.getFirst().update().expressionAttributeValues().get(":f"));
  for(int i=1;i<writes.size();i++){assertNotNull(writes.get(i).update());assertNull(writes.get(i).put());assertTrue(writes.get(i).update().conditionExpression().contains("reservationId = :id"));assertEquals(s("AVAILABLE"),writes.get(i).update().expressionAttributeValues().get(":a"));}
 }
 @Test void declineCannotAlterPaidOrder(){
  assertEquals(409,assertThrows(ResponseStatusException.class,()->payments.demoDecline("order-1","customer",order("PAID",0))).getStatusCode().value());verifyNoInteractions(db);
 }
 @Test void declineCannotReleaseAnotherOwnersSeats(){
  assertEquals(404,assertThrows(ResponseStatusException.class,()->payments.demoDecline("order-1","other",order("RESERVED",Instant.now().getEpochSecond()+600))).getStatusCode().value());verifyNoInteractions(db);
 }
 @Test void expiredDeclineCannotReleaseReassignedSeats(){
  assertEquals(409,assertThrows(ResponseStatusException.class,()->payments.demoDecline("order-1","customer",order("RESERVED",0))).getStatusCode().value());verifyNoInteractions(db);
 }
 @Test void repeatedDeclineIsIdempotent(){
  var failed=order("PAYMENT_FAILED",0);failed.put("paymentProvider",s("demo"));failed.put("failureReason",s("SIMULATED_DECLINE"));
  assertEquals("PAYMENT_FAILED",payments.demoDecline("order-1","customer",failed).get("status"));verifyNoInteractions(db);
 }
 @Test void concurrentPaymentWinnerIsNotOverwritten(){
  when(db.transactWriteItems(any(TransactWriteItemsRequest.class))).thenThrow(TransactionCanceledException.builder().message("conflict").build());
  when(orders.owned("order-1","customer")).thenReturn(order("PAID",0));
  assertEquals(409,assertThrows(ResponseStatusException.class,()->payments.demoDecline("order-1","customer",order("RESERVED",Instant.now().getEpochSecond()+600))).getStatusCode().value());
 }
}
