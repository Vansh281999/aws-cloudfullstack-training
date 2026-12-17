package com.eventhub;

import java.util.*;
import java.time.Instant;
import java.util.function.Consumer;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import static com.eventhub.InventoryController.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

final class ControllerFixtures {
 final DynamoDbClient db=mock(DynamoDbClient.class);
 final List<GetItemRequest> reads=new ArrayList<>();
 final List<QueryRequest> queries=new ArrayList<>();
 final List<PutItemRequest> puts=new ArrayList<>();
 final List<UpdateItemRequest> updates=new ArrayList<>();
 final List<TransactWriteItemsRequest> transactions=new ArrayList<>();
 final Map<String,Map<String,AttributeValue>> rows=new HashMap<>();
 QueryResponse query=QueryResponse.builder().build();
 Runnable beforeTransaction=()->{};
 boolean rejectUpdate;
 ControllerFixtures(){
  when(db.getItem(org.mockito.ArgumentMatchers.<Consumer<GetItemRequest.Builder>>any())).thenAnswer(i->{var b=GetItemRequest.builder(); i.<Consumer<GetItemRequest.Builder>>getArgument(0).accept(b);var r=b.build();reads.add(r);return GetItemResponse.builder().item(rows.getOrDefault(key(r.tableName(),r.key()),Map.of())).build();});
  when(db.query(org.mockito.ArgumentMatchers.<Consumer<QueryRequest.Builder>>any())).thenAnswer(i->{var b=QueryRequest.builder();i.<Consumer<QueryRequest.Builder>>getArgument(0).accept(b);queries.add(b.build());return query;});
  when(db.putItem(org.mockito.ArgumentMatchers.<Consumer<PutItemRequest.Builder>>any())).thenAnswer(i->{var b=PutItemRequest.builder();i.<Consumer<PutItemRequest.Builder>>getArgument(0).accept(b);puts.add(b.build());return PutItemResponse.builder().build();});
  when(db.updateItem(org.mockito.ArgumentMatchers.<Consumer<UpdateItemRequest.Builder>>any())).thenAnswer(i->{var b=UpdateItemRequest.builder();i.<Consumer<UpdateItemRequest.Builder>>getArgument(0).accept(b);updates.add(b.build());if(rejectUpdate)throw ConditionalCheckFailedException.builder().message("condition").build();return UpdateItemResponse.builder().build();});
  when(db.transactWriteItems(org.mockito.ArgumentMatchers.<Consumer<TransactWriteItemsRequest.Builder>>any())).thenAnswer(i->{var b=TransactWriteItemsRequest.builder();i.<Consumer<TransactWriteItemsRequest.Builder>>getArgument(0).accept(b);transactions.add(b.build());beforeTransaction.run();return TransactWriteItemsResponse.builder().build();});
 }
 static String key(String table,Map<String,AttributeValue> key){return table+new TreeMap<>(key);}
 void row(String table,Map<String,AttributeValue> key,Map<String,AttributeValue> value){rows.put(key(InventoryController.table(table),key),value);}
 static Jwt jwt(String user,boolean admin){return Jwt.withTokenValue("test").header("alg","RS256").subject(user).claim("cognito:groups",List.of(admin?"Admins":"Customers")).build();}
 static Map<String,AttributeValue> event(String status){return Map.of("eventId",s("e"),"status",s(status),"currency",s("inr"));}
 static Map<String,AttributeValue> seat(String id,String status,long expiry){return Map.of("eventId",s("e"),"seatId",s(id),"priceMinor",n(1500),"status",s(status),"expiresAt",n(expiry),"reservationId",s("o"));}
 static Map<String,AttributeValue> order(String id,String user,String status,long expiry){return new HashMap<>(Map.of("orderId",s(id),"ownerId",s(user),"eventId",s("e"),"seatIds",AttributeValue.builder().ss("A1","A2").build(),"status",s(status),"expiresAt",n(expiry),"totalMinor",n(3000),"currency",s("inr")));}
 static long future(){return Instant.now().getEpochSecond()+600;}
 static void status(int code,org.junit.jupiter.api.function.Executable call){assertEquals(code,assertThrows(ResponseStatusException.class,call).getStatusCode().value());}
 static TransactionCanceledException conflict(){return TransactionCanceledException.builder().message("condition").build();}
}
