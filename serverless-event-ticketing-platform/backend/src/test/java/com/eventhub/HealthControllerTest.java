package com.eventhub;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
class HealthControllerTest {
 @Test void healthReturnsUp() { WebTestClient.bindToController(new HealthController()).build().get().uri("/health").exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("UP").jsonPath("$.service").isEqualTo("eventhub"); }
}
