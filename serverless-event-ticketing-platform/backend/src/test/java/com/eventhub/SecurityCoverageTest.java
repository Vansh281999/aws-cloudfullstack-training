package com.eventhub;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,useMainMethod=SpringBootTest.UseMainMethod.ALWAYS)
class SecurityCoverageTest {
 static final RSAKey KEY;
 static final HttpServer JWKS;
 static final String ISSUER;
 static {
  try {
   KEY=new RSAKeyGenerator(2048).keyID("local-test-key").generate();
   JWKS=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
   JWKS.createContext("/.well-known/jwks.json",ex->{byte[] b=new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);ex.getResponseHeaders().set("Content-Type","application/json");ex.sendResponseHeaders(200,b.length);try(var out=ex.getResponseBody()){out.write(b);}});
   JWKS.start();ISSUER="http://127.0.0.1:"+JWKS.getAddress().getPort();
  }catch(Exception e){throw new ExceptionInInitializerError(e);}
 }
 @DynamicPropertySource static void properties(DynamicPropertyRegistry r){r.add("EVENTHUB_ISSUER",()->ISSUER);r.add("EVENTHUB_CLIENT_ID",()->"local-client");}
 @AfterAll static void closeJwks(){JWKS.stop(0);}
 @MockitoBean DynamoDbClient db;
 @LocalServerPort int port;
 WebTestClient client;
 @BeforeEach void setup(){client=WebTestClient.bindToServer().baseUrl("http://127.0.0.1:"+port).responseTimeout(java.time.Duration.ofSeconds(15)).build();when(db.query(org.mockito.ArgumentMatchers.<Consumer<QueryRequest.Builder>>any())).thenReturn(QueryResponse.builder().build());}
 static String token(String issuer,String use,String clientId,boolean admin,long seconds)throws Exception{
  var claims=new JWTClaimsSet.Builder().issuer(issuer).subject("u").issueTime(Date.from(Instant.now().minusSeconds(600))).expirationTime(Date.from(Instant.now().plusSeconds(seconds))).claim("token_use",use).claim("client_id",clientId).claim("cognito:groups",List.of(admin?"Admins":"Customers")).build();
  var jwt=new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(),claims);jwt.sign(new RSASSASigner(KEY));return jwt.serialize();
 }
 String access(boolean admin)throws Exception{return token(ISSUER,"access","local-client",admin,600);}
 @Test void publicRoutesAndProtectedOrders(){client.get().uri("/health").exchange().expectStatus().isOk();client.get().uri("/events").exchange().expectStatus().isOk().expectBody().jsonPath("$.items").isArray();client.get().uri("/orders").exchange().expectStatus().isUnauthorized();}
 @Test void signedAccessTokenAllowsCustomerOrders()throws Exception{client.get().uri("/orders").headers(h->h.setBearerAuth(uncheckedAccess(false))).exchange().expectStatus().isOk().expectBody().jsonPath("$.items").isArray();}
 String uncheckedAccess(boolean admin){try{return access(admin);}catch(Exception e){throw new AssertionError(e);}}
 void rejected(String jwt){client.get().uri("/orders").headers(h->h.setBearerAuth(jwt)).exchange().expectStatus().isUnauthorized();}
 @Test void rejectsWrongIssuerClientTokenUseAndExpiredToken()throws Exception{rejected(token("https://invalid.example","access","local-client",false,600));rejected(token(ISSUER,"id","local-client",false,600));rejected(token(ISSUER,"access","other-client",false,600));rejected(token(ISSUER,"access","local-client",false,-300));rejected("invalid-token");}
 @Test void customerCannotValidateTicketButAdminCan(){client.post().uri("/admin/tickets/test-ticket/validate").headers(h->h.setBearerAuth(uncheckedAccess(false))).exchange().expectStatus().isForbidden();verify(db,never()).updateItem(org.mockito.ArgumentMatchers.<Consumer<UpdateItemRequest.Builder>>any());client.post().uri("/admin/tickets/test-ticket/validate").headers(h->h.setBearerAuth(uncheckedAccess(true))).exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("USED");verify(db).updateItem(org.mockito.ArgumentMatchers.<Consumer<UpdateItemRequest.Builder>>any());}
 @Test void dynamoFactoryBuildsClientWithoutNetworkCalls(){String original=System.getProperty("aws.region");try{System.setProperty("aws.region","ap-southeast-2");try(var d=new TicketingConfig().dynamo()){assertNotNull(d);}}finally{if(original==null)System.clearProperty("aws.region");else System.setProperty("aws.region",original);}}
}
