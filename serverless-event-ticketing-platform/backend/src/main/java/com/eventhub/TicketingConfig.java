package com.eventhub;
import org.springframework.context.annotation.*;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.beans.factory.annotation.Value;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
@Configuration
public class TicketingConfig {
 @Bean DynamoDbClient dynamo(){return DynamoDbClient.builder().httpClientBuilder(UrlConnectionHttpClient.builder()).build();}
 @Bean ReactiveJwtDecoder decoder(@Value("${EVENTHUB_ISSUER}") String issuer,@Value("${EVENTHUB_CLIENT_ID}") String client){
 var d=NimbusReactiveJwtDecoder.withJwkSetUri(issuer+"/.well-known/jwks.json").build();
 d.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<Jwt>(JwtValidators.createDefaultWithIssuer(issuer), jwt -> "access".equals(jwt.getClaimAsString("token_use")) && client.equals(jwt.getClaimAsString("client_id")) ? org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success():org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.failure(new org.springframework.security.oauth2.core.OAuth2Error("invalid_token"))));return d;
 }
 @Bean SecurityWebFilterChain security(ServerHttpSecurity h){return h.csrf(ServerHttpSecurity.CsrfSpec::disable).authorizeExchange(a->a.pathMatchers(org.springframework.http.HttpMethod.GET,"/health","/events","/events/**").permitAll().pathMatchers(org.springframework.http.HttpMethod.POST,"/payments/webhook").permitAll().anyExchange().authenticated()).oauth2ResourceServer(o->o.jwt(org.springframework.security.config.Customizer.withDefaults())).build();}
}
