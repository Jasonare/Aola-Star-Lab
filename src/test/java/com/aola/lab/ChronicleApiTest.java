package com.aola.lab;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:chronicle;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "app.cos.enabled=false", "app.cos.image-required=false",
        "app.bot.enabled=false"
})
@AutoConfigureMockMvc
class ChronicleApiTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;

    @BeforeEach
    void setup() {
        jdbc.execute("CREATE TABLE IF NOT EXISTS chronicle_snapshot (id TINYINT PRIMARY KEY, version BIGINT NOT NULL, nodes_json CLOB NOT NULL)");
        jdbc.update("DELETE FROM chronicle_snapshot");
        jdbc.update("INSERT INTO chronicle_snapshot VALUES (1, 0, '[]')");
    }

    private Map<String, String> node(String background) {
        return Map.of("year", "2010", "title", "启航", "yabi", "", "description", "", "background", background);
    }

    private String body(long version, Object nodes) throws Exception {
        return mapper.writeValueAsString(Map.of("version", version, "nodes", nodes));
    }

    @Test
    void authenticationCsrfAndEmptySnapshot() throws Exception {
        mvc.perform(get("/chronicle/api")).andExpect(status().isUnauthorized());
        mvc.perform(put("/chronicle/api").with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(0, List.of())))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/chronicle/api").with(user("alice")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, List.of())))
                .andExpect(status().isForbidden());
        mvc.perform(put("/chronicle/api").with(user("alice").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, List.of())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/chronicle/api").with(user("alice"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0)).andExpect(jsonPath("$.nodes").isEmpty());
        mvc.perform(put("/chronicle/api").with(user("alice").roles("ADMIN")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body(0, List.of())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.nodes").isEmpty());
        mvc.perform(get("/chronicle/api").with(user("bob"))).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.nodes").isEmpty());
    }

    @Test
    void validationAndConflicts() throws Exception {
        for (String url : List.of("javascript:alert(1)", "http://example.com/x", "//example.com/x", "assets/../secret", "https://user@example.com/a", "assets/a.png\")")) {
            mvc.perform(put("/chronicle/api").with(user("alice").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(0, List.of(node(url)))))
                    .andExpect(status().isBadRequest());
        }
        for (Object invalid : List.of(List.of(Map.of("year", "2010")), List.of(node("assets/sky.png")).get(0),
                java.util.Collections.nCopies(201, node("")), List.of(Map.of("year", "x".repeat(17), "title", "t", "yabi", "", "background", "", "description", "")))) {
            mvc.perform(put("/chronicle/api").with(user("alice").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(0, invalid)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(put("/chronicle/api").with(user("alice").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content(body(0, List.of(node("assets/sky.png#hue=-35"), node("https://example.com/a.png")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        mvc.perform(put("/chronicle/api").with(user("bob").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(0, List.of())))
                .andExpect(status().isConflict());
        mvc.perform(get("/chronicle/api").with(user("alice"))).andExpect(jsonPath("$.nodes.length()").value(2));
    }

    @Test
    void simultaneousWritesHaveExactlyOneWinner() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        var start = new java.util.concurrent.CountDownLatch(1);
        try {
            var a = executor.submit(() -> { start.await(); return mvc.perform(put("/chronicle/api").with(user("alice").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(0, List.of(node(""))))).andReturn().getResponse().getStatus(); });
            var b = executor.submit(() -> { start.await(); return mvc.perform(put("/chronicle/api").with(user("bob").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(0, List.of()))).andReturn().getResponse().getStatus(); });
            start.countDown();
            assertThat(List.of(a.get(), b.get())).containsExactlyInAnyOrder(200, 409);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void missingMigrationDoesNotSilentlySeed() throws Exception {
        jdbc.update("DELETE FROM chronicle_snapshot");
        mvc.perform(get("/chronicle/api").with(user("alice"))).andExpect(status().isServiceUnavailable());
        mvc.perform(put("/chronicle/api").with(user("alice").roles("ADMIN")).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body(0, List.of())))
                .andExpect(status().isServiceUnavailable());
    }
}
