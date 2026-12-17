package com.eventhub;
import java.util.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.BarcodeFormat;
import static com.eventhub.InventoryController.*;
import static com.eventhub.ReservationController.*;
@RestController
public class TicketController {
 private final DynamoDbClient db; public TicketController(DynamoDbClient db){this.db=db;}
 @GetMapping("/tickets") Mono<Map<String,Object>> list(@AuthenticationPrincipal Jwt jwt){return work(()->{var r=db.query(q->q.tableName(table("tickets")).indexName("owner").keyConditionExpression("ownerId = :u").expressionAttributeValues(Map.of(":u",s(owner(jwt)))).limit(100));return Map.of("items",r.items().stream().map(InventoryController::view).toList(),"truncated",!r.lastEvaluatedKey().isEmpty());});}
 @GetMapping(value="/tickets/{id}/qr",produces="image/svg+xml") Mono<String> qr(@AuthenticationPrincipal Jwt jwt,@PathVariable String id){return work(()->{var a=db.getItem(r->r.tableName(table("tickets")).key(Map.of("ticketId",s(id))).consistentRead(true)).item();if(a.isEmpty()||!owner(jwt).equals(str(a,"ownerId")))throw new ResponseStatusException(HttpStatus.NOT_FOUND);var m=new QRCodeWriter().encode(id,BarcodeFormat.QR_CODE,200,200);StringBuilder svg=new StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 200 200\"><rect width=\"200\" height=\"200\" fill=\"white\"/><path fill=\"black\" d=\"");for(int y=0;y<m.getHeight();y++)for(int x=0;x<m.getWidth();x++)if(m.get(x,y))svg.append("M").append(x).append(' ').append(y).append("h1v1h-1z");return svg.append("\"/></svg>").toString();});}
 @PostMapping("/admin/tickets/{id}/validate") Mono<Map<String,Object>> validate(@AuthenticationPrincipal Jwt jwt,@PathVariable String id){return work(()->{admin(jwt);try{db.updateItem(r->r.tableName(table("tickets")).key(Map.of("ticketId",s(id))).conditionExpression("#s = :v").updateExpression("SET #s = :u").expressionAttributeNames(Map.of("#s","status")).expressionAttributeValues(Map.of(":v",s("VALID"),":u",s("USED"))));}catch(ConditionalCheckFailedException e){throw new ResponseStatusException(HttpStatus.CONFLICT,"Invalid or already used ticket");}return Map.of("status","USED");});}
}
