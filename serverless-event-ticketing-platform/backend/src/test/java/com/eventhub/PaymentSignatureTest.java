package com.eventhub;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
class PaymentSignatureTest {
 @Test void verifiesAndRejectsTampering() throws Exception {String body="{}", secret="test-secret";Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));String h="t=1000,v1="+HexFormat.of().formatHex(m.doFinal("1000.{}".getBytes(StandardCharsets.UTF_8)));assertTrue(PaymentController.signature(body,h,secret,1000));assertFalse(PaymentController.signature("{ }",h,secret,1000));assertFalse(PaymentController.signature(body,h,secret,1301));}
}
